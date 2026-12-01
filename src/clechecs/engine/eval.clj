(ns clechecs.engine.eval
  "Static evaluation: tapered material and piece-square tables (PeSTO values),
  pawn structure (doubled, isolated, passed), mobility, king safety (pawn shield
  and attacks on the king zone), bishop pair, tempo, mop-up of a bare king, and
  scaling of pawnless one-minor advantages toward a draw.

  Every term is computed for White and for Black by the same code on mirrored
  squares, so a position and its colour-flipped mirror score exactly the same.
  Middlegame and endgame halves of a term travel packed in one long (see `S`)."
  (:require [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as m])
  (:import [clechecs.engine.board Board]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

;; ---------------------------------------------------------------- packed scores

(defmacro ^:private S
  "Pack a middlegame and an endgame value into one long. Packed scores add,
  subtract and multiply by small integers like plain numbers."
  [mg eg]
  `(+ (bit-shift-left (long ~eg) 32) (long ~mg)))

(defmacro ^:private mg-of [s] `(long (unchecked-int ~s)))
(defmacro ^:private eg-of [s] `(bit-shift-right (+ ~s 0x80000000) 32))

(defmacro ^:private ntz [x] `(long (Long/numberOfTrailingZeros ~x)))
(defmacro ^:private popc [x] `(long (Long/bitCount ~x)))
(defmacro ^:private bit [s] `(bit-shift-left 1 ~s))

(defmacro ^:private each-bit
  "Fold over the set bits of `bits`: binds `s` to each square and `acc` to the
  running value (starting at `init`); `body` returns the next value."
  [[s bits acc init] body]
  `(long (loop [bs# (long ~bits) ~acc (long ~init)]
           (if (zero? bs#)
             ~acc
             (let [~s (ntz bs#)]
               (recur (bit-and bs# (dec bs#)) (long ~body)))))))

;; ---------------------------------------------------------------- weights

;; PeSTO piece values and tables. Tables are written as seen from White with
;; rank 8 first, so a White piece on square s (a1 = 0) reads index s xor 56 and
;; a Black piece reads index s (its mirrored square, xor 56 again).
(def ^:private mg-value [82 337 365 477 1025 0])
(def ^:private eg-value [94 281 297 512 936 0])

(def ^:private mg-tables
  [[  0   0   0   0   0   0   0   0
     98 134  61  95  68 126  34 -11
     -6   7  26  31  65  56  25 -20
    -14  13   6  21  23  12  17 -23
    -27  -2  -5  12  17   6  10 -25
    -26  -4  -4 -10   3   3  33 -12
    -35  -1 -20 -23 -15  24  38 -22
      0   0   0   0   0   0   0   0]
   [-167 -89 -34 -49  61 -97 -15 -107
     -73 -41  72  36  23  62   7  -17
     -47  60  37  65  84 129  73   44
      -9  17  19  53  37  69  18   22
     -13   4  16  13  28  19  21   -8
     -23  -9  12  10  19  17  25  -16
     -29 -53 -12  -3  -1  18 -14  -19
    -105 -21 -58 -33 -17 -28 -19  -23]
   [-29   4 -82 -37 -25 -42   7  -8
    -26  16 -18 -13  30  59  18 -47
    -16  37  43  40  35  50  37  -2
     -4   5  19  50  37  37   7  -2
     -6  13  13  26  34  12  10   4
      0  15  15  15  14  27  18  10
      4  15  16   0   7  21  33   1
    -33  -3 -14 -21 -13 -12 -39 -21]
   [ 32  42  32  51  63   9  31  43
     27  32  58  62  80  67  26  44
     -5  19  26  36  17  45  61  16
    -24 -11   7  26  24  35  -8 -20
    -36 -26 -12  -1   9  -7   6 -23
    -45 -25 -16 -17   3   0  -5 -33
    -44 -16 -20  -9  -1  11  -6 -71
    -19 -13   1  17  16   7 -37 -26]
   [-28   0  29  12  59  44  43  45
    -24 -39  -5   1 -16  57  28  54
    -13 -17   7   8  29  56  47  57
    -27 -27 -16 -16  -1  17  -2   1
     -9 -26  -9 -10  -2  -4   3  -3
    -14   2 -11  -2  -5   2  14   5
    -35  -8  11   2   8  15  -3   1
     -1 -18  -9  10 -15 -25 -31 -50]
   [-65  23  16 -15 -56 -34   2  13
     29  -1 -20  -7  -8  -4 -38 -29
     -9  24   2 -16 -20   6  22 -22
    -17 -20 -12 -27 -30 -25 -14 -36
    -49  -1 -27 -39 -46 -44 -33 -51
    -14 -14 -22 -46 -44 -30 -15 -27
      1   7  -8 -64 -43 -16   9   8
    -15  36  12 -54   8 -28  24  14]])

(def ^:private eg-tables
  [[  0   0   0   0   0   0   0   0
    178 173 158 134 147 132 165 187
     94 100  85  67  56  53  82  84
     32  24  13   5  -2   4  17  17
     13   9  -3  -7  -7  -8   3  -1
      4   7  -6   1   0  -5  -1  -8
     13   8   8  10  13   0   2  -7
      0   0   0   0   0   0   0   0]
   [-58 -38 -13 -28 -31 -27 -63 -99
    -25  -8 -25  -2  -9 -25 -24 -52
    -24 -20  10   9  -1  -9 -19 -41
    -17   3  22  22  22  11   8 -18
    -18  -6  16  25  16  17   4 -18
    -23  -3  -1  15  10  -3 -20 -22
    -42 -20 -10  -5  -2 -20 -23 -44
    -29 -51 -23 -15 -22 -18 -50 -64]
   [-14 -21 -11  -8  -7  -9 -17 -24
     -8  -4   7 -12  -3 -13  -4 -14
      2  -8   0  -1  -2   6   0   4
     -3   9  12   9  14  10   3   2
     -6   3  13  19   7  10  -3  -9
    -12  -3   8  10  13   3  -7 -15
    -14 -18  -7  -1   4  -9 -15 -27
    -23  -9 -23  -5  -9 -16  -5 -17]
   [ 13  10  18  15  12  12   8   5
     11  13  13  11  -3   3   8   3
      7   7   7   5   4  -3  -5  -3
      4   3  13   1   2   1  -1   2
      3   5   8   4  -5  -6  -8 -11
     -4   0  -5  -1  -7 -12  -8 -16
     -6  -6   0   2  -9  -9 -11  -3
     -9   2   3  -1  -5 -13   4 -20]
   [ -9  22  22  27  27  19  10  20
    -17  20  32  41  58  25  30   0
    -20   6   9  49  47  35  19   9
      3  22  24  45  57  40  57  36
    -18  28  19  47  31  34  39  23
    -16 -27  15   6   9  17  10   5
    -22 -23 -30 -16 -16 -23 -36 -32
    -33 -28 -22 -43  -5 -32 -20 -41]
   [-74 -35 -18 -18 -11  15   4 -17
    -12  17  14  17  17  38  23  11
     10  17  23  15  20  45  44  13
     -8  22  24  27  26  33  26   3
    -18  -4  21  24  27  23   9 -11
    -19  -3  11  21  23  16   7  -9
    -27 -11   4  13  14   4  -5 -17
    -53 -34 -21 -11 -28 -14 -24 -43]])

(def ^:private ^"[J" PST
  "Indexed by piece type (0-5) * 64 + table index: packed value plus table."
  (let [a (long-array (* 6 64))]
    (dotimes [t 6]
      (dotimes [i 64]
        (aset a (+ (* t 64) i)
              (S (+ (long (mg-value t)) (long (nth (mg-tables t) i)))
                 (+ (long (eg-value t)) (long (nth (eg-tables t) i)))))))
    a))

(def ^:private ^:const DOUBLED (S -10 -20))
(def ^:private ^:const ISOLATED (S -10 -12))
(def ^:private ^"[J" PASSED
  "Indexed by relative rank."
  (long-array (map (fn [[mg eg]] (S mg eg))
                   [[0 0] [2 5] [5 10] [10 20] [20 35] [35 60] [55 90] [0 0]])))
(def ^:private ^:const BISHOP-PAIR (S 30 50))
(def ^:private ^:const TEMPO 10)

;; mobility per reachable square not held by own pieces or hit by enemy pawns
(def ^:private ^:const MOB-N (S 4 4))
(def ^:private ^:const MOB-B (S 5 5))
(def ^:private ^:const MOB-R (S 2 4))
(def ^:private ^:const MOB-Q (S 1 2))

;; king safety: pawn shield (middlegame), and attack units per king-zone square hit
(def ^:private ^:const SHIELD-1 12)
(def ^:private ^:const SHIELD-2 6)
(def ^:private ^:const UNITS-N 2)
(def ^:private ^:const UNITS-B 2)
(def ^:private ^:const UNITS-R 3)
(def ^:private ^:const UNITS-Q 5)

(def ^:private ^"[J" KING-DANGER
  "Middlegame bonus for attack units on the enemy king zone (index capped at 63)."
  (long-array (map (fn [^long u] (min 500 (quot (* 3 u u) 20))) (range 64))))

(def ^:private ^:const MAX-PHASE 24)
(def ^:private ^:const LIMIT 19000)

;; ---------------------------------------------------------------- masks

(def ^:private ^:const FILE-A 0x0101010101010101)
(def ^:private ^:const NOT-A (bit-not 0x0101010101010101))
(def ^:private ^:const NOT-H (bit-not (bit-shift-left 0x0101010101010101 7)))

(defn- mask-by-side
  "Indexed by side * 64 + square: (f side file rank) = predicate on [file rank]."
  ^longs [f]
  (let [a (long-array 128)]
    (dotimes [side 2]
      (dotimes [s 64]
        (let [pred (f side (rem s 8) (quot s 8))]
          (aset a (+ (* side 64) s)
                (long (reduce (fn [^long acc ^long t]
                                (if (pred (rem t 8) (quot t 8)) (bit-or acc (bit t)) acc))
                              0 (range 64)))))))
    a))

(defn- ahead? [side ^long r ^long tr]
  (if (zero? (long side)) (> tr r) (< tr r)))

(def ^:private ^"[J" FRONT
  "Squares ahead of a pawn on its own file."
  (mask-by-side (fn [side f r] (fn [^long tf tr] (and (= tf (long f)) (ahead? side r tr))))))

(def ^:private ^"[J" PASSED-SPAN
  "Squares ahead of a pawn on its own and adjacent files."
  (mask-by-side (fn [side f r] (fn [^long tf tr] (and (<= (abs (- tf (long f))) 1)
                                                      (ahead? side r tr))))))

(def ^:private ^"[J" SHIELD-NEAR
  "The three squares straight and diagonally in front of a king."
  (mask-by-side (fn [side f r] (fn [^long tf ^long tr]
                                 (and (<= (abs (- tf (long f))) 1)
                                      (= tr (+ (long r) (if (zero? (long side)) 1 -1))))))))

(def ^:private ^"[J" SHIELD-FAR
  "The three squares two ranks in front of a king."
  (mask-by-side (fn [side f r] (fn [^long tf ^long tr]
                                 (and (<= (abs (- tf (long f))) 1)
                                      (= tr (+ (long r) (if (zero? (long side)) 2 -2))))))))

(def ^:private ^"[J" ADJ-FILES
  "Indexed by file: the neighbouring files."
  (let [a (long-array 8)]
    (dotimes [f 8]
      (aset a f (bit-or (if (> f 0) (bit-shift-left FILE-A (dec f)) 0)
                        (if (< f 7) (bit-shift-left FILE-A (inc f)) 0))))
    a))

(defn- pawn-attacks ^long [^long pawns ^long side]
  (if (zero? side)
    (bit-or (bit-and (bit-shift-left pawns 9) NOT-A) (bit-and (bit-shift-left pawns 7) NOT-H))
    (bit-or (bit-and (unsigned-bit-shift-right pawns 7) NOT-A)
            (bit-and (unsigned-bit-shift-right pawns 9) NOT-H))))

;; ---------------------------------------------------------------- terms

(defn- side-score
  "Packed score of everything side `us` has, as a positive contribution for us."
  ^long [^longs bb ^long us]
  (let [them (bit-xor us 1)
        base (* us 6) ebase (* them 6)
        flip (if (zero? us) 56 0)
        side64 (* us 64)
        own (aget bb (+ b/OCC-WHITE us))
        occ (bit-or own (aget bb (+ b/OCC-WHITE them)))
        pawns (aget bb base)
        e-pawns (aget bb ebase)
        area (bit-not (bit-or own (pawn-attacks e-pawns them)))
        eksq (ntz (aget bb (+ ebase 5)))
        zone (bit-or (aget ^longs m/KING eksq) (bit eksq))
        ;; material and piece-square tables
        score (long (loop [t 0 acc 0]
                      (if (= t 6)
                        acc
                        (recur (inc t)
                               (each-bit [s (aget bb (+ base t)) acc acc]
                                 (+ acc (aget PST (+ (* t 64) (bit-xor s flip)))))))))
        ;; pawn structure
        score (each-bit [s pawns acc score]
                (let [acc (if (zero? (bit-and pawns (aget FRONT (+ side64 s)))) acc (+ acc DOUBLED))
                      acc (if (zero? (bit-and pawns (aget ADJ-FILES (bit-and s 7))))
                            (+ acc ISOLATED) acc)]
                  (if (and (zero? (bit-and e-pawns (aget PASSED-SPAN (+ side64 s))))
                           (zero? (bit-and pawns (aget FRONT (+ side64 s)))))
                    (+ acc (aget PASSED (bit-xor (bit-shift-right s 3) (if (zero? us) 0 7))))
                    acc)))
        ;; mobility and attacks on the enemy king zone, one pass over the pieces
        knights (aget bb (+ base 1))
        bishops (aget bb (+ base 2))
        rooks (aget bb (+ base 3))
        queens (aget bb (+ base 4))
        score (long
               (loop [bs (bit-or knights bishops rooks queens) acc score units 0 attackers 0]
                (if (zero? bs)
                  (if (>= attackers 2)
                    (+ acc (S (aget KING-DANGER (min units 63)) 0))
                    acc)
                  (let [s (ntz bs)
                        sb (bit s)
                        kind (long (cond (not (zero? (bit-and knights sb))) 0
                                         (not (zero? (bit-and bishops sb))) 1
                                         (not (zero? (bit-and rooks sb))) 2
                                         :else 3))
                        atk (long (case kind
                                    0 (aget ^longs m/KNIGHT s)
                                    1 (m/bishop-atk s occ)
                                    2 (m/rook-atk s occ)
                                    (bit-or (m/bishop-atk s occ) (m/rook-atk s occ))))
                        mob (long (case kind 0 MOB-N 1 MOB-B 2 MOB-R MOB-Q))
                        unit (long (case kind 0 UNITS-N 1 UNITS-B 2 UNITS-R UNITS-Q))
                        z (popc (bit-and atk zone))]
                    (recur (bit-and bs (dec bs))
                           (+ acc (* mob (popc (bit-and atk area))))
                           (+ units (* unit z))
                           (if (zero? z) attackers (inc attackers)))))))
        ;; pawn shield in front of our own king on its first two ranks
        ksq (ntz (aget bb (+ base 5)))
        rel-rank (bit-xor (bit-shift-right ksq 3) (if (zero? us) 0 7))
        shield (if (<= rel-rank 1)
                 (+ (* SHIELD-1 (popc (bit-and pawns (aget SHIELD-NEAR (+ side64 ksq)))))
                    (* SHIELD-2 (popc (bit-and pawns (aget SHIELD-FAR (+ side64 ksq))))))
                 0)
        score (+ score (S shield 0))]
    (if (>= (popc bishops) 2) (+ score BISHOP-PAIR) score)))

(defn- phase
  "Game phase from the non-pawn material left: 24 at the start, 0 with none."
  ^long [^longs bb]
  (min MAX-PHASE
       (+ (popc (bit-or (aget bb b/WN) (aget bb b/BN) (aget bb b/WB) (aget bb b/BB)))
          (* 2 (popc (bit-or (aget bb b/WR) (aget bb b/BR))))
          (* 4 (popc (bit-or (aget bb b/WQ) (aget bb b/BQ)))))))

(defn- bare? [^longs bb ^long side]
  (let [base (* side 6)]
    (zero? (bit-or (aget bb base) (aget bb (+ base 1)) (aget bb (+ base 2))
                   (aget bb (+ base 3)) (aget bb (+ base 4))))))

(defn- mating-material?
  "A queen, a rook, or a bishop with another minor piece."
  [^longs bb ^long side]
  (let [base (* side 6)]
    (or (not (zero? (bit-or (aget bb (+ base 3)) (aget bb (+ base 4)))))
        (and (not (zero? (aget bb (+ base 2))))
             (>= (popc (bit-or (aget bb (+ base 1)) (aget bb (+ base 2)))) 2)))))

(defn- edge-distance
  "0 in the four centre squares, 6 in a corner."
  ^long [^long s]
  (let [f (bit-and s 7) r (bit-shift-right s 3)]
    (+ (max (- 3 f) (- f 4)) (max (- 3 r) (- r 4)))))

(defn- mop-up
  "Bonus for `winner` against a bare king: push it to the edge and corner, and
  bring our king close."
  ^long [^longs bb ^long winner]
  (let [wk (ntz (aget bb (+ (* winner 6) 5)))
        lk (ntz (aget bb (+ (* (bit-xor winner 1) 6) 5)))
        dist (+ (abs (- (bit-and wk 7) (bit-and lk 7)))
                (abs (- (bit-shift-right wk 3) (bit-shift-right lk 3))))]
    (+ 200 (* 20 (edge-distance lk)) (* 10 (- 14 dist)))))

(defn- cannot-win?
  "True when `side` has no pawns and at most one minor piece."
  [^longs bb ^long side]
  (let [base (* side 6)]
    (and (zero? (bit-or (aget bb base) (aget bb (+ base 3)) (aget bb (+ base 4))))
         (<= (popc (bit-or (aget bb (+ base 1)) (aget bb (+ base 2)))) 1))))

(defn evaluate
  "Static score of the position in centipawns, from the side to move's point of
  view. Always strictly inside +/-20000."
  ^long [^Board bd]
  (let [^longs bb (.bb bd)
        packed (- (side-score bb b/WHITE) (side-score bb b/BLACK))
        ph (phase bb)
        v (quot (+ (* (mg-of packed) ph) (* (eg-of packed) (- MAX-PHASE ph))) MAX-PHASE)
        v (long (cond
            (and (bare? bb b/BLACK) (mating-material? bb b/WHITE)) (+ v (mop-up bb b/WHITE))
            (and (bare? bb b/WHITE) (mating-material? bb b/BLACK)) (- v (mop-up bb b/BLACK))
            :else v))
        v (long (cond
            (and (pos? v) (cannot-win? bb b/WHITE)) (quot v 16)
            (and (neg? v) (cannot-win? bb b/BLACK)) (quot v 16)
            :else v))
        v (max (- LIMIT) (min LIMIT v))]
    (if (zero? (b/side bd)) (+ v TEMPO) (- TEMPO v))))
