(ns clechecs.notation
  "Standard algebraic notation: writing moves (`san`) and reading them (`parse-san`)."
  (:require [clojure.string :as str]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.engine.levels :as levels]
            [clechecs.game :as g]))

(def ^:private piece-letter {:N "N" :B "B" :R "R" :Q "Q" :K "K"})

(defn- kind [piece] (keyword (subs (name piece) 1)))

(defn- file-char [s] (str (char (+ (int \a) (mod s 8)))))
(defn- rank-char [s] (str (inc (quot s 8))))

(defn- castling-move? [pos {:keys [from to]}]
  (and (#{:wK :bK} (get-in pos [:board from]))
       (= 2 (abs (- to from)))))

(defn- capture? [pos {:keys [from to]}]
  (or (some? (get-in pos [:board to]))
      (and (#{:wP :bP} (get-in pos [:board from]))
           (= to (:ep pos)))))

(defn- disambiguation
  "Minimal origin text so that `move` is the only legal move of its piece kind to the square."
  [pos legal {:keys [from to]}]
  (let [piece (get-in pos [:board from])
        rivals (->> legal
                    (filter #(and (= to (:to %))
                                  (not= from (:from %))
                                  (= piece (get-in pos [:board (:from %)]))))
                    (map :from))]
    (cond
      (empty? rivals) ""
      (not-any? #(= (mod from 8) (mod % 8)) rivals) (file-char from)
      (not-any? #(= (quot from 8) (quot % 8)) rivals) (rank-char from)
      :else (p/sq-name from))))

(defn- check-suffix [pos move]
  (let [after (e/make-move pos move)]
    (cond
      (= :checkmate (e/status after)) "#"
      (e/in-check? after) "+"
      :else "")))

(defn- san-body
  "SAN of `move` without check or mate suffix; `legal` are the legal moves of `pos`."
  [pos legal {:keys [from to promo] :as move}]
  (let [piece (get-in pos [:board from])]
    (cond
      (castling-move? pos move) (if (> to from) "O-O" "O-O-O")
      (= :P (kind piece)) (str (when (capture? pos move) (file-char from))
                               (when (capture? pos move) "x")
                               (p/sq-name to)
                               (when promo (str "=" (str/upper-case (name promo)))))
      :else (str (piece-letter (kind piece))
                 (disambiguation pos legal move)
                 (when (capture? pos move) "x")
                 (p/sq-name to)))))

(defn san
  "Standard algebraic notation for a legal `move` of `pos`."
  [pos move]
  (str (san-body pos (e/legal-moves pos) move) (check-suffix pos move)))

(defn- normalise
  "Strip annotation marks and check signs, unify castling zeros and promotion `=`."
  [s]
  (-> s
      (str/replace #"[!?+#]+$" "")
      (str/replace "0" "O")
      (str/replace "=" "")))

(defn parse-san
  "The legal move of `pos` written as `s`, or nil if `s` names no single legal move."
  [pos s]
  (when (string? s)
    (let [target (normalise s)
          legal (e/legal-moves pos)
          matches (filter #(= target (normalise (san-body pos legal %))) legal)]
      (when (and (seq target) (= 1 (count matches)))
        (first matches)))))

;; ---------------------------------------------------------------- PGN

(defn san-list
  "The SAN of every move of game `g`, in order."
  [g]
  (mapv (fn [pos move] (san pos move)) (:positions g) (:moves g)))

(defn- player-name [g colour]
  (if (= :computer (get-in g [:players colour]))
    (str "Cléchecs (" (:name (levels/level (:level g))) ")")
    "Human"))

(defn- result-token [g]
  (if-let [{:keys [outcome]} (g/result g)]
    (case outcome :white "1-0" :black "0-1" :draw "1/2-1/2")
    "*"))

(defn- tag [k v]
  (str "[" k " \"" (str/replace v #"[\\\"]" "\\\\$0") "\"]\n"))

(defn- movetext-tokens [g]
  (let [sans (san-list g)]
    (concat
     (mapcat (fn [i pos text]
               (cond
                 (= :white (:turn pos)) [(str (:fullmove pos) ".") text]
                 (zero? i) [(str (:fullmove pos) "...") text]
                 :else [text]))
             (range) (:positions g) sans)
     [(result-token g)])))

(defn- wrap [tokens width]
  (->> tokens
       (reduce (fn [lines t]
                 (let [line (peek lines)]
                   (if (and line (<= (+ (count line) 1 (count t)) width))
                     (conj (pop lines) (str line " " t))
                     (conj lines t))))
               [])
       (str/join "\n")))

(defn pgn
  "PGN text for game `g`, dated `date-string` (yyyy.mm.dd)."
  [g date-string]
  (let [start (first (:positions g))
        result (result-token g)]
    (str (tag "Event" "Cléchecs game")
         (tag "Site" "?")
         (tag "Date" date-string)
         (tag "Round" "-")
         (tag "White" (player-name g :white))
         (tag "Black" (player-name g :black))
         (tag "Result" result)
         (when (not= p/start start)
           (str (tag "SetUp" "1") (tag "FEN" (p/fen start))))
         "\n"
         (wrap (movetext-tokens g) 80)
         "\n")))

(defn- bad-pgn [message ply]
  (ex-info message {:type :bad-pgn :ply ply}))

(def ^:private result-tokens #{"1-0" "0-1" "1/2-1/2" "*"})
(def ^:private tag-re #"\[\s*(\w+)\s+\"((?:[^\"\\]|\\.)*)\"\s*\]")

(defn- skip-to
  "Index just past the first `c` at or after `i`, or the end of `s`."
  [^String s ^long i c]
  (let [j (.indexOf s (int c) (int i))]
    (if (neg? j) (count s) (inc j))))

(defn- skip-variation [^String s ^long i]
  (loop [i i depth 1]
    (cond
      (or (zero? depth) (>= i (count s))) i
      :else (case (.charAt s i)
              \( (recur (inc i) (inc depth))
              \) (recur (inc i) (dec depth))
              \{ (recur (long (skip-to s (inc i) \})) depth)
              (recur (inc i) depth)))))

(defn- read-pgn
  "{:tags {name value} :moves [token…]} for the first game in `s`."
  [^String s]
  (let [n (count s)]
    (loop [i 0 tags {} moves [] line-start? true]
      (if (>= i n)
        {:tags tags :moves moves}
        (let [c (.charAt s i)]
          (cond
            (Character/isWhitespace c) (recur (inc i) tags moves (or line-start? (= \newline c)))
            (and (= \[ c) line-start?)
            (if (seq moves)
              {:tags tags :moves moves}
              (let [end (skip-to s i \newline)
                    [_ k v] (re-find tag-re (subs s i end))]
                (recur end (if k (assoc tags k (str/replace v #"\\(.)" "$1")) tags) moves true)))
            (and (= \% c) line-start?) (recur (skip-to s i \newline) tags moves true)
            (= \{ c) (recur (skip-to s i \}) tags moves false)
            (= \; c) (recur (skip-to s i \newline) tags moves false)
            (= \( c) (recur (skip-variation s (inc i)) tags moves false)
            (= \$ c) (recur (loop [j (inc i)] (if (and (< j n) (Character/isDigit (.charAt s j))) (recur (inc j)) j))
                            tags moves false)
            :else
            (let [end (loop [j i]
                        (if (and (< j n) (not (Character/isWhitespace (.charAt s j)))
                                 (not (#{\{ \; \( \$} (.charAt s j))))
                          (recur (inc j))
                          j))
                  word (subs s i end)]
              (if (result-tokens word)
                {:tags tags :moves moves}
                (let [[_ glued result] (re-matches #"(.+?)(1-0|0-1|1/2-1/2|\*)" word)
                      text (-> (or glued word) (str/replace #"^\d+\.+" ""))
                      move? (not (or (re-matches #"\d*" text) (re-matches #"[!?]+" text)))
                      moves (if move? (conj moves text) moves)]
                  (if result
                    {:tags tags :moves moves}
                    (recur (max end (inc i)) tags moves false)))))))))))

(defn- start-position [tags]
  (if-let [fen (get tags "FEN")]
    (let [pos (some-> (p/parse-fen fen) e/normalise)]
      (if (and pos (e/valid-position? pos))
        pos
        (throw (bad-pgn "Invalid FEN in PGN" 0))))
    p/start))

(defn parse-pgn
  "The first game in PGN text `s`, both players human. Throws ex-info with
  {:type :bad-pgn :ply n} (n is 1-based; 0 for a bad FEN or no moves)."
  [s]
  (when-not (string? s) (throw (bad-pgn "PGN must be text" 0)))
  (let [{:keys [tags moves]} (read-pgn (str/replace s #"^\uFEFF" ""))]
    (when (empty? moves) (throw (bad-pgn "No moves in PGN" 0)))
    (reduce (fn [game [ply text]]
              ;; by legality only: an unclaimed automatic draw does not stop the reader
              (or (when-let [m (parse-san (g/position game) text)]
                    (g/play game m {:ignore-draws? true}))
                  (throw (bad-pgn (str "Cannot play " text) ply))))
            (g/new-game {:start (start-position tags)})
            (map-indexed (fn [i m] [(inc i) m]) moves))))
