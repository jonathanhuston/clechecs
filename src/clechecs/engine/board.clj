(ns clechecs.engine.board
  "Mutable internal board for the engine: bitboards plus a mailbox in primitive
  arrays, make/unmake with an undo stack, and Zobrist hashing.
  Squares are 0-63 with a1 = 0, h1 = 7, a8 = 56, h8 = 63.

  st[ST-KEY-IDX] is the index of the current position's key in `keys` (and of
  the undo record the next move will write). It starts at (count history),
  not 0, and rises by one per make!/make-null!. It is not distance from a
  search root: callers needing that must count their own ply.

  make-null! resets the halfmove clock, so repetition? never looks back past a
  null move, and it does not advance the fullmove number, so to-position is only
  meaningful when no null move is outstanding."
  (:refer-clojure :exclude [key])
  (:import [java.util Random]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

;; ---------------------------------------------------------------- constants

(def ^:const WHITE 0)
(def ^:const BLACK 1)

(def ^:const WP 0) (def ^:const WN 1) (def ^:const WB 2)
(def ^:const WR 3) (def ^:const WQ 4) (def ^:const WK 5)
(def ^:const BP 6) (def ^:const BN 7) (def ^:const BB 8)
(def ^:const BR 9) (def ^:const BQ 10) (def ^:const BK 11)
(def ^:const EMPTY -1)

;; bb indices beyond the twelve piece bitboards
(def ^:const OCC-WHITE 12)
(def ^:const OCC-BLACK 13)

;; st indices
(def ^:const ST-SIDE 0)
(def ^:const ST-CASTLING 1)
(def ^:const ST-EP 2)
(def ^:const ST-HALFMOVE 3)
(def ^:const ST-FULLMOVE 4)
(def ^:const ST-KEY 5)
(def ^:const ST-KEY-IDX 6)

;; castling bits
(def ^:const CASTLE-K 1)
(def ^:const CASTLE-Q 2)
(def ^:const CASTLE-k 4)
(def ^:const CASTLE-q 8)

;; move flags
(def ^:const QUIET 0)
(def ^:const DOUBLE-PUSH 1)
(def ^:const KING-CASTLE 2)
(def ^:const QUEEN-CASTLE 3)
(def ^:const CAPTURE 4)
(def ^:const EP-CAPTURE 5)
(def ^:const PROMO-N 8) (def ^:const PROMO-B 9)
(def ^:const PROMO-R 10) (def ^:const PROMO-Q 11)
(def ^:const PROMO-CAPTURE-N 12) (def ^:const PROMO-CAPTURE-B 13)
(def ^:const PROMO-CAPTURE-R 14) (def ^:const PROMO-CAPTURE-Q 15)

(def ^:const MAX-PLY
  "Plies of headroom in `undo`/`keys` beyond any preloaded history."
  2048)

(def ^:const UNDO-STRIDE
  "Longs per undo record: captured piece, castling, ep, halfmove."
  4)

;; ---------------------------------------------------------------- board

(deftype Board [^longs bb ^bytes sq ^longs st ^longs undo ^longs keys])
;; st[ST-KEY-IDX] is the index of the current position in `keys`: it starts at
;; (count history) and rises by one per make!/make-null!. The undo record for
;; the move that left keys[i] lives at undo[i * UNDO-STRIDE].

;; ---------------------------------------------------------------- moves

(defn move ^long [^long from ^long to ^long flag]
  (bit-or from (bit-shift-left to 6) (bit-shift-left flag 12)))
(defn move-from ^long [^long m] (bit-and m 63))
(defn move-to ^long [^long m] (bit-and (unsigned-bit-shift-right m 6) 63))
(defn move-flag ^long [^long m] (bit-and (unsigned-bit-shift-right m 12) 15))

;; ---------------------------------------------------------------- zobrist

(def ^:private ^"[J" z-piece
  "Indexed by piece * 64 + square."
  (let [r (Random. 0x436C6563686563)
        a (long-array (+ (* 12 64) 1 16 8))]
    (dotimes [i (alength a)] (aset a i (.nextLong r)))
    a))
(def ^:private ^:const Z-SIDE (* 12 64))           ; xored when black to move
(def ^:private ^:const Z-CASTLE (+ Z-SIDE 1))      ; + castling rights 0-15
(def ^:private ^:const Z-EP (+ Z-CASTLE 16))       ; + ep file 0-7

(defn- z-castle ^long [^long rights] (aget z-piece (+ Z-CASTLE rights)))
(defn- z-ep ^long [^long ep] (if (neg? ep) 0 (aget z-piece (+ Z-EP (bit-and ep 7)))))
(defn- z-sq ^long [^long piece ^long s] (aget z-piece (+ (* piece 64) s)))

(def ^:private ^"[J" castle-keep
  "Castling rights kept after a move touches a square (from or to)."
  (let [a (long-array 64 15)]
    (aset a 0 (- 15 CASTLE-Q)) (aset a 7 (- 15 CASTLE-K)) (aset a 4 (- 15 CASTLE-K CASTLE-Q))
    (aset a 56 (- 15 CASTLE-q)) (aset a 63 (- 15 CASTLE-k)) (aset a 60 (- 15 CASTLE-k CASTLE-q))
    a))

;; ---------------------------------------------------------------- conversion

(def ^:private kw->piece
  {:wP WP :wN WN :wB WB :wR WR :wQ WQ :wK WK :bP BP :bN BN :bB BB :bR BR :bQ BQ :bK BK})
(def ^:private piece->kw
  (into {} (map (fn [[k v]] [v k])) kw->piece))
(def ^:private kw->castle {:K CASTLE-K :Q CASTLE-Q :k CASTLE-k :q CASTLE-q})

(defn- castling-bits ^long [castling]
  (long (reduce + 0 (map kw->castle castling))))

(defn- position-key
  "Zobrist key of a position map."
  ^long [{:keys [board turn castling ep]}]
  (let [k (long (loop [s 0, k 0]
            (if (= s 64)
              k
              (recur (inc s)
                     (if-let [pc (nth board s)]
                       (bit-xor k (z-sq (kw->piece pc) s))
                       k)))))
        k (bit-xor k (z-castle (castling-bits castling)))
        k (bit-xor k (z-ep (if ep (long ep) -1)))]
    (if (= turn :black) (bit-xor k (aget z-piece Z-SIDE)) k)))

(defn from-position
  "Board for a position map. `history` is the vector of earlier positions of the
  game, oldest first; their keys are loaded for repetition detection."
  ([pos] (from-position pos []))
  ([pos history]
   (let [n (count history)
         bb (long-array 14)
         sq (byte-array 64 (byte EMPTY))
         st (long-array 7)
         undo (long-array (* UNDO-STRIDE (+ n MAX-PLY 1)))
         ks (long-array (+ n MAX-PLY 1))
         board (:board pos)]
     (dotimes [s 64]
       (when-let [pc (nth board s)]
         (let [p (long (kw->piece pc))
               bit (bit-shift-left 1 s)
               occ (if (< p 6) OCC-WHITE OCC-BLACK)]
           (aset sq s (byte p))
           (aset bb p (bit-or (aget bb p) bit))
           (aset bb occ (bit-or (aget bb occ) bit)))))
     (dorun (map-indexed (fn [i h] (aset ks (long i) (position-key h))) history))
     (let [k (position-key pos)]
       (aset ks n k)
       (aset st ST-KEY k))
     (aset st ST-SIDE (if (= :black (:turn pos)) BLACK WHITE))
     (aset st ST-CASTLING (castling-bits (:castling pos)))
     (aset st ST-EP (if-let [ep (:ep pos)] (long ep) -1))
     (aset st ST-HALFMOVE (long (:halfmove pos)))
     (aset st ST-FULLMOVE (long (:fullmove pos)))
     (aset st ST-KEY-IDX n)
     (Board. bb sq st undo ks))))

(defn to-position
  "Position map for a board."
  [^Board b]
  (let [^bytes sq (.sq b) ^longs st (.st b)
        c (aget st ST-CASTLING)
        ep (aget st ST-EP)]
    {:board (mapv (fn [s] (piece->kw (long (aget sq (long s))))) (range 64))
     :turn (if (= BLACK (aget st ST-SIDE)) :black :white)
     :castling (into #{} (keep (fn [[kw bit]] (when (pos? (bit-and c (long bit))) kw)))
                     kw->castle)
     :ep (when-not (neg? ep) ep)
     :halfmove (aget st ST-HALFMOVE)
     :fullmove (aget st ST-FULLMOVE)}))

;; ---------------------------------------------------------------- accessors

(defn side ^long [^Board b] (aget ^longs (.st b) ST-SIDE))
(defn key ^long [^Board b] (aget ^longs (.st b) ST-KEY))
(defn piece-at ^long [^Board b ^long s] (long (aget ^bytes (.sq b) s)))

;; ---------------------------------------------------------------- make/unmake

(defn- put! [^longs bb ^bytes sq ^long p ^long s]
  (let [bit (bit-shift-left 1 s)
        occ (if (< p 6) OCC-WHITE OCC-BLACK)]
    (aset sq s (byte p))
    (aset bb p (bit-or (aget bb p) bit))
    (aset bb occ (bit-or (aget bb occ) bit))
    nil))

(defn- clear! [^longs bb ^bytes sq ^long p ^long s]
  (let [bit (bit-not (bit-shift-left 1 s))
        occ (if (< p 6) OCC-WHITE OCC-BLACK)]
    (aset sq s (byte EMPTY))
    (aset bb p (bit-and (aget bb p) bit))
    (aset bb occ (bit-and (aget bb occ) bit))
    nil))

(defn make!
  "Play pseudo-legal move `m` (with a correct flag) on `b`. Does not validate."
  [^Board b ^long m]
  (let [^longs bb (.bb b) ^bytes sq (.sq b) ^longs st (.st b)
        ^longs undo (.undo b) ^longs ks (.keys b)
        from (move-from m) to (move-to m) flag (move-flag m)
        us (aget st ST-SIDE)
        piece (long (aget sq from))
        castling (aget st ST-CASTLING)
        ep (aget st ST-EP)
        halfmove (aget st ST-HALFMOVE)
        idx (aget st ST-KEY-IDX)
        u (* idx UNDO-STRIDE)
        captured (long (cond
                         (= flag EP-CAPTURE) (if (= us WHITE) BP WP)
                         (= CAPTURE (bit-and flag CAPTURE)) (aget sq to)
                         :else EMPTY))
        k (bit-xor (aget st ST-KEY) (z-ep ep) (z-castle castling) (aget z-piece Z-SIDE))
        ;; capture
        k (long (cond
                  (= flag EP-CAPTURE)
                  (let [cs (if (= us WHITE) (- to 8) (+ to 8))]
                    (clear! bb sq captured cs)
                    (bit-xor k (z-sq captured cs)))
                  (>= captured 0)
                  (do (clear! bb sq captured to)
                      (bit-xor k (z-sq captured to)))
                  :else k))
        ;; the moving piece, promoted if need be
        placed (if (>= flag PROMO-N) (+ (if (= us WHITE) WN BN) (bit-and flag 3)) piece)
        _ (clear! bb sq piece from)
        _ (put! bb sq placed to)
        k (bit-xor k (z-sq piece from) (z-sq placed to))
        ;; castling rook
        k (long (cond
                  (= flag KING-CASTLE)
                  (let [rook (if (= us WHITE) WR BR) rf (+ from 3) rt (+ from 1)]
                    (clear! bb sq rook rf) (put! bb sq rook rt)
                    (bit-xor k (z-sq rook rf) (z-sq rook rt)))
                  (= flag QUEEN-CASTLE)
                  (let [rook (if (= us WHITE) WR BR) rf (- from 4) rt (- from 1)]
                    (clear! bb sq rook rf) (put! bb sq rook rt)
                    (bit-xor k (z-sq rook rf) (z-sq rook rt)))
                  :else k))
        new-castling (bit-and castling (aget castle-keep from) (aget castle-keep to))
        new-ep (if (= flag DOUBLE-PUSH) (quot (+ from to) 2) -1)
        k (bit-xor k (z-castle new-castling) (z-ep new-ep))]
    (aset undo u captured)
    (aset undo (+ u 1) castling)
    (aset undo (+ u 2) ep)
    (aset undo (+ u 3) halfmove)
    (aset st ST-SIDE (bit-xor us 1))
    (aset st ST-CASTLING new-castling)
    (aset st ST-EP new-ep)
    (aset st ST-HALFMOVE (if (or (= piece WP) (= piece BP) (>= captured 0)) 0 (inc halfmove)))
    (when (= us BLACK) (aset st ST-FULLMOVE (inc (aget st ST-FULLMOVE))))
    (aset st ST-KEY k)
    (aset st ST-KEY-IDX (inc idx))
    (aset ks (inc idx) k)
    nil))

(defn unmake!
  "Take back `m`, which must be the last move made on `b`."
  [^Board b ^long m]
  (let [^longs bb (.bb b) ^bytes sq (.sq b) ^longs st (.st b)
        ^longs undo (.undo b) ^longs ks (.keys b)
        from (move-from m) to (move-to m) flag (move-flag m)
        idx (dec (aget st ST-KEY-IDX))
        u (* idx UNDO-STRIDE)
        us (bit-xor (aget st ST-SIDE) 1)
        captured (aget undo u)
        placed (long (aget sq to))
        piece (if (>= flag PROMO-N) (if (= us WHITE) WP BP) placed)]
    (clear! bb sq placed to)
    (put! bb sq piece from)
    (cond
      (= flag EP-CAPTURE) (put! bb sq captured (if (= us WHITE) (- to 8) (+ to 8)))
      (>= captured 0) (put! bb sq captured to))
    (cond
      (= flag KING-CASTLE)
      (let [rook (if (= us WHITE) WR BR)]
        (clear! bb sq rook (+ from 1)) (put! bb sq rook (+ from 3)))
      (= flag QUEEN-CASTLE)
      (let [rook (if (= us WHITE) WR BR)]
        (clear! bb sq rook (- from 1)) (put! bb sq rook (- from 4))))
    (aset st ST-SIDE us)
    (aset st ST-CASTLING (aget undo (+ u 1)))
    (aset st ST-EP (aget undo (+ u 2)))
    (aset st ST-HALFMOVE (aget undo (+ u 3)))
    (when (= us BLACK) (aset st ST-FULLMOVE (dec (aget st ST-FULLMOVE))))
    (aset st ST-KEY (aget ks idx))
    (aset st ST-KEY-IDX idx)
    nil))

(defn make-null!
  "Pass the move: switch sides and clear en passant. Resets the halfmove clock,
  so positions before a null move never count as repetitions."
  [^Board b]
  (let [^longs st (.st b) ^longs undo (.undo b) ^longs ks (.keys b)
        idx (aget st ST-KEY-IDX)
        u (* idx UNDO-STRIDE)
        ep (aget st ST-EP)
        k (bit-xor (aget st ST-KEY) (z-ep ep) (aget z-piece Z-SIDE))]
    (aset undo u EMPTY)
    (aset undo (+ u 1) (aget st ST-CASTLING))
    (aset undo (+ u 2) ep)
    (aset undo (+ u 3) (aget st ST-HALFMOVE))
    (aset st ST-SIDE (bit-xor (aget st ST-SIDE) 1))
    (aset st ST-EP -1)
    (aset st ST-HALFMOVE 0)
    (aset st ST-KEY k)
    (aset st ST-KEY-IDX (inc idx))
    (aset ks (inc idx) k)
    nil))

(defn unmake-null!
  "Take back a null move made with `make-null!`."
  [^Board b]
  (let [^longs st (.st b) ^longs undo (.undo b) ^longs ks (.keys b)
        idx (dec (aget st ST-KEY-IDX))
        u (* idx UNDO-STRIDE)]
    (aset st ST-SIDE (bit-xor (aget st ST-SIDE) 1))
    (aset st ST-EP (aget undo (+ u 2)))
    (aset st ST-HALFMOVE (aget undo (+ u 3)))
    (aset st ST-KEY (aget ks idx))
    (aset st ST-KEY-IDX idx)
    nil))

(defn repetition?
  "True when the current key occurred earlier since the last capture or pawn move."
  [^Board b]
  (let [^longs st (.st b) ^longs ks (.keys b)
        idx (aget st ST-KEY-IDX)
        k (aget ks idx)
        stop (max 0 (- idx (aget st ST-HALFMOVE)))]
    (loop [i (- idx 2)]
      (cond
        (< i stop) false
        (= k (aget ks i)) true
        :else (recur (- i 2))))))

(defn key-idx
  "Index of the current position's key in the key history (st[ST-KEY-IDX])."
  ^long [^Board b]
  (aget ^longs (.st b) ST-KEY-IDX))

(defn repetition-draw?
  "Search draw rule, given the key index of the search root: true when the
  current position repeats one at or after the root, or repeats positions from
  before the root at least twice (making this its third occurrence). Looks back
  no further than the last capture, pawn move or null move."
  [^Board b ^long root-idx]
  (let [^longs st (.st b) ^longs ks (.keys b)
        idx (aget st ST-KEY-IDX)
        k (aget ks idx)
        stop (max 0 (- idx (aget st ST-HALFMOVE)))]
    (loop [i (- idx 2) earlier 0]
      (cond
        (< i stop) false
        (not= k (aget ks i)) (recur (- i 2) earlier)
        (>= i root-idx) true
        (>= earlier 1) true
        :else (recur (- i 2) (inc earlier))))))
