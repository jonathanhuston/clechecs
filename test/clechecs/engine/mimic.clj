(ns clechecs.engine.mimic
  "Test-only imitation of Diamond Chess's engine (Shared/BoardState.swift and
  Shared/Game.swift): a plain minimax alpha-beta from White's point of view, no
  quiescence, no move ordering, no transposition or repetition handling. It
  takes any mate in one first, then searches strength + 1 plies (one more when
  eight or fewer pieces remain). Every child position is checked for checkmate,
  stalemate and insufficient material before it is evaluated, as Swift's
  `update` does. The root moves are shuffled (Swift's `suddenDeath` shuffles the
  cached root outcomes) and the first strictly best one is played.

  Evaluation: `evaluateBoardState` = material + `positionalScore`, with the
  weights of GlobalDefinitions.swift and the Swift sign conventions kept as they
  are, including the endgame terms that depend on the side to move.

  Approximations (Swift keeps state the position map does not have):
  - castled: a side counts as castled when its king stands on the c- or g-file
    of its home rank and it has no castling rights left. Swift sets the flag
    when the king castles and never clears it.
  - failed to castle: a side that has not castled (as above) counts as having
    failed to castle when its king has left e1/e8. Swift sets the flag when the
    king makes a non-castling move while it still has a castling right.
  - pieces captured (endgame test and the endgame 'who is ahead' test): 16 minus
    the pieces of that colour on the board, which is exact for games from the
    standard start position.
  - arithmetic is in doubles; Swift uses 32-bit Float.
  Legality comes from the engine's move generator, so Swift's castling-rights
  bugs (a rook leaving a1/h8 does not clear the right) are not reproduced."
  (:require [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as mg])
  (:import [clechecs.engine.board Board]
           [java.util Random]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

;; ---------------------------------------------------------------- weights

(def ^:private ^:const in-check-value 0.125)
(def ^:private ^:const castled-value 0.25)
(def ^:private ^:const failed-to-castle-value 0.5)
(def ^:private ^:const center-control-value 0.125)
(def ^:private ^:const double-pawn-value 0.25)
(def ^:private ^:const defended-attack-value 0.0625)
(def ^:private ^:const undefended-attack-value 0.25)
(def ^:private ^:const endgame-in-check-value 0.0625)
(def ^:private ^:const degrees-of-freedom-value 0.03125)
(def ^:private ^:const king-distance-value 0.0625)
(def ^:private ^:const pawn-distance-value 0.0625)
(def ^:private ^:const endgame-pieces 8)

(def ^:private ^:const WIN
  "Swift's winningScore[.white], Float(Int.max)."
  9.223372036854776E18)

(def ^:private ^"[D" piece-value
  "Indexed by engine piece code: Swift's pieceValues (Black negative)."
  (double-array [1 3 3 5 9 0 -1 -3 -3 -5 -9 0]))

;; ---------------------------------------------------------------- helpers

(defmacro ^:private ntz [x] `(long (Long/numberOfTrailingZeros ~x)))
(defmacro ^:private popcount [x] `(long (Long/bitCount ~x)))

(defn- pawn-atk
  "Squares a pawn of side on s attacks."
  ^long [^long side ^long s]
  (let [bit (bit-shift-left 1 s)
        not-a (bit-not 0x0101010101010101)
        not-h (bit-not (unchecked-long 0x8080808080808080))]
    (if (= side b/WHITE)
      (bit-or (bit-shift-left (bit-and bit not-a) 7) (bit-shift-left (bit-and bit not-h) 9))
      (bit-or (unsigned-bit-shift-right (bit-and bit not-h) 7)
              (unsigned-bit-shift-right (bit-and bit not-a) 9)))))

(defn- attacks
  "Squares the piece p on s attacks or defends (Swift's attacks plus defences,
  pawn pushes left out: they only ever reach empty squares)."
  ^long [^long p ^long s ^long occ]
  (long (case (rem p 6)
          0 (pawn-atk (if (< p 6) b/WHITE b/BLACK) s)
          1 (aget ^longs mg/KNIGHT s)
          2 (mg/bishop-atk s occ)
          3 (mg/rook-atk s occ)
          4 (bit-or (mg/rook-atk s occ) (mg/bishop-atk s occ))
          5 (aget ^longs mg/KING s))))

(defn- side-attacks
  "Union of the squares attacked or defended by side's pieces."
  ^long [^longs bb ^long side ^long occ]
  (let [base (* side 6)]
    (loop [p base acc 0]
      (if (= p (+ base 6))
        acc
        (recur (inc p)
               (long (loop [bs (aget bb p) acc acc]
                       (if (zero? bs) acc
                           (recur (bit-and bs (dec bs)) (bit-or acc (attacks p (ntz bs) occ)))))))))))

(defn- attack-score
  "Swift's attackScore(for: side): for every attack (counted once per attacker)
  on an enemy piece, minus that piece's signed value times the defended or
  undefended factor."
  ^double [^longs bb ^bytes sq ^long side ^long enemy-defended]
  (let [occ (bit-or (aget bb b/OCC-WHITE) (aget bb b/OCC-BLACK))
        own (aget bb (if (= side b/WHITE) b/OCC-WHITE b/OCC-BLACK))
        enemy (bit-xor occ own)]
    (loop [ps own score 0.0]
      (if (zero? ps)
        score
        (let [s (ntz ps)
              targets (bit-and (attacks (aget sq s) s occ) enemy)
              gained (double
                      (loop [ts targets acc 0.0]
                        (if (zero? ts)
                          acc
                          (let [t (ntz ts)
                                f (if (zero? (bit-and enemy-defended (bit-shift-left 1 t)))
                                    undefended-attack-value defended-attack-value)]
                            (recur (bit-and ts (dec ts))
                                   (- acc (* (aget piece-value (aget sq t)) f)))))))]
          (recur (bit-and ps (dec ps)) (+ score gained)))))))

(defn- doubled-pawns
  "Number of files with two or more of side's pawns."
  ^long [^longs bb ^long side]
  (let [pawns (aget bb (* side 6))]
    (loop [f 0 n 0]
      (if (= f 8) n
          (recur (inc f)
                 (if (>= (popcount (bit-and pawns (bit-shift-left 0x0101010101010101 f))) 2)
                   (inc n) n))))))

(defn- pawn-distance
  "Sum over side's pawns of the ranks still to go to promotion."
  ^long [^longs bb ^long side]
  (loop [bs (aget bb (* side 6)) n 0]
    (if (zero? bs) n
        (let [r (quot (ntz bs) 8)]
          (recur (bit-and bs (dec bs)) (+ n (if (= side b/WHITE) (- 7 r) r)))))))

(defn- king-sq ^long [^longs bb ^long side] (ntz (aget bb (+ (* side 6) 5))))

(defn- degrees-of-freedom
  "Queen moves from side's king square (to empty or enemy squares)."
  ^long [^longs bb ^long side ^long occ]
  (let [k (king-sq bb side)
        own (aget bb (if (= side b/WHITE) b/OCC-WHITE b/OCC-BLACK))]
    (popcount (bit-and (bit-or (mg/rook-atk k occ) (mg/bishop-atk k occ)) (bit-not own)))))

(defn- castled?
  "Approximation: king on c/g of its home rank with no castling rights left."
  [^longs bb ^long castling ^long side]
  (let [k (king-sq bb side)
        home (if (= side b/WHITE) 0 56)
        rights (if (= side b/WHITE) (bit-or b/CASTLE-K b/CASTLE-Q) (bit-or b/CASTLE-k b/CASTLE-q))]
    (and (zero? (bit-and castling rights))
         (or (= k (+ home 2)) (= k (+ home 6))))))

(defn- failed-to-castle?
  "Approximation: not castled and the king has left e1/e8."
  [^longs bb ^long castling ^long side]
  (and (not (castled? bb castling side))
       (not= (king-sq bb side) (if (= side b/WHITE) 4 60))))

(def ^:private ^:const CENTER
  "d4, e4, d5, e5."
  (bit-or (bit-shift-left 1 27) (bit-shift-left 1 28) (bit-shift-left 1 35) (bit-shift-left 1 36)))

(defn- flag ^double [x] (if x 1.0 0.0))

;; ---------------------------------------------------------------- evaluation

(defn- evaluate
  "Swift's evaluateBoardState for a position with no winner: White's view."
  ^double [^Board bd]
  (let [^longs bb (.bb bd) ^bytes sq (.sq bd) ^longs st (.st bd)
        white (aget bb b/OCC-WHITE) black (aget bb b/OCC-BLACK)
        occ (bit-or white black)
        to-move (aget st b/ST-SIDE)
        material (double
                  (loop [bs occ m 0.0]
                    (if (zero? bs)
                      m
                      (recur (bit-and bs (dec bs)) (+ m (aget piece-value (aget sq (ntz bs))))))))
        check (if (mg/in-check? bd) (if (= to-move b/WHITE) -1.0 1.0) 0.0)]
    (+ material
       (double
        (if (<= (popcount occ) endgame-pieces)
          (let [wk (king-sq bb b/WHITE) bk (king-sq bb b/BLACK)
                dr (- (quot wk 8) (quot bk 8)) df (- (rem wk 8) (rem bk 8))
                king-distance (* (Math/sqrt (double (+ (* dr dr) (* df df))))
                                 king-distance-value)
                pawns (* (double (- (pawn-distance bb b/BLACK) (pawn-distance bb b/WHITE)))
                         pawn-distance-value)
                check (* check endgame-in-check-value)
                them (bit-xor to-move 1)
                mine-left (popcount (if (= to-move b/WHITE) white black))
                theirs-left (popcount (if (= to-move b/WHITE) black white))]
            ;; captured[opponent] <= captured[current]
            (if (<= (- 16 theirs-left) (- 16 mine-left))
              (- (+ check pawns) king-distance
                 (* (double (degrees-of-freedom bb them occ)) degrees-of-freedom-value))
              (+ check pawns king-distance
                 (* (double (degrees-of-freedom bb to-move occ)) degrees-of-freedom-value))))
          (let [castling (aget st b/ST-CASTLING)
                w-atk (side-attacks bb b/WHITE occ)
                b-atk (side-attacks bb b/BLACK occ)
                wp (aget bb b/WP) bp (aget bb b/BP)
                center (double (- (popcount (bit-and wp CENTER)) (popcount (bit-and bp CENTER))))]
            (+ (* (- (flag (castled? bb castling b/WHITE)) (flag (castled? bb castling b/BLACK)))
                  castled-value)
               (* (- (flag (failed-to-castle? bb castling b/BLACK))
                     (flag (failed-to-castle? bb castling b/WHITE)))
                  failed-to-castle-value)
               (* check in-check-value)
               (* (double (- (doubled-pawns bb b/BLACK) (doubled-pawns bb b/WHITE))) double-pawn-value)
               (* center center-control-value)
               (attack-score bb sq b/WHITE b-atk)
               (attack-score bb sq b/BLACK w-atk))))))))

;; ---------------------------------------------------------------- terminal

(defn- insufficient-material?
  "Swift's insufficientMaterial."
  [^Board bd]
  (let [^longs bb (.bb bd)
        occ (bit-or (aget bb b/OCC-WHITE) (aget bb b/OCC-BLACK))
        n (popcount occ)
        light (unchecked-long 0x55AA55AA55AA55AA)]
    (cond
      (> n 4) false
      (and (= n 4) (not (zero? (aget bb b/WB))) (not (zero? (aget bb b/BB))))
      (= (zero? (bit-and (aget bb b/WB) light)) (zero? (bit-and (aget bb b/BB) light)))
      :else (and (<= n 3)
                 (zero? (bit-or (aget bb b/WQ) (aget bb b/WR) (aget bb b/WP)
                                (aget bb b/BQ) (aget bb b/BR) (aget bb b/BP)))))))

;; ---------------------------------------------------------------- search

(def ^:private ^:const STRIDE 256)

(definterface Node
  (^double child [^long ply ^long depth ^double alpha ^double beta])
  (^double node [^long ply ^long n ^long depth ^double alpha ^double beta]))

(deftype Search [^Board bd ^longs buf]
  Node
  (child [this ply depth alpha beta]
    ;; The position on bd was just reached by a move: the winner's score when
    ;; the game is over, the evaluation at depth 0, else a search of its moves
    ;; (generated into buf at ply * STRIDE).
    (if (insufficient-material? bd)
      0.0
      (let [n (mg/gen-legal! bd buf (* ply STRIDE))]
        (cond
          (zero? n) (if (mg/in-check? bd)
                      (if (= b/WHITE (b/side bd)) (- WIN) WIN)
                      0.0)
          (zero? depth) (evaluate bd)
          :else (.node this ply n (dec depth) alpha beta)))))
  (node [this ply n depth alpha beta]
    ;; Swift's alphabeta over the n moves at buf[ply * STRIDE ...]; White
    ;; maximises.
    (let [white? (= b/WHITE (b/side bd))
          off (* ply STRIDE)]
      (loop [i 0 best (if white? (- WIN) WIN) alpha alpha beta beta]
        (if (= i n)
          best
          (let [m (aget buf (+ off i))
                _ (b/make! bd m)
                score (.child this (inc ply) depth alpha beta)
                _ (b/unmake! bd m)
                best (if white? (max best score) (min best score))
                alpha (if (and white? (> best alpha)) best alpha)
                beta (if (and (not white?) (< best beta)) best beta)]
            (if (>= alpha beta)
              best
              (recur (inc i) best alpha beta))))))))

(defn- decode
  "Move map for an engine-encoded move."
  [^long m]
  (let [flag (b/move-flag m)
        mv {:from (b/move-from m) :to (b/move-to m)}]
    (if (>= flag b/PROMO-N) (assoc mv :promo ([:n :b :r :q] (bit-and flag 3))) mv)))

(defn- mate-in-one
  "The first move in buf[0..n) that checkmates, or nil."
  [^Board bd ^longs buf ^long n]
  (let [scratch (long-array STRIDE)]
    (loop [i 0]
      (when (< i n)
        (let [m (aget buf i)
              _ (b/make! bd m)
              mate? (and (not (insufficient-material? bd))
                         (zero? (mg/gen-legal! bd scratch 0))
                         (mg/in-check? bd))]
          (b/unmake! bd m)
          (if mate? m (recur (inc i))))))))

(defn- shuffle!
  "Fisher-Yates shuffle of buf[0..n)."
  [^longs buf ^long n ^Random rng]
  (loop [i (dec n)]
    (when (pos? i)
      (let [j (.nextInt rng (int (inc i))) t (aget buf i)]
        (aset buf i (aget buf j))
        (aset buf j t)
        (recur (dec i))))))

(defn mimic-move
  "Diamond Chess's move for the side to move in position map pos at strength 1,
  2 or 3 (Terrible, Novice, Decent), or nil when there is no legal move.
  Optional rng (java.util.Random) shuffles the root moves."
  ([pos strength] (mimic-move pos strength (Random.)))
  ([pos strength ^Random rng]
   (let [^Board bd (b/from-position pos)
         buf (long-array (* 16 STRIDE))
         search (Search. bd buf)
         n (mg/gen-legal! bd buf 0)]
     (when (pos? n)
       (decode
        (or (mate-in-one bd buf n)
            (let [_ (shuffle! buf n rng)
                  white? (= b/WHITE (b/side bd))
                  pieces (popcount (bit-or (aget ^longs (.bb bd) b/OCC-WHITE)
                                           (aget ^longs (.bb bd) b/OCC-BLACK)))
                  depth (if (<= pieces endgame-pieces) (inc (long strength)) (long strength))]
              ;; the root of Swift's alphabeta, keeping the first strictly best move
              (loop [i 0 best (if white? (- WIN) WIN) best-move (aget buf 0)
                     alpha (- WIN) beta WIN]
                (if (= i n)
                  best-move
                  (let [m (aget buf i)
                        _ (b/make! bd m)
                        score (.child search 1 depth alpha beta)
                        _ (b/unmake! bd m)
                        better? (if white? (> score best) (< score best))
                        best (if better? score best)
                        best-move (if better? m best-move)
                        alpha (if (and white? (> best alpha)) best alpha)
                        beta (if (and (not white?) (< best beta)) best beta)]
                    (if (>= alpha beta)
                      best-move
                      (recur (inc i) best best-move alpha beta))))))))))))
