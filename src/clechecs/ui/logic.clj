(ns clechecs.ui.logic
  "The whole behaviour of the app as one pure function: (step state event)
  returns [state' effects]. No window, no threads, no files: the shell feeds
  events in and carries the effects out, in order.

  State: :game :mode :search-id :thinking? :animating? :pending-promotion
  :hint :hinting? :flipped? :prefs, and :touched (absent or nil until a piece
  is touched). :hinting? is true while a hint search is out; :search-id counts
  every search issued or invalidated, and replies carrying any other id are
  dropped.

  With [:prefs :highlights?] false the board is plain: every [:highlights …]
  carries nothing, Hint is unavailable, and the board is told not to mark legal
  targets ([:show-targets false]).

  With [:prefs :touch-move?] true, the first piece of the side to move that the
  player takes hold of (:piece-touched), if it has a legal move, becomes
  :touched: it is the only piece that may move, and the board keeps it in hand
  ([:lock-selection sq]) until it moves or the position is replaced
  ([:lock-selection nil]). While a piece is touched Hint is unavailable; the
  touch cancels a hint search and clears a shown hint."
  (:require [clojure.string :as str]
            [clechecs.engine :as engine]
            [clechecs.engine.levels :as levels]
            [clechecs.game :as g]
            [clechecs.notation :as n]
            [clechecs.position :as p]
            [clechecs.prefs :as prefs]))

(def ^:private mode-players
  {:white-vs-computer {:white :human :black :computer}
   :computer-vs-black {:white :computer :black :human}
   :human-vs-human {:white :human :black :human}
   :computer-vs-computer {:white :computer :black :computer}})

(def ^:private bad-fen "That isn't a valid chess position.")
(def ^:private bad-pgn "Couldn't read that PGN file.")
(def ^:private engine-failed "The computer couldn't find a move. You can undo or start a new game.")
(def ^:private engine-failed-unattended "The computer couldn't find a move. Start a new game to continue.")

(defn init
  "A new game in the saved mode and level."
  [saved]
  (let [saved (merge prefs/defaults saved)
        mode (:mode saved)]
    {:game (g/new-game {:players (mode-players mode) :level (:level saved)})
     :mode mode
     :search-id 0
     :thinking? false
     :animating? false
     :pending-promotion nil
     :hint nil
     :hinting? false
     :flipped? (= :computer-vs-black mode)
     :prefs saved}))

;; ---------------------------------------------------------------- queries

(defn- colour-of [piece] (if (= \w (first (name piece))) :white :black))
(defn- over? [s] (some? (g/result (:game s))))
(defn- busy? [s] (boolean (or (:animating? s) (:thinking? s) (:pending-promotion s))))

(defn- human-to-move? [s]
  (= :human (get-in s [:game :players (g/turn (:game s))])))

(defn- king-square [pos colour]
  (let [king (if (= :white colour) :wK :bK)]
    (first (keep-indexed #(when (= king %2) %1) (:board pos)))))

(defn- highlights-on? [s] (not (false? (get-in s [:prefs :highlights?]))))
(defn- touch-move-on? [s] (true? (get-in s [:prefs :touch-move?])))

(defn- computers-only? [s]
  (every? #{:computer} (vals (get-in s [:game :players]))))

(def ^:private no-highlights {:last-move nil :check nil :hint nil})

(defn- highlights
  "The markings for the board: none at all when highlights are off."
  [s]
  (if-not (highlights-on? s)
    no-highlights
    (let [game (:game s)
          pos (g/position game)
          m (g/last-move game)]
      {:last-move (when m [(:from m) (:to m)])
       :check (when (engine/in-check? pos) (king-square pos (:turn pos)))
       :hint (:hint s)})))

(defn- animation
  "The :animate payload for move m played from pos."
  [pos {:keys [from to promo]}]
  (let [board (:board pos)
        piece (board from)
        pawn? (#{:wP :bP} piece)]
    {:from from
     :to to
     :captured-sq (cond
                    (board to) to
                    (and pawn? (not= (mod from 8) (mod to 8))) (+ (* 8 (quot from 8)) (mod to 8)))
     :rook (when (and (#{:wK :bK} piece) (= 2 (abs (- to from))))
             (if (> to from)
               {:from (+ from 3) :to (+ from 1)}
               {:from (- from 4) :to (- from 1)}))
     :promo (when promo
              (keyword (str (subs (name piece) 0 1) (str/upper-case (name promo)))))}))

;; ---------------------------------------------------------------- [state effects] steps

(defn- cancel-pending
  "Invalidate a running search or pending hint, emitting one :cancel-search."
  [[s fx :as sf]]
  (if (or (:thinking? s) (:hinting? s))
    [(-> s (update :search-id inc) (assoc :thinking? false :hinting? false))
     (conj fx [:cancel-search])]
    sf))

(defn- think [[s fx]]
  (let [id (inc (:search-id s))
        game (:game s)]
    [(assoc s :search-id id :thinking? true)
     (conj fx [:think {:search-id id
                       :level (:level game)
                       :request {:pos (g/position game)
                                 :history (g/history game)
                                 :moves-uci (g/moves-uci game)}}])]))

(defn- think-if-due [[s _ :as sf]]
  (if (g/computer-to-move? (:game s)) (think sf) sf))

(defn- topple [[s fx :as sf]]
  (if-let [{:keys [outcome]} (g/result (:game s))]
    [s (conj fx [:topple (case outcome
                           :white #{:black}
                           :black #{:white}
                           :draw #{:white :black})])]
    sf))

(defn- release-touch
  "End a Touch-Move obligation, if there is one, and free the board's selection."
  [[s fx :as sf]]
  (if (:touched s)
    [(assoc s :touched nil) (conj fx [:lock-selection nil])]
    sf))

(defn- show-game
  "Replace the game outright: cancel any search, end any Touch-Move obligation,
  show the board, topple the kings of a finished game, and let the computer
  think if it is to move. With highlights off it also tells the board so
  ([:show-targets false]); the board starts out showing targets, so with them
  on there is nothing to say."
  [sf game]
  (let [[s fx] (release-touch (cancel-pending sf))]
    (-> [(assoc s :game game :thinking? false :animating? false
                :pending-promotion nil :hint nil :hinting? false)
         (cond-> fx
           (not (highlights-on? s)) (conj [:show-targets false])
           true (conj [:show-position (:board (g/position game))]))]
        topple
        think-if-due)))

(defn- play-move
  "Play a legal move with animation, or nil if game/play refuses it."
  [[s fx] move]
  (let [game (:game s)]
    (when-let [game' (g/play game move)]
      [(assoc s :game game' :animating? true :hint nil :pending-promotion nil)
       (conj fx [:animate (animation (g/position game) move)])])))

(defn- accept-human [s move]
  (if (g/play (:game s) move)
    (play-move (release-touch (cancel-pending [s []])) move)
    [(assoc s :pending-promotion nil) [[:snap-back]]]))

(defn- with-highlights
  "Add [:highlights …] after the board effect when any highlight changed and
  the step has not already said what they are."
  [before [s fx]]
  (let [h (highlights s)]
    (if (or (= h (highlights before)) (some #(= :highlights (first %)) fx))
      [s fx]
      (let [i (first (keep-indexed #(when (#{:animate :show-position} (first %2)) %1) fx))
            at (if i (inc i) (count fx))]
        [s (-> (subvec fx 0 at) (conj [:highlights h]) (into (subvec fx at)))]))))

;; ---------------------------------------------------------------- events

(defmulti ^:private handle (fn [_ event] (:type event)))

(defmethod handle :default [s _] [s []])

(defmethod handle :new-game [s {:keys [mode]}]
  (let [mode (or mode (:mode s))]
    (if-let [players (mode-players mode)]
      (let [flipped? (= :computer-vs-black mode)
            prefs' (assoc (:prefs s) :mode mode)
            [s' fx] (cancel-pending [s []])
            [s' fx] (show-game [(assoc s' :mode mode :flipped? flipped? :prefs prefs')
                                (conj fx [:set-flipped flipped?])]
                               (g/new-game {:players players :level (get-in s [:prefs :level])}))]
        [s' (cond-> fx (not= prefs' (:prefs s)) (conj [:save-prefs prefs']))])
      [s []])))

(defmethod handle :board-move [s {:keys [from to]}]
  (if (or (busy? s) (over? s) (not (human-to-move? s)) (not (int? from)) (not (int? to))
          (and (:touched s) (not= from (:touched s))))
    [s [[:snap-back]]]
    (let [ms (filter #(and (= from (:from %)) (= to (:to %)))
                     (engine/legal-moves (g/position (:game s))))]
      (cond
        (some #(nil? (:promo %)) ms) (accept-human s {:from from :to to})
        (seq ms) [(assoc s :pending-promotion {:from from :to to})
                  [[:ask-promotion {:from from :to to}]]]
        :else [s [[:snap-back]]]))))

(defmethod handle :promotion-chosen [s {:keys [piece]}]
  (let [{:keys [from to]} (:pending-promotion s)]
    (if (and from (#{:q :r :b :n} piece))
      (accept-human (assoc s :pending-promotion nil) {:from from :to to :promo piece})
      [s []])))

(defmethod handle :promotion-cancelled [s _]
  (if (:pending-promotion s)
    [(assoc s :pending-promotion nil) [[:snap-back]]]
    [s []]))

(defmethod handle :animation-done [s _]
  (if (:animating? s)
    (let [sf [(assoc s :animating? false) []]]
      (if (over? s) (topple sf) (think-if-due sf)))
    [s []]))

(defmethod handle :engine-move [s {:keys [search-id move]}]
  (if (and (:thinking? s) (= search-id (:search-id s)))
    (let [sf [(assoc s :thinking? false) []]]
      (or (play-move sf move) sf))
    [s []]))

(defmethod handle :engine-failed [s {:keys [search-id]}]
  (if (and (or (:thinking? s) (:hinting? s)) (= search-id (:search-id s)))
    [(assoc s :thinking? false :hinting? false)
     [[:alert (if (computers-only? s) engine-failed-unattended engine-failed)]]]
    [s []]))

(defn- hint-allowed? [s]
  (not (or (not (highlights-on? s)) (busy? s) (over? s) (not (human-to-move? s)) (:hinting? s) (:hint s)
           (:touched s))))

(defmethod handle :hint [s _]
  (if-not (hint-allowed? s)
    [s []]
    (let [id (inc (:search-id s))
          game (:game s)]
      [(assoc s :search-id id :hinting? true)
       [[:hint-search {:search-id id :pos (g/position game) :history (g/history game)}]]])))

(defmethod handle :hint-result [s {:keys [search-id move]}]
  (if (and (:hinting? s) (= search-id (:search-id s)))
    [(assoc s :hinting? false :hint (when move [(:from move) (:to move)])) []]
    [s []]))

(defn- rewind
  "Undo or redo with f; nothing happens while the computers play each other."
  [s f]
  (let [game' (f (:game s))]
    (if (or (computers-only? s) (= game' (:game s)))
      [s []]
      (show-game [s []] game'))))

(defmethod handle :undo [s _] (rewind s g/undo-turn))
(defmethod handle :redo [s _] (rewind s g/redo-turn))

(defmethod handle :set-level [s {:keys [level]}]
  (let [s' (-> s (assoc-in [:prefs :level] level) (assoc-in [:game :level] level))]
    (if (and (levels/level level) (not= s s'))
      [s' (if (not= (:prefs s) (:prefs s')) [[:save-prefs (:prefs s')]] [])]
      [s []])))

(defmethod handle :set-highlights [s {:keys [on?]}]
  (if (or (not (boolean? on?)) (= on? (highlights-on? s)))
    [s []]
    (let [[unhinted fx] (if (:hinting? s)       ; only a hint search: the computer's goes on
                          [(-> s (update :search-id inc) (assoc :hinting? false)) [[:cancel-search]]]
                          [s []])
          s' (-> unhinted (assoc-in [:prefs :highlights?] on?) (assoc :hint nil))]
      [s' (conj fx [:show-targets on?] [:highlights (highlights s')] [:save-prefs (:prefs s')])])))

(defmethod handle :set-touch-move [s {:keys [on?]}]
  (if (or (not (boolean? on?)) (= on? (touch-move-on? s)))
    [s []]
    (let [[s' fx] (release-touch [(assoc-in s [:prefs :touch-move?] on?) []])]
      [s' (conj fx [:save-prefs (:prefs s')])])))

(declare targets)

(defmethod handle :piece-touched [s {:keys [sq]}]
  (if (and (touch-move-on? s) (nil? (:touched s)) (seq (targets s sq)))
    ;; no Hint while a piece is touched: a hint search out is cancelled and a
    ;; shown hint cleared (with-highlights then reports the cleared hint)
    (let [[unhinted fx] (if (:hinting? s)
                          [(-> s (update :search-id inc) (assoc :hinting? false)) [[:cancel-search]]]
                          [s []])]
      [(assoc unhinted :touched sq :hint nil) (conj fx [:lock-selection sq])])
    [s []]))

(defmethod handle :flip [s _]
  (let [b (not (:flipped? s))]
    [(assoc s :flipped? b) [[:set-flipped b]]]))

(defmethod handle :reset-view [s _] [s [[:reset-view]]])

(defmethod handle :window-resized [s {:keys [width height]}]
  (let [s' (assoc-in s [:prefs :window] {:width width :height height})]
    (if (and (pos-int? width) (pos-int? height) (not= s s'))
      [s' [[:save-prefs (:prefs s')]]]
      [s []])))

(defn- new-from [s game]
  (assoc game :players (mode-players (:mode s)) :level (:level (:game s))))

(defmethod handle :paste-fen [s {:keys [text]}]
  (let [pos (when (string? text) (some-> (p/parse-fen (str/trim text)) engine/normalise))]
    (if (and pos (engine/valid-position? pos))
      (show-game [s []] (new-from s (g/new-game {:start pos})))
      [s [[:alert bad-fen]]])))

(defmethod handle :open-pgn [s {:keys [text]}]
  (let [parsed (try (n/parse-pgn text) (catch Exception e e))]
    (if (instance? Exception parsed)
      (let [ply (:ply (ex-data parsed))]
        [s [[:alert (str bad-pgn (when (and (int? ply) (pos? ply))
                                   (str " The problem is at move " (quot (inc ply) 2) ".")))]]])
      (show-game [s []] (new-from s parsed)))))

(defn step
  "[state' effects] after event; effects are vectors in the order to carry them out."
  [s event]
  (with-highlights s (handle s event)))

;; ---------------------------------------------------------------- views

(defn title
  "Window title: whose turn or the result, the level when a computer plays,
  and the last move."
  [s]
  (let [game (:game s)
        status (if-let [{:keys [outcome]} (g/result game)]
                 (case outcome :white "1–0" :black "0–1" :draw "½–½")
                 (str (if (= :white (g/turn game)) "White" "Black") "'s turn"))
        level (when (some #{:computer} (vals (:players game)))
                (str "  –  " (:name (levels/level (:level game)))))
        m (g/last-move game)
        move (when m
               (let [before (peek (g/history game))]
                 (str "  (" (:fullmove before)
                      (if (= :white (:turn before)) ". " ". ... ")
                      (n/san before m) ")")))]
    (str status level move)))

(defn fen-text [s] (p/fen (g/position (:game s))))

(defn pgn-text [s date] (n/pgn (:game s) date))

(defn targets
  "Legal destination squares for the piece on from, when a human may move it
  now. With a piece touched (Touch-Move), every other piece has none."
  [s from]
  (let [pos (g/position (:game s))
        piece (when (int? from) (get (:board pos) from))
        touched (:touched s)]
    (if (and piece (= (:turn pos) (colour-of piece)) (human-to-move? s)
             (not (over? s)) (not (busy? s)) (or (nil? touched) (= from touched)))
      (into #{} (comp (filter #(= from (:from %))) (map :to)) (engine/legal-moves pos))
      #{})))

(defn input-sides
  "The sides whose pieces may be picked up now: the side to move when a human
  plays it and nothing is in the way (no search, animation, promotion choice,
  finished game), else #{}."
  [s]
  (if (and (human-to-move? s) (not (over? s)) (not (busy? s)))
    #{(g/turn (:game s))}
    #{}))

(defn menu-state
  "Which commands can do something now: {:undo :redo :hint :level} booleans."
  [s]
  (let [game (:game s)]
    {:undo (and (not (computers-only? s)) (boolean (seq (:moves game))))
     :redo (and (not (computers-only? s)) (boolean (seq (:redo game))))
     :hint (hint-allowed? s)
     :level (boolean (some #{:computer} (vals (:players game))))}))

(defn toggles
  "The values of the menu's check items: {:highlights? boolean :touch-move? boolean}."
  [s]
  {:highlights? (highlights-on? s) :touch-move? (touch-move-on? s)})

(def ^:private san-cache
  "The SAN of the last game the move list was drawn for:
  {:start position :moves [move …] :sans [text …]}."
  (atom nil))

(defn- sans-of
  "The SAN of every move of game, as n/san-list, but reusing the moves already
  written for an earlier state of the same game: an unchanged game costs
  nothing, one more move costs one move's work, an undo nothing."
  [game]
  (let [{:keys [start moves sans]} @san-cache
        ms (:moves game)
        n (count moves)
        k (count ms)]
    (if (and (= start (first (:positions game)))
             (if (<= n k) (= moves (subvec ms 0 n)) (= ms (subvec moves 0 k))))
      (if (<= n k)
        (let [sans (into sans (map n/san (subvec (:positions game) n k) (subvec ms n)))]
          (reset! san-cache {:start start :moves ms :sans sans})
          sans)
        (subvec sans 0 k))
      (let [sans (mapv n/san (:positions game) ms)]
        (reset! san-cache {:start (first (:positions game)) :moves ms :sans sans})
        sans))))

(defn move-rows
  "The move list as rows [\"n.\" white black], black \"\" until played; a game
  begun with Black to move shows \"…\" in White's first cell."
  [s]
  (let [game (:game s)
        start (or (first (g/history game)) (g/position game))
        sans (sans-of game)
        sans (if (and (seq sans) (= :black (:turn start))) (into ["…"] sans) sans)]
    (vec (map-indexed (fn [i [w b]] [(str (+ (:fullmove start) i) ".") w (or b "")])
                      (partition-all 2 sans)))))

(defn resync
  "[state' effects] that put the board back in step with the game after
  something went wrong in the shell: any search or hint is dropped, a running
  animation or promotion choice is forgotten, the position, highlights, the
  target-marking setting and fallen kings are shown again, a touched piece is
  locked in hand again, and the computer is asked if it is to move."
  [s]
  (let [touched (:touched s)
        [s' fx] (show-game [(dissoc s :touched) []] (:game s))]
    [(cond-> s' touched (assoc :touched touched))
     (cond-> (conj fx [:highlights (highlights s')])
       (highlights-on? s') (conj [:show-targets true])
       touched (conj [:lock-selection touched]))]))
