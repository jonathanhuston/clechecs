(ns clechecs.engine
  "The engine boundary: rules over ordinary immutable position maps and move
  maps ({:from sq :to sq} plus :promo :q|:r|:b|:n). Everything else in the app
  talks to the engine through this namespace."
  (:require [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as mg]
            [clechecs.engine.search :as search])
  (:import [clechecs.engine.board Board]
           [java.util.concurrent.atomic AtomicBoolean]))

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
  to and promotion piece match, or nil when mv is not legal. An explicit
  `:promo nil` counts as no promotion piece."
  [^Board bd mv]
  (let [want (cond-> {:from (:from mv) :to (:to mv)}
               (some? (:promo mv)) (assoc :promo (:promo mv)))]
    (some (fn [m] (when (= (decode-move m) want) m))
          (legal-encoded bd))))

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

(def ^:private castling-homes
  "Castling right -> [king king-square rook rook-square] it needs."
  {:K [:wK 4 :wR 7] :Q [:wK 4 :wR 0] :k [:bK 60 :bR 63] :q [:bK 60 :bR 56]})

(defn- ep-consistent?
  "True when pos's :ep square could follow a double pawn push: rank 6 with
  White to move (rank 3 with Black), empty, the pawn's starting square behind it
  empty, and an enemy pawn on the square in front of it."
  [{:keys [board turn ep]}]
  (let [ep (long ep)
        white? (= :white turn)
        [rank from pawn-sq pawn] (if white? [5 (+ ep 8) (- ep 8) :bP] [2 (- ep 8) (+ ep 8) :wP])]
    (and (= rank (quot ep 8))
         (nil? (board ep))
         (nil? (board from))
         (= pawn (board pawn-sq)))))

(defn normalise
  "pos with the castling rights and en-passant square its pieces cannot back up
  removed: a right goes when its king or rook is off its home square, :ep goes
  unless a pawn can just have double-pushed past it. For positions read from
  outside (FEN, PGN); positions from `make-move` are already consistent."
  [pos]
  (let [board (:board pos)
        right-ok? (fn [r] (let [[k ks rk rs] (castling-homes r)]
                            (and (= k (board ks)) (= rk (board rs)))))]
    (cond-> (update pos :castling #(into #{} (filter right-ok?) %))
      (and (:ep pos) (not (ep-consistent? pos))) (assoc :ep nil))))

;; ---------------------------------------------------------------- search

(defn- search*
  [pos opts also-cancel]
  (let [r (search/search! (b/from-position pos (vec (or (:history opts) []))) opts also-cancel)]
    (assoc r
           :move (some-> (:move r) long decode-move)
           :pv (mapv (fn [m] (decode-move (long m))) (:pv r)))))

(defn search
  "Best move for the side to move in pos. Returns
  {:move mv :score cp :depth d :nodes n :pv [mv ...] :time-ms t} with moves as
  move maps; :move is nil when there is no legal move. Options (nil meaning
  absent) are those of `clechecs.engine.search/search!` — :max-depth, :time-ms,
  :cancel (a single AtomicBoolean), :noise, :seed, :tt-bits — plus :history,
  the earlier positions of the game, oldest first, for repetition detection."
  [pos opts]
  (search* pos opts nil))

(defn search-async
  "Run `search` on a daemon thread named clechecs-search and call `callback`
  with the result on that thread. Returns a zero-argument function that cancels
  the search; once it has been called the callback is never called. A :cancel
  AtomicBoolean in opts stops the search the same way. A cancel that races with
  completion may still let the callback run once, so callers must be prepared
  to discard a stale result. An exception in the search or the callback is
  printed to stderr; when the search itself throws and was not cancelled, the
  callback is then called with {:move nil :error throwable}."
  [pos opts callback]
  (let [own (AtomicBoolean.)
        ^AtomicBoolean given (:cancel opts)
        cancelled? (fn [] (or (.get own) (and given (.get given))))
        body (fn []
               (try
                 (let [r (try (search* pos opts own)
                              (catch Throwable t
                                (.printStackTrace t)
                                {:move nil :error t}))]
                   (when-not (cancelled?) (callback r)))
                 (catch Throwable t
                   (.printStackTrace t))))]
    (doto (Thread. ^Runnable body "clechecs-search")
      (.setDaemon true)
      (.start))
    (fn [] (.set own true))))
