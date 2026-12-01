(ns clechecs.game
  "A game in progress as one immutable value: positions, moves, redo stack,
  players and level, with pure functions over it."
  (:require [clechecs.engine :as engine]
            [clechecs.position :as pos]))

(defn new-game
  "A fresh game. Options: :players {:white :black} (default both :human),
  :level (default :novice), :start (default the standard start position)."
  [{:keys [players level start]}]
  {:positions [(or start pos/start)]
   :moves []
   :redo []
   :players (merge {:white :human :black :human} players)
   :level (or level :novice)})

(defn position [g] (peek (:positions g)))
(defn turn [g] (:turn (position g)))
(defn last-move [g] (peek (:moves g)))

(defn history
  "Every position before the current one."
  [g]
  (pop (:positions g)))

(defn result
  "nil while the game is on, else {:outcome :white|:black|:draw :reason kw}."
  [g]
  (let [p (position g)
        key-of #(select-keys % [:board :turn :castling :ep])
        k (key-of p)]
    (case (engine/status p)
      :checkmate {:outcome (if (= :white (:turn p)) :black :white) :reason :checkmate}
      :stalemate {:outcome :draw :reason :stalemate}
      :insufficient-material {:outcome :draw :reason :insufficient-material}
      (cond
        (<= 3 (count (filter #(= k (key-of %)) (:positions g))))
        {:outcome :draw :reason :threefold}
        (<= 100 (:halfmove p)) {:outcome :draw :reason :fifty-move}))))

(defn computer-to-move?
  [g]
  (and (nil? (result g))
       (= :computer (get-in g [:players (turn g)]))))

(defn play
  "The game after move, or nil if the move is illegal or the game is over.
  With {:ignore-draws? true} an automatic draw (repetition, fifty moves,
  insufficient material) does not end the game: any legal move is accepted,
  as when reading a PGN."
  ([g move] (play g move nil))
  ([g move {:keys [ignore-draws?]}]
   (let [move (cond-> (select-keys move [:from :to])
                (some? (:promo move)) (assoc :promo (:promo move)))]
     (when (and (or ignore-draws? (nil? (result g))) (engine/legal? (position g) move))
       (-> g
           (update :positions conj (engine/make-move (position g) move))
           (update :moves conj move)
           (assoc :redo []))))))

(defn- step-back [g]
  (-> g
      (update :positions pop)
      (update :moves pop)
      (update :redo #(into [(last-move g)] %))))

(defn- step-forward [g]
  (let [[m & more] (:redo g)]
    (-> g
        (update :positions conj (engine/make-move (position g) m))
        (update :moves conj m)
        (assoc :redo (vec more)))))

(defn undo
  "Take back one ply; no-op when there is nothing to undo."
  [g]
  (if (seq (:moves g)) (step-back g) g))

(defn redo
  "Replay one undone ply; no-op when there is nothing to redo."
  [g]
  (if (seq (:redo g)) (step-forward g) g))

(defn- human-to-move? [g] (= :human (get-in g [:players (turn g)])))
(defn- any-human? [g] (some #(= :human %) (vals (:players g))))

(defn undo-turn
  "Step back to the nearest earlier position with a human to move (at least
  one ply, or to the start if there is none). One ply when no human plays."
  [g]
  (if (empty? (:moves g))
    g
    (let [g1 (step-back g)]
      (loop [g1 g1]
        (if (or (not (any-human? g)) (human-to-move? g1) (empty? (:moves g1)))
          g1
          (recur (step-back g1)))))))

(defn redo-turn
  "Replay plies until a human is to move (at least one), or nothing is left."
  [g]
  (if (empty? (:redo g))
    g
    (loop [g1 (step-forward g)]
      (if (or (not (any-human? g)) (human-to-move? g1) (empty? (:redo g1)))
        g1
        (recur (step-forward g1))))))

(defn- taken
  "The piece removed by move m played from position p, or nil."
  [p {:keys [from to]}]
  (let [board (:board p)
        piece (board from)]
    (or (board to)
        (when (and (#{:wP :bP} piece) (not= (mod from 8) (mod to 8)))
          (board (+ (* 8 (quot from 8)) (mod to 8)))))))

(defn captured
  "{:white [piece…] :black [piece…]}: pieces of each colour taken, in order."
  [g]
  (reduce (fn [acc [p m]]
            (if-let [pc (taken p m)]
              (update acc (if (#{\w} (first (name pc))) :white :black) conj pc)
              acc))
          {:white [] :black []}
          (map vector (:positions g) (:moves g))))

(defn moves-uci
  "UCI strings of the moves, or nil unless the game began at the standard start."
  [g]
  (when (= pos/start (first (:positions g)))
    (mapv pos/uci (:moves g))))
