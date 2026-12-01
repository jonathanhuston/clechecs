(ns clechecs.ladder
  "Self-play matches between players, and the level-tuning schedule.
  A player is (fn [game] -> move map). Run the whole schedule with
  `clojure -Srepro -M:dev -m clechecs.ladder`, or single matches by name,
  optionally with a game count: `... -m clechecs.ladder novice-v-mimic2:80`.
  Prints one line per finished game to stderr and a Markdown table to stdout."
  (:require [clojure.string :as str]
            [clechecs.engine :as e]
            [clechecs.engine.book :as book]
            [clechecs.engine.levels :as levels]
            [clechecs.engine.mimic :as mimic]
            [clechecs.game :as g]
            [clechecs.position :as p])
  (:import [java.util.concurrent Callable ExecutorCompletionService Executors]))

(def max-moves
  "A game still running after this many moves (by each side) is a draw."
  200)

(def time-scale
  "The ladder plays the time-based levels at this share of their :time-ms."
  0.1)

;; ---------------------------------------------------------------- players

(defn level-player
  "Plays like the level with id level-id, synchronously and without the book:
  the level's :max-depth and :noise, its :time-ms times time-scale."
  [level-id time-scale]
  (let [lv (or (levels/level level-id) (throw (ex-info "Unknown level" {:level-id level-id})))
        opts (cond-> (select-keys lv [:max-depth :noise])
               (:time-ms lv) (assoc :time-ms (max 1 (long (* (double time-scale) (long (:time-ms lv)))))))]
    (fn [game]
      (:move (e/search (g/position game) (assoc opts :history (g/history game)))))))

(defn mimic-player
  "Plays like Diamond Chess at strength 1, 2 or 3."
  [strength]
  (fn [game] (mimic/mimic-move (g/position game) strength)))

;; ---------------------------------------------------------------- games

(defn- opening-game
  "The game after playing the UCI moves of line from the start, or nil when a
  move of the line is illegal."
  [line]
  (reduce (fn [game u] (or (some->> (p/parse-uci u) (g/play game)) (reduced nil)))
          (g/new-game {})
          line))

(defn play-game
  "Play white against black from the opening line. Returns :white, :black or
  :draw; a game still running after max-moves moves is a draw."
  [white black line]
  (loop [game (opening-game line)]
    (if-let [r (g/result game)]
      (:outcome r)
      (if (>= (count (:moves game)) (* 2 max-moves))
        :draw
        (let [player (if (= :white (g/turn game)) white black)
              mv (player game)]
          (recur (or (g/play game mv)
                     (throw (ex-info "Illegal move from player" {:move mv})))))))))

(defn- openings
  "The book lines that are legal from the start, in order."
  []
  (filterv opening-game (book/lines)))

(defn play-match
  "Play n games between players a and b, colours alternating, each pair of
  games (same opening, colours swapped) starting from the next book line,
  cycling through the lines. Options: :games n, :parallel (concurrent games,
  default 1), :on-game (called with {:index i :a-white? bool :line line
  :outcome :a|:b|:draw} after each game). Returns {:a wins :b wins :draws n}."
  [a b {:keys [games parallel on-game] :or {parallel 1}}]
  (let [lines (openings)
        jobs (for [i (range games)]
               (let [line (nth lines (mod (quot i 2) (count lines)))
                     a-white? (even? i)]
                 (fn []
                   (let [o (if a-white? (play-game a b line) (play-game b a line))
                         outcome (case o
                                   :draw :draw
                                   :white (if a-white? :a :b)
                                   :black (if a-white? :b :a))
                         r {:index i :a-white? a-white? :line line :outcome outcome}]
                     (when on-game (on-game r))
                     outcome))))
        pool (Executors/newFixedThreadPool (int parallel))
        ecs (ExecutorCompletionService. pool)]
    (try
      (doseq [job jobs] (.submit ecs ^Callable job))
      (let [outcomes (doall (repeatedly games #(.get (.take ecs))))
            freq (frequencies outcomes)]
        {:a (freq :a 0) :b (freq :b 0) :draws (freq :draw 0)})
      (finally (.shutdownNow pool)))))

;; ---------------------------------------------------------------- schedule

(def schedule
  "The acceptance table: [name player-a player-b games min-score max-score]."
  [["terrible-v-mimic1" [:level :terrible] [:mimic 1] 40 0.40 0.60]
   ["novice-v-mimic2"   [:level :novice]   [:mimic 2] 40 0.40 0.60]
   ["decent-v-mimic3"   [:level :decent]   [:mimic 3] 40 0.40 0.60]
   ["novice-v-terrible" [:level :novice]   [:level :terrible] 40 0.65 1.0]
   ["decent-v-novice"   [:level :decent]   [:level :novice] 40 0.65 1.0]
   ["strong-v-decent"   [:level :strong]   [:level :decent] 40 0.65 1.0]
   ["fierce-v-strong"   [:level :fierce]   [:level :strong] 40 0.60 1.0]
   ["fierce-v-mimic3"   [:level :fierce]   [:mimic 3] 20 0.95 1.0]])

(defn- player [[kind x]]
  (case kind
    :level (level-player x time-scale)
    :mimic (mimic-player x)))

(defn- pct [x] (format "%.1f %%" (* 100.0 (double x))))

(defn run-row
  "Play one schedule row with n games; returns the result row."
  [[nm a b _ lo hi] n parallel]
  (let [done (atom 0)
        start (System/nanoTime)
        r (play-match (player a) (player b)
                      {:games n :parallel parallel
                       :on-game (fn [{:keys [index a-white? line outcome]}]
                                  (binding [*out* *err*]
                                    (println (format "%s game %d/%d (#%d, first-named %s, %s): %s"
                                                     nm (swap! done inc) n index
                                                     (if a-white? "White" "Black")
                                                     (str/join " " (take 4 line))
                                                     (name outcome)))
                                    (flush)))})
        score (/ (+ (:a r) (* 0.5 (:draws r))) (double n))]
    (assoc r :name nm :games n :score score :lo lo :hi hi
           :pass? (<= (double lo) score (double hi))
           :minutes (/ (- (System/nanoTime) start) 6e10))))

(defn- required [lo hi]
  (if (>= (double hi) 1.0) (str "≥ " (pct lo)) (str (pct lo) " – " (pct hi))))

(defn table
  "Markdown table of result rows."
  [rows]
  (str/join
   "\n"
   (concat ["| Match | Games | Wins | Draws | Losses | Score | Required | Pass |"
            "|---|---|---|---|---|---|---|---|"]
           (for [{:keys [name games a b draws score lo hi pass?]} rows]
             (format "| %s | %d | %d | %d | %d | %s | %s | %s |"
                     name games a draws b (pct score) (required lo hi) (if pass? "yes" "NO"))))))

(defn -main
  "Run the whole schedule, or the named rows (name or name:games)."
  [& args]
  (let [by-name (into {} (map (juxt first identity)) schedule)
        picks (if (seq args)
                (for [arg args]
                  (let [[nm n] (str/split arg #":")
                        row (or (by-name nm) (throw (ex-info (str "Unknown match " nm) {})))]
                    [row (if n (parse-long n) (nth row 3))]))
                (map (juxt identity #(nth % 3)) schedule))
        settings (str/join ", " (map #(pr-str (dissoc % :name :book?)) levels/levels))]
    (binding [*out* *err*] (println "Levels:" settings "time scale" time-scale))
    (let [rows (mapv (fn [[row n]] (run-row row n 6)) picks)]
      (println (table rows))
      (shutdown-agents))))
