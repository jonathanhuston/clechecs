(ns clechecs.engine
  "The engine boundary: rules over ordinary immutable position maps and move
  maps ({:from sq :to sq} plus :promo :q|:r|:b|:n). Everything else in the app
  talks to the engine through this namespace."
  (:require [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as mg])
  (:import [clechecs.engine.board Board]))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- moves

(def ^:private promo-by-index
  "Promotion piece for (bit-and flag 3) on a promotion flag (8-15)."
  [:n :b :r :q])

(defn- decode-move
  "Move map for an engine-encoded move long. Inverse of `encode-move` up to
  the flag, which a move map never carries."
  [^long m]
  (let [flag (b/move-flag m)
        base {:from (b/move-from m) :to (b/move-to m)}]
    (if (>= flag b/PROMO-N)
      (assoc base :promo (promo-by-index (bit-and flag 3)))
      base)))

(defn- legal-encoded
  "Vector of engine-encoded legal moves of the side to move on board bd."
  [^Board bd]
  (let [buf (long-array 256)
        n (mg/gen-legal! bd buf 0)]
    (vec (take n (seq buf)))))

(defn- encode-move
  "Engine-encoded long for move map mv on board bd: the legal move whose from,
  to and promotion piece match, or nil when mv is not legal."
  [^Board bd mv]
  (some (fn [m] (when (= (decode-move m) (select-keys mv [:from :to :promo])) m))
        (legal-encoded bd)))

(defn legal-moves
  "Vector of move maps for every legal move in pos."
  [pos]
  (mapv decode-move (legal-encoded (b/from-position pos))))

(defn legal?
  "True when move map mv is legal in pos."
  [pos mv]
  (some? (encode-move (b/from-position pos) mv)))

(defn make-move
  "Position after playing mv. Throws ex-info {:type :illegal-move} if mv is not legal."
  [pos mv]
  (let [bd (b/from-position pos)
        m (encode-move bd mv)]
    (when-not m
      (throw (ex-info "Illegal move" {:type :illegal-move :move mv})))
    (b/make! bd m)
    (b/to-position bd)))

(defn in-check?
  "True when the side to move in pos is in check."
  [pos]
  (mg/in-check? (b/from-position pos)))

;; ---------------------------------------------------------------- status

(defn- square-colour [s] (mod (+ (quot s 8) (mod s 8)) 2))

(defn- insufficient-material?
  "K v K, K + one minor v K, or K+B v K+B with the bishops on one square colour."
  [pos]
  (let [others (into [] (keep-indexed (fn [s pc] (when (and pc (not (#{:wK :bK} pc))) [pc s])))
                     (:board pos))
        kinds (map first others)]
    (boolean
     (case (count others)
       0 true
       1 (contains? #{:wB :bB :wN :bN} (first kinds))
       2 (and (= #{:wB :bB} (set kinds))
              (apply = (map (comp square-colour second) others)))
       false))))

(defn status
  "One of :ongoing, :checkmate, :stalemate, :insufficient-material."
  [pos]
  (let [bd (b/from-position pos)
        no-moves? (zero? (mg/gen-legal! bd (long-array 256) 0))]
    (cond
      (and no-moves? (mg/in-check? bd)) :checkmate
      no-moves? :stalemate
      (insufficient-material? pos) :insufficient-material
      :else :ongoing)))

;; ---------------------------------------------------------------- validity

(defn valid-position?
  "True when pos has exactly one king a side, no pawns on ranks 1 or 8, and the
  side not to move is not in check. Never throws for a well-formed position map."
  [pos]
  (let [board (:board pos)
        freq (frequencies board)
        edge (concat (subvec board 0 8) (subvec board 56 64))]
    (and (= 1 (freq :wK 0) (freq :bK 0))
         (not-any? #{:wP :bP} edge)
         (let [other (if (= :white (:turn pos)) :black :white)]
           (not (mg/in-check? (b/from-position (assoc pos :turn other))))))))
