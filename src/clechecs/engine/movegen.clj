(ns clechecs.engine.movegen
  "Attack detection, legal move generation and perft on the engine board.
  Sliders use classical ray attacks (first blocker found by bit scan). Legal
  moves come straight from check and pin masks; only en passant is verified by
  re-testing the king's lines with both pawns moved."
  (:require [clechecs.engine.board :as b])
  (:import [clechecs.engine.board Board]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

;; ---------------------------------------------------------------- tables

(defn- on-board-bit
  "Bit of the square at file f + df, rank r + dr, or 0 off the board."
  ^long [^long f ^long r ^long df ^long dr]
  (let [f2 (+ f df) r2 (+ r dr)]
    (if (and (<= 0 f2 7) (<= 0 r2 7)) (bit-shift-left 1 (+ f2 (* 8 r2))) 0)))

(defn- leaper-table ^longs [deltas]
  (let [a (long-array 64)]
    (dotimes [s 64]
      (doseq [[df dr] deltas]
        (aset a s (bit-or (aget a s)
                          (on-board-bit (rem s 8) (quot s 8) (long df) (long dr))))))
    a))

(def ^"[J" KNIGHT
  "Indexed by square: the squares a knight there attacks."
  (leaper-table [[1 2] [2 1] [2 -1] [1 -2] [-1 -2] [-2 -1] [-2 1] [-1 2]]))
(def ^"[J" KING
  "Indexed by square: the squares a king there attacks."
  (leaper-table [[0 1] [1 1] [1 0] [1 -1] [0 -1] [-1 -1] [-1 0] [-1 1]]))
(def ^:private ^"[J" PAWN-ATK
  "Indexed by side * 64 + square: the squares a pawn of that side attacks."
  (let [w (leaper-table [[-1 1] [1 1]]) bl (leaper-table [[-1 -1] [1 -1]])
        a (long-array 128)]
    (System/arraycopy w 0 a 0 64)
    (System/arraycopy bl 0 a 64 64)
    a))

;; Directions 0-3 increase the square index (N E NE NW), 4-7 are their
;; opposites (S W SW SE): direction d's opposite is (d + 4) mod 8.
(def ^:private dirs [[0 1] [1 0] [1 1] [-1 1] [0 -1] [-1 0] [-1 -1] [1 -1]])

(def ^:private ^"[J" RAYS
  "Indexed by direction * 64 + square: the squares from there to the edge."
  (let [a (long-array (* 8 64))]
    (dotimes [d 8]
      (let [[df dr] (nth dirs d) df (long df) dr (long dr)]
        (dotimes [s 64]
          (loop [f (rem s 8) r (quot s 8) acc 0]
            (let [bit (on-board-bit f r df dr)]
              (if (zero? bit)
                (aset a (+ (* d 64) s) acc)
                (recur (+ f df) (+ r dr) (bit-or acc bit))))))))
    a))

(def ^:private ^"[J" BETWEEN
  "Indexed by a * 64 + b: the squares strictly between two aligned squares, else 0."
  (let [a (long-array 4096)]
    (dotimes [s 64]
      (dotimes [d 8]
        (let [ray (aget RAYS (+ (* d 64) s)) opp (rem (+ d 4) 8)]
          (dotimes [t 64]
            (when-not (zero? (bit-and ray (bit-shift-left 1 t)))
              (aset a (+ (* s 64) t) (bit-and ray (aget RAYS (+ (* opp 64) t)))))))))
    a))

(def ^:private ^"[J" LINE
  "Indexed by a * 64 + b: the whole line through two aligned squares, else 0."
  (let [a (long-array 4096)]
    (dotimes [s 64]
      (dotimes [d 8]
        (let [ray (aget RAYS (+ (* d 64) s))
              line (bit-or ray (aget RAYS (+ (* (rem (+ d 4) 8) 64) s)) (bit-shift-left 1 s))]
          (dotimes [t 64]
            (when-not (zero? (bit-and ray (bit-shift-left 1 t)))
              (aset a (+ (* s 64) t) line))))))
    a))

;; ---------------------------------------------------------------- attacks

(defmacro ^:private ntz [x] `(long (Long/numberOfTrailingZeros ~x)))
(defmacro ^:private bit [s] `(bit-shift-left 1 ~s))

(defmacro ^:private pos-ray
  "Attacks along increasing direction d from s: stop at the lowest blocker."
  [d s occ]
  `(let [ray# (aget RAYS (+ ~(* (long d) 64) ~s)) blk# (bit-and ray# ~occ)]
     (if (zero? blk#) ray# (bit-xor ray# (aget RAYS (+ ~(* (long d) 64) (ntz blk#)))))))

(defmacro ^:private neg-ray
  "Attacks along decreasing direction d from s: stop at the highest blocker."
  [d s occ]
  `(let [ray# (aget RAYS (+ ~(* (long d) 64) ~s)) blk# (bit-and ray# ~occ)]
     (if (zero? blk#)
       ray#
       (bit-xor ray# (aget RAYS (+ ~(* (long d) 64) (- 63 (Long/numberOfLeadingZeros blk#))))))))

(defn rook-atk
  "Rook attacks from s with occupancy occ (the first blocker each way included)."
  ^long [^long s ^long occ]
  (bit-or (pos-ray 0 s occ) (pos-ray 1 s occ) (neg-ray 4 s occ) (neg-ray 5 s occ)))

(defn bishop-atk
  "Bishop attacks from s with occupancy occ (the first blocker each way included)."
  ^long [^long s ^long occ]
  (bit-or (pos-ray 2 s occ) (pos-ray 3 s occ) (neg-ray 6 s occ) (neg-ray 7 s occ)))

(defn- attackers
  "Pieces of side `by` attacking square s, with occupancy occ."
  ^long [^longs bb ^long s ^long by ^long occ]
  (let [base (* by 6)
        queens (aget bb (+ base 4))]
    (bit-or (bit-and (aget KNIGHT s) (aget bb (+ base 1)))
            (bit-and (aget KING s) (aget bb (+ base 5)))
            (bit-and (aget PAWN-ATK (+ (* (bit-xor by 1) 64) s)) (aget bb base))
            (bit-and (bishop-atk s occ) (bit-or (aget bb (+ base 2)) queens))
            (bit-and (rook-atk s occ) (bit-or (aget bb (+ base 3)) queens)))))

(defn attacked?
  "True when side `by-side` attacks square `sq`."
  [^Board b ^long sq ^long by-side]
  (let [^longs bb (.bb b)]
    (not (zero? (attackers bb sq by-side
                           (bit-or (aget bb b/OCC-WHITE) (aget bb b/OCC-BLACK)))))))

(defn in-check?
  "True when the side to move is in check."
  [^Board b]
  (let [^longs bb (.bb b) us (aget ^longs (.st b) b/ST-SIDE)]
    (attacked? b (ntz (aget bb (+ (* us 6) 5))) (bit-xor us 1))))

;; ---------------------------------------------------------------- generation

(defmacro ^:private each-bit
  "Fold over the set bits of `bits`: binds `s` to each square and `n` to the
  running value (starting at `init`); `body` returns the next value."
  [[s bits n init] body]
  `(long (loop [bs# (long ~bits) ~n (long ~init)]
           (if (zero? bs#)
             ~n
             (let [~s (ntz bs#)]
               (recur (bit-and bs# (dec bs#)) (long ~body)))))))

(defmacro ^:private emit [buf n from to flag]
  `(do (aset ~buf ~n (bit-or ~from (bit-shift-left ~to 6) (bit-shift-left ~flag 12)))
       (inc ~n)))

(defmacro ^:private emit-promos [buf n from to base]
  `(let [n# ~n]
     (aset ~buf n# (bit-or ~from (bit-shift-left ~to 6) (bit-shift-left (+ ~base 3) 12)))
     (aset ~buf (+ n# 1) (bit-or ~from (bit-shift-left ~to 6) (bit-shift-left ~base 12)))
     (aset ~buf (+ n# 2) (bit-or ~from (bit-shift-left ~to 6) (bit-shift-left (+ ~base 2) 12)))
     (aset ~buf (+ n# 3) (bit-or ~from (bit-shift-left ~to 6) (bit-shift-left (+ ~base 1) 12)))
     (+ n# 4)))

(defmacro ^:private emit-targets
  "Emit from -> each target, flagged capture when the target is occupied."
  [buf n from targets sq]
  `(each-bit [to# ~targets n# ~n]
     (emit ~buf n# ~from to# (if (neg? (aget ~sq to#)) b/QUIET b/CAPTURE))))

(defn- gen!
  "Write the legal moves (only captures and promotions when noisy is 1) at
  buf[off...]; return how many."
  ^long [^Board b ^longs buf ^long off ^long noisy]
  (let [^longs bb (.bb b) ^bytes sq (.sq b) ^longs st (.st b)
        us (aget st b/ST-SIDE) them (bit-xor us 1)
        pb (* us 6) eb (* them 6)
        own (aget bb (+ b/OCC-WHITE us)) opp (aget bb (+ b/OCC-WHITE them))
        occ (bit-or own opp)
        noisy? (= noisy 1)
        tmask (if noisy? opp (bit-not own))
        ksq (ntz (aget bb (+ pb 5)))
        checkers (attackers bb ksq them occ)
        ;; king steps, tested with the king lifted so it can't hide behind itself
        occ-nk (bit-xor occ (bit ksq))
        n (each-bit [to (bit-and (aget KING ksq) tmask) n off]
            (if (zero? (attackers bb to them occ-nk))
              (emit buf n ksq to (if (neg? (aget sq to)) b/QUIET b/CAPTURE))
              n))]
    (if (> (Long/bitCount checkers) 1)
      (- n off)
      (let [check-mask (if (zero? checkers)
                         -1
                         (bit-or checkers (aget BETWEEN (+ (* ksq 64) (ntz checkers)))))
            e-diag (bit-or (aget bb (+ eb 2)) (aget bb (+ eb 4)))
            e-orth (bit-or (aget bb (+ eb 3)) (aget bb (+ eb 4)))
            snipers (bit-or (bit-and (bishop-atk ksq opp) e-diag)
                            (bit-and (rook-atk ksq opp) e-orth))
            pinned (each-bit [s snipers p 0]
                     (let [between (bit-and (aget BETWEEN (+ (* ksq 64) s)) occ)]
                       (if (and (= 1 (Long/bitCount between)) (not (zero? (bit-and between own))))
                         (bit-or p between)
                         p)))
            tm (bit-and tmask check-mask)
            ;; knights: a pinned knight never has a move
            n (each-bit [from (bit-and (aget bb (+ pb 1)) (bit-not pinned)) n n]
                (emit-targets buf n from (bit-and (aget KNIGHT from) tm) sq))
            n (each-bit [from (bit-or (aget bb (+ pb 2)) (aget bb (+ pb 4))) n n]
                (let [t (bit-and (bishop-atk from occ) tm)
                      t (if (zero? (bit-and pinned (bit from))) t
                            (bit-and t (aget LINE (+ (* ksq 64) from))))]
                  (emit-targets buf n from t sq)))
            n (each-bit [from (bit-or (aget bb (+ pb 3)) (aget bb (+ pb 4))) n n]
                (let [t (bit-and (rook-atk from occ) tm)
                      t (if (zero? (bit-and pinned (bit from))) t
                            (bit-and t (aget LINE (+ (* ksq 64) from))))]
                  (emit-targets buf n from t sq)))
            ;; pawns
            white? (= us b/WHITE)
            up (if white? 8 -8)
            ep (aget st b/ST-EP)
            e-pawns (aget bb eb)
            n (each-bit [from (aget bb pb) n n]
                (let [mask (if (zero? (bit-and pinned (bit from)))
                             check-mask
                             (bit-and check-mask (aget LINE (+ (* ksq 64) from))))
                      to (+ from up)
                      promo? (if white? (>= to 56) (< to 8))
                      ;; pushes
                      n (cond
                          (not (neg? (aget sq to))) n
                          promo? (if (zero? (bit-and mask (bit to))) n
                                     (emit-promos buf n from to b/PROMO-N))
                          noisy? n
                          :else
                          (let [n (if (zero? (bit-and mask (bit to))) n
                                      (emit buf n from to b/QUIET))
                                to2 (+ to up)]
                            (if (and (if white? (< from 16) (>= from 48))
                                     (neg? (aget sq to2))
                                     (not (zero? (bit-and mask (bit to2)))))
                              (emit buf n from to2 b/DOUBLE-PUSH)
                              n)))
                      atk (aget PAWN-ATK (+ (* us 64) from))
                      ;; captures
                      n (each-bit [to (bit-and atk opp mask) n n]
                          (if promo?
                            (emit-promos buf n from to b/PROMO-CAPTURE-N)
                            (emit buf n from to b/CAPTURE)))]
                  ;; en passant: re-test the king with both pawns gone and ours on ep
                  (if (or (neg? ep) (zero? (bit-and atk (bit ep))))
                    n
                    (let [cap (bit (- ep up))
                          occ2 (bit-or (bit-xor occ (bit from) cap) (bit ep))]
                      (if (zero? (bit-or (bit-and (aget KNIGHT ksq) (aget bb (+ eb 1)))
                                         (bit-and (aget PAWN-ATK (+ (* us 64) ksq))
                                                  (bit-and e-pawns (bit-not cap)))
                                         (bit-and (bishop-atk ksq occ2) e-diag)
                                         (bit-and (rook-atk ksq occ2) e-orth)))
                        (emit buf n from ep b/EP-CAPTURE)
                        n)))))
            ;; castling: not out of, through or into check
            rights (aget st b/ST-CASTLING)
            home (* us 56)
            n (if (or noisy? (not (zero? checkers)) (not= ksq (+ home 4)))
                n
                (let [n (if (and (not (zero? (bit-and rights (if white? b/CASTLE-K b/CASTLE-k))))
                                 (neg? (aget sq (+ home 5))) (neg? (aget sq (+ home 6)))
                                 (zero? (attackers bb (+ home 5) them occ))
                                 (zero? (attackers bb (+ home 6) them occ)))
                          (emit buf n ksq (+ home 6) b/KING-CASTLE)
                          n)]
                  (if (and (not (zero? (bit-and rights (if white? b/CASTLE-Q b/CASTLE-q))))
                           (neg? (aget sq (+ home 1))) (neg? (aget sq (+ home 2)))
                           (neg? (aget sq (+ home 3)))
                           (zero? (attackers bb (+ home 3) them occ))
                           (zero? (attackers bb (+ home 2) them occ)))
                    (emit buf n ksq (+ home 2) b/QUEEN-CASTLE)
                    n)))]
        (- n off)))))

(defn gen-legal!
  "Write every legal move of the side to move at buf[off...]; return the count."
  ^long [^Board b ^longs buf ^long off]
  (gen! b buf off 0))

(defn gen-noisy!
  "Write the legal captures (en passant included) and all promotions at
  buf[off...]; return the count."
  ^long [^Board b ^longs buf ^long off]
  (gen! b buf off 1))

;; ---------------------------------------------------------------- perft

(def ^:private ^:const PLY-STRIDE 256)

(defn- perft*
  ^long [^Board b ^longs buf ^long depth ^long ply]
  (let [off (* ply PLY-STRIDE)
        n (gen! b buf off 0)]
    (if (= depth 1)
      n
      (loop [i 0 total 0]
        (if (= i n)
          total
          (let [mv (aget buf (+ off i))]
            (b/make! b mv)
            (let [c (perft* b buf (dec depth) (inc ply))]
              (b/unmake! b mv)
              (recur (inc i) (+ total c)))))))))

(defn perft
  "Number of leaf nodes of the legal move tree `depth` plies deep."
  ^long [^Board b ^long depth]
  (if (< depth 1)
    1
    (perft* b (long-array (* PLY-STRIDE depth)) depth 0)))
