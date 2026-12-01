(ns clechecs.engine.search
  "Alpha-beta search on the engine board: iterative deepening with aspiration
  windows, principal variation search, a transposition table, quiescence
  search (with check evasions), move ordering (hash move, MVV-LVA captures,
  killers, history), null-move pruning, reverse futility and futility pruning,
  late-move reductions, check extensions, mate-distance pruning, and
  repetition and 50-move draws scored 0.

  Scores are negamax centipawns from the side to move's point of view. A side
  to move that is checkmated `ply` plies from the root scores -(MATE - ply), so
  the root reports MATE - n for a mate it delivers n plies on.

  All per-search state lives in primitive arrays held by one `Searcher`, built
  once per call to `search!`; nothing in the recursion allocates or boxes. The
  recursion takes a root-relative ply as a parameter (the board's ST-KEY-IDX
  is not one)."
  (:require [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as mg]
            [clechecs.engine.eval :as ev])
  (:import [clechecs.engine.board Board]
           [java.util Random]
           [java.util.concurrent.atomic AtomicBoolean]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

;; ---------------------------------------------------------------- constants

(def ^:const MATE 30000)
(def ^:private ^:const INF 32000)
(def ^:private ^:const MAX-PLY 128)
(def ^:private ^:const NO-SCORE
  "Sentinel outside every real score."
  -100000)
(def ^:private ^:const MATE-BOUND
  "Scores beyond +/- this are mate scores."
  (- MATE MAX-PLY))
(def ^:private ^:const STRIDE
  "Move-buffer longs per ply: more than the 218 moves any position has."
  256)
(def ^:private ^:const CHECK-EVERY
  "Nodes between clock and cancel checks, minus one (a power of two minus one)."
  2047)

;; transposition table entry flags
(def ^:private ^:const UPPER 1)
(def ^:private ^:const LOWER 2)
(def ^:private ^:const EXACT 3)

;; ctl indices: small mutable state shared with the driver
(def ^:private ^:const C-NODES 0)
(def ^:private ^:const C-STOPPED 1)
(def ^:private ^:const C-CAN-STOP 2)
(def ^:private ^:const C-DEADLINE 3)
(def ^:private ^:const C-ROOT-BEST 4)

;; move-ordering tiers
(def ^:private ^:const HASH-SCORE (bit-shift-left 1 30))
(def ^:private ^:const CAPTURE-SCORE (bit-shift-left 1 24))
(def ^:private ^:const KILLER-SCORE (bit-shift-left 1 22))
(def ^:private ^:const HISTORY-CAP (bit-shift-left 1 20))

(def ^:private ^"[J" VICTIM
  "Victim value by piece type (pawn .. king) for MVV-LVA."
  (long-array [1 3 3 5 9 0]))

(def ^:private ^"[J" LMR
  "Late-move reduction by depth * 64 + move index (both capped at 63)."
  (let [a (long-array (* 64 64))]
    (dotimes [d 64]
      (dotimes [i 64]
        (aset a (+ (* d 64) i)
              (if (or (zero? d) (zero? i))
                0
                (long (+ 0.75 (/ (* (Math/log d) (Math/log i)) 2.25)))))))
    a))

;; ---------------------------------------------------------------- helpers

(defmacro ^:private quiet? [m]
  `(zero? (bit-and (b/move-flag ~m) 12)))

(defn- tt-in
  "Mate scores are stored relative to the node, not the root."
  ^long [^long score ^long ply]
  (cond (> score MATE-BOUND) (+ score ply)
        (< score (- MATE-BOUND)) (- score ply)
        :else score))

(defn- tt-out ^long [^long score ^long ply]
  (cond (> score MATE-BOUND) (- score ply)
        (< score (- MATE-BOUND)) (+ score ply)
        :else score))

(defn- non-pawn-material?
  "True when the side to move has a knight, bishop, rook or queen."
  [^Board bd]
  (let [^longs bb (.bb bd) base (* 6 (b/side bd))]
    (not (zero? (bit-or (aget bb (+ base 1)) (aget bb (+ base 2))
                        (aget bb (+ base 3)) (aget bb (+ base 4)))))))

;; ---------------------------------------------------------------- searcher

(definterface ISearch
  (^long negamax [^long depth ^long ply ^long alpha ^long beta ^long null-ok])
  (^long node [^long depth ^long ply ^long alpha ^long beta ^long null-ok ^long in-check])
  (^long moveLoop [^long depth ^long ply ^long alpha ^long beta ^long static ^long hash-move ^long flags])
  (^long qsearch [^long ply ^long alpha ^long beta])
  (^long rootSearch [^long depth ^long alpha ^long beta ^long full])
  (^void scoreMoves [^long off ^long n ^long ply ^long hash-move])
  (^long pick [^long off ^long i ^long n])
  (^void updatePv [^long ply ^long m])
  (^void poll []))

(deftype Searcher [^Board bd
                   ^longs tt-keys ^longs tt-vals ^long tt-mask
                   ^longs moves ^longs scores
                   ^longs killers ^longs history
                   ^longs pv ^longs pv-len
                   ^longs root-moves ^longs root-scores ^long root-n
                   ^long root-idx ^longs ctl ^objects cancels]
  ISearch

  (poll [_]
    (when (= 1 (aget ctl C-CAN-STOP))
      (when (or (> (System/nanoTime) (aget ctl C-DEADLINE))
                (loop [i 0]
                  (cond (= i (alength cancels)) false
                        (.get ^AtomicBoolean (aget cancels i)) true
                        :else (recur (inc i)))))
        (aset ctl C-STOPPED 1))))

  (updatePv [_ ply m]
    (let [row (* ply MAX-PLY)
          child (* (inc ply) MAX-PLY)
          end (aget pv-len (inc ply))]
      (aset pv (+ row ply) m)
      (loop [j (inc ply)]
        (when (< j end)
          (aset pv (+ row j) (aget pv (+ child j)))
          (recur (inc j))))
      (aset pv-len ply (max end (inc ply)))))

  (scoreMoves [_ off n ply hash-move]
    (let [^bytes sq (.sq bd)
          k1 (aget killers (* 2 ply))
          k2 (aget killers (inc (* 2 ply)))
          hbase (* 4096 (b/side bd))]
      (dotimes [i n]
        (let [m (aget moves (+ off i))
              flag (b/move-flag m)
              from (b/move-from m) to (b/move-to m)
              attacker (rem (long (aget sq from)) 6)
              s (long
                 (cond
                  (= m hash-move) HASH-SCORE
                  (>= flag b/PROMO-N)
                  (if (= 3 (bit-and flag 3))
                    (+ CAPTURE-SCORE 128
                       (if (>= flag b/PROMO-CAPTURE-N)
                         (* 16 (aget VICTIM (rem (long (aget sq to)) 6)))
                         0))
                    (- -1000 (- 3 (bit-and flag 3))))
                  (= flag b/EP-CAPTURE) (+ CAPTURE-SCORE 16 (- attacker))
                  (= flag b/CAPTURE)
                  (+ CAPTURE-SCORE (* 16 (aget VICTIM (rem (long (aget sq to)) 6))) (- attacker))
                  (= m k1) KILLER-SCORE
                  (= m k2) (dec KILLER-SCORE)
                  :else (aget history (+ hbase (* from 64) to))))]
          (aset scores (+ off i) s)))))

  (pick [_ off i n]
    ;; selection sort step: bring the best-scored remaining move to slot i
    (let [best-j (long
                  (loop [j (inc i) bj i bs (aget scores (+ off i))]
                   (if (= j n)
                     bj
                     (let [s (aget scores (+ off j))]
                       (if (> s bs) (recur (inc j) j s) (recur (inc j) bj bs))))))
          a (+ off i) c (+ off best-j)]
      (when-not (= best-j i)
        (let [m (aget moves a) s (aget scores a)]
          (aset moves a (aget moves c)) (aset scores a (aget scores c))
          (aset moves c m) (aset scores c s)))
      (aget moves a)))

  (qsearch [this ply alpha beta]
    (aset pv-len ply ply)
    (let [nodes (inc (aget ctl C-NODES))]
      (aset ctl C-NODES nodes)
      (when (zero? (bit-and nodes CHECK-EVERY)) (.poll this)))
    (cond
      (= 1 (aget ctl C-STOPPED)) 0
      (>= ply (dec MAX-PLY)) (ev/evaluate bd)
      :else
      (let [in-check (boolean (mg/in-check? bd))
            off (* ply STRIDE)
            n (if in-check (mg/gen-legal! bd moves off) (mg/gen-noisy! bd moves off))
            stand (if in-check (- INF) (ev/evaluate bd))]
        (cond
          (and in-check (zero? n)) (- ply MATE)
          (>= stand beta) stand
          :else
          (do
            (.scoreMoves this off n ply 0)
            (loop [i 0 alpha (max alpha stand) best stand]
              (if (= i n)
                best
                (let [m (.pick this off i n)
                      flag (b/move-flag m)]
                  (if (and (not in-check) (>= flag b/PROMO-N) (not= 3 (bit-and flag 3)))
                    (recur (inc i) alpha best)       ; under-promotions: not worth it here
                    (let [_ (b/make! bd m)
                          s (- (.qsearch this (inc ply) (- beta) (- alpha)))]
                      (b/unmake! bd m)
                      (cond
                        (= 1 (aget ctl C-STOPPED)) 0
                        (<= s best) (recur (inc i) alpha best)
                        (<= s alpha) (recur (inc i) alpha s)
                        :else (do (.updatePv this ply m)
                                  (if (>= s beta) s (recur (inc i) s s))))))))))))))

  (negamax [this depth ply alpha beta null-ok]
    (aset pv-len ply ply)
    (let [^longs st (.st bd)
          ;; draws below the root; checkmate still beats the 50-move rule
          early (cond
                  (zero? ply) NO-SCORE
                  (b/repetition-draw? bd root-idx) 0
                  (>= (aget st b/ST-HALFMOVE) 100)
                  (if (and (mg/in-check? bd) (zero? (mg/gen-legal! bd moves (* ply STRIDE))))
                    (- ply MATE)
                    0)
                  :else NO-SCORE)]
      (if (not= early NO-SCORE)
        early
        (let [;; mate-distance pruning
              alpha (max alpha (- ply MATE))
              beta (min beta (- MATE ply 1))]
          (if (>= alpha beta)
            alpha
            (let [in-check (boolean (mg/in-check? bd))
                  depth (if in-check (inc depth) depth)]   ; check extension
              (if (<= depth 0)
                (.qsearch this ply alpha beta)
                (let [nodes (inc (aget ctl C-NODES))]
                  (aset ctl C-NODES nodes)
                  (when (zero? (bit-and nodes CHECK-EVERY)) (.poll this))
                  (cond
                    (= 1 (aget ctl C-STOPPED)) 0
                    (>= ply (dec MAX-PLY)) (ev/evaluate bd)
                    :else (.node this depth ply alpha beta null-ok (if in-check 1 0)))))))))))

  (node [this depth ply alpha beta null-ok in-check]
    (let [zkey (aget ^longs (.st bd) b/ST-KEY)
          slot (bit-and zkey tt-mask)
          hit (= zkey (aget tt-keys slot))
          tv (if hit (aget tt-vals slot) 0)
          hash-move (bit-and tv 0xFFFF)
          t-depth (bit-and (bit-shift-right tv 16) 0xFF)
          t-flag (bit-and (bit-shift-right tv 24) 3)
          t-score (tt-out (bit-shift-right tv 32) ply)
          pv-node (> (- beta alpha) 1)
          prune? (and (not pv-node) (zero? in-check))
          static (if prune? (ev/evaluate bd) 0)]
      (cond
        ;; transposition table cutoff (never at PV nodes, so the PV stays whole)
        (and hit (not pv-node) (>= t-depth depth)
             (or (= t-flag EXACT)
                 (and (= t-flag LOWER) (>= t-score beta))
                 (and (= t-flag UPPER) (<= t-score alpha))))
        t-score

        ;; reverse futility: far above beta near the leaves
        (and prune? (<= depth 6) (< (abs beta) MATE-BOUND) (>= (- static (* 80 depth)) beta))
        static

        :else
        (let [null-score
              (if (and prune? (= null-ok 1) (>= depth 3) (>= static beta) (non-pawn-material? bd))
                (let [r (+ 3 (quot depth 6))]
                  (b/make-null! bd)
                  (let [v (- (.negamax this (- depth 1 r) (inc ply) (- beta) (- 1 beta) 0))]
                    (b/unmake-null! bd)
                    v))
                (- INF))]
          (cond
            (= 1 (aget ctl C-STOPPED)) 0
            (>= null-score beta) (if (> null-score MATE-BOUND) beta null-score)
            :else
            (let [flags (bit-or in-check (if pv-node 2 0) (if prune? 4 0))
                  result (.moveLoop this depth ply alpha beta static hash-move flags)]
              (if (= 1 (aget ctl C-STOPPED))
                0
                (let [best (bit-shift-right result 16)
                      best-move (bit-and result 0xFFFF)
                      flag (long (cond (>= best beta) LOWER
                                       (> best alpha) EXACT
                                       :else UPPER))]
                  (aset tt-keys slot zkey)
                  (aset tt-vals slot
                        (bit-or (if (zero? best-move) hash-move best-move)
                                (bit-shift-left (min depth 255) 16)
                                (bit-shift-left flag 24)
                                (bit-shift-left (tt-in best ply) 32)))
                  best))))))))

  (moveLoop [this depth ply alpha beta static hash-move flags]
    ;; Searches every move; returns (score << 16) | best move (0 if none).
    (let [in-check (= 1 (bit-and flags 1))
          pv-node (= 2 (bit-and flags 2))
          prune? (= 4 (bit-and flags 4))
          off (* ply STRIDE)
          n (mg/gen-legal! bd moves off)]
      (if (zero? n)
        (bit-shift-left (if in-check (- ply MATE) 0) 16)
        (let [_ (.scoreMoves this off n ply hash-move)
              futile (and prune? (<= depth 3) (< (abs alpha) MATE-BOUND)
                          (<= (+ static 100 (* 120 depth)) alpha))
              hbase (* 4096 (b/side bd))
              d1 (dec depth)]
          (loop [i 0 alpha alpha best (- INF) best-move 0 pruned 0]
            (if (= i n)
              ;; a pruned move is only known to be <= alpha, so the bound cannot be lower
              (bit-or (bit-shift-left (if (= pruned 1) (max best alpha) best) 16) best-move)
              (let [m (.pick this off i n)
                    quiet (quiet? m)
                    late-quiet (and quiet (pos? i) (not in-check)
                                    (< (aget scores (+ off i)) (dec KILLER-SCORE)))
                    _ (b/make! bd m)
                    gives-check (and late-quiet (boolean (mg/in-check? bd)))]
                (if (and futile late-quiet (not gives-check))
                  (do (b/unmake! bd m)
                      (recur (inc i) alpha best best-move 1))
                  (let [r (if (and late-quiet (not gives-check) (>= depth 3))
                            (let [r (aget LMR (+ (* (min depth 63) 64) (min i 63)))
                                  r (if pv-node (dec r) r)]
                              (max 0 (min r (- depth 2))))
                            0)
                        v (if (zero? i)
                            (- (.negamax this d1 (inc ply) (- beta) (- alpha) 1))
                            (let [v (- (.negamax this (- d1 r) (inc ply) (- -1 alpha) (- alpha) 1))
                                  v (if (and (> v alpha) (pos? r))
                                      (- (.negamax this d1 (inc ply) (- -1 alpha) (- alpha) 1))
                                      v)]
                              (if (and (> v alpha) (< v beta))
                                (- (.negamax this d1 (inc ply) (- beta) (- alpha) 1))
                                v)))]
                    (b/unmake! bd m)
                    (cond
                      (= 1 (aget ctl C-STOPPED)) 0
                      (<= v best) (recur (inc i) alpha best best-move pruned)
                      (<= v alpha) (recur (inc i) alpha v m pruned)
                      (< v beta) (do (.updatePv this ply m)
                                     (recur (inc i) v v m pruned))
                      :else
                      (do
                        (.updatePv this ply m)
                        (when quiet
                          (let [kb (* 2 ply)]
                            (when-not (= m (aget killers kb))
                              (aset killers (inc kb) (aget killers kb))
                              (aset killers kb m)))
                          (let [h (+ hbase (* 64 (b/move-from m)) (b/move-to m))
                                hv (+ (aget history h) (* depth depth))]
                            (aset history h hv)
                            (when (> hv HISTORY-CAP)
                              (dotimes [j (alength history)]
                                (aset history j (bit-shift-right (aget history j) 1))))))
                        (bit-or (bit-shift-left v 16) m))))))))))))

  (rootSearch [this depth alpha beta full]
    (aset pv-len 0 0)
    (loop [i 0 alpha alpha best (- INF)]
      (if (= i root-n)
        best
        (let [m (aget root-moves i)
              d1 (dec depth)
              _ (b/make! bd m)
              s (long
                 (cond
                  (= full 1) (- (.negamax this d1 1 (- beta) (- alpha) 1))
                  (zero? i) (- (.negamax this d1 1 (- beta) (- alpha) 1))
                  :else (let [s (- (.negamax this d1 1 (- -1 alpha) (- alpha) 1))]
                          (if (and (> s alpha) (< s beta))
                            (- (.negamax this d1 1 (- beta) (- alpha) 1))
                            s))))]
          (b/unmake! bd m)
          (aset root-scores i s)
          (cond
            (= 1 (aget ctl C-STOPPED)) 0
            (<= s best) (recur (inc i) alpha best)
            :else
            (do (aset ctl C-ROOT-BEST i)
                (.updatePv this 0 m)
                (cond
                  (= full 1) (recur (inc i) alpha s)
                  (>= s beta) s
                  :else (recur (inc i) (max alpha s) s)))))))))

;; ---------------------------------------------------------------- driver

(defn- ms-since ^long [^long start] (quot (- (System/nanoTime) start) 1000000))

(defn- cancelled? [^objects cancels]
  (boolean (some #(.get ^AtomicBoolean %) cancels)))

(defn- noisy-choice
  "Root move whose score plus uniform noise in [-noise, noise] is highest;
  scores maps move -> score. Moves are visited in a fixed order so a given
  seed always picks the same move."
  [scores ^long noise seed]
  (let [rnd (if seed (Random. (long seed)) (Random.))]
    (loop [[[m sc] & more] (sort-by first scores) best nil best-v Long/MIN_VALUE]
      (if (nil? m)
        best
        (let [v (+ (long sc) (- (long (.nextInt rnd (int (inc (* 2 noise))))) noise))]
          (if (> v best-v) (recur more m v) (recur more best best-v)))))))

(defn- move-to-front!
  "Move root move i (and its score) to slot 0, shifting the ones before it down."
  [^longs ms ^longs ss ^long i]
  (let [m (aget ms i) s (aget ss i)]
    (System/arraycopy ms 0 ms 1 i)
    (System/arraycopy ss 0 ss 1 i)
    (aset ms 0 m)
    (aset ss 0 s)))


(defn- aspirate
  "Search the root at depth d, starting from a narrow window around prev when
  possible. Returns the score, or nil when the search was stopped."
  [^Searcher s ^long d ^long prev full?]
  (let [^longs ctl (.ctl s)]
    (if (or full? (< d 5) (> (abs prev) MATE-BOUND))
      (let [v (.rootSearch s d (- INF) INF (if full? 1 0))]
        (when (zero? (aget ctl C-STOPPED)) v))
      (loop [delta 25 lo (- prev 25) hi (+ prev 25)]
        (let [v (.rootSearch s d lo hi 0)]
          (cond
            (= 1 (aget ctl C-STOPPED)) nil
            (and (<= v lo) (> lo (- INF))) (recur (* 2 delta) (max (- INF) (- lo delta)) hi)
            (and (>= v hi) (< hi INF)) (recur (* 2 delta) lo (min INF (+ hi delta)))
            :else v))))))

(defn search!
  "Search board b (left as it was found) and return
  {:move m :score s :depth d :nodes n :pv [m ...] :time-ms t}, moves as engine
  longs. Options, all optional, nil meaning absent: :max-depth (default 64),
  :time-ms, :cancel (a java.util.concurrent.atomic.AtomicBoolean), :noise
  (centipawns, default 0), :seed, :tt-bits (default 20). The three-argument
  form also stops when the AtomicBoolean also-cancel is set. Depth 1 always
  completes; a search stopped by time or cancellation returns the last
  completed depth. With no legal move, :move is nil and :pv empty."
  ([bd opts] (search! bd opts nil))
  ([^Board bd opts also-cancel]
  (let [{:keys [time-ms cancel seed]} opts
        max-depth (long (or (:max-depth opts) 64))
        noise (long (or (:noise opts) 0))
        tt-bits (long (or (:tt-bits opts) 20))
        start (System/nanoTime)
        max-depth (long (max 1 (min max-depth (- MAX-PLY 8))))
        root-moves (long-array STRIDE)
        root-n (mg/gen-legal! bd root-moves 0)]
    (if (zero? root-n)
      {:move nil :score (if (mg/in-check? bd) (- MATE) 0) :depth 0 :nodes 0 :pv []
       :time-ms (ms-since start)}
      (let [size (bit-shift-left 1 tt-bits)
            ctl (long-array 5)
            s (Searcher. bd (long-array size) (long-array size) (dec size)
                         (long-array (* MAX-PLY STRIDE)) (long-array (* MAX-PLY STRIDE))
                         (long-array (* 2 MAX-PLY)) (long-array 8192)
                         (long-array (* MAX-PLY MAX-PLY)) (long-array MAX-PLY)
                         root-moves (long-array STRIDE) root-n
                         (b/key-idx bd) ctl (object-array (remove nil? [cancel also-cancel])))
            ^longs root-scores (.root-scores s)
            ^longs pv-table (.pv s) ^longs pv-len (.pv-len s)
            full? (pos? noise)]
        (aset ctl C-DEADLINE (if time-ms (+ start (* 1000000 (long time-ms))) Long/MAX_VALUE))
        ;; initial root order: the usual move ordering
        (let [^longs ms (.moves s) ^longs ss (.scores s)]
          (System/arraycopy root-moves 0 ms 0 root-n)
          (.scoreMoves s 0 root-n 0 0)
          (dotimes [i root-n] (aset root-moves i (.pick s 0 i root-n))))
        (let [done
              (loop [d 1 last nil]
                (if (or (> d max-depth)
                        (and last time-ms (> (* 2 (ms-since start)) (long time-ms)))
                        (and last (cancelled? (.cancels s))))
                  last
                  (do
                    (aset ctl C-CAN-STOP (if (= d 1) 0 1))
                    (let [v (aspirate s d (if last (long (:score last)) 0) full?)]
                      (if (nil? v)
                        last
                        (let [bi (aget ctl C-ROOT-BEST)
                              result {:score v :depth d
                                      :pv (vec (take (aget pv-len 0) pv-table))
                                      :scores (zipmap (take root-n root-moves) (take root-n root-scores))}]
                          (move-to-front! root-moves root-scores bi)
                          (recur (inc d) result)))))))
              best-move (first (:pv done))
              [move score pv]
              (if (and full? (<= (long (:score done)) MATE-BOUND))
                (let [m (noisy-choice (:scores done) noise seed)]
                  (if (= m best-move)
                    [best-move (:score done) (:pv done)]
                    [m (get (:scores done) m) [m]]))
                [best-move (:score done) (:pv done)])]
          {:move move :score score :depth (:depth done) :nodes (aget ctl C-NODES)
           :pv pv :time-ms (ms-since start)}))))))
