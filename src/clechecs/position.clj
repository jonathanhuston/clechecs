(ns clechecs.position
  "Pure position data: squares, FEN and UCI move text.
  Squares are 0-63 with a1 = 0, h1 = 7, a8 = 56, h8 = 63."
  (:require [clojure.string :as str]))

(def ^:private letter->piece
  {\P :wP \N :wN \B :wB \R :wR \Q :wQ \K :wK
   \p :bP \n :bN \b :bB \r :bR \q :bQ \k :bK})

(def ^:private piece->letter
  (into {} (map (fn [[c p]] [p c])) letter->piece))

(def ^:private flip-piece
  {:wP :bP :wN :bN :wB :bB :wR :bR :wQ :bQ :wK :bK
   :bP :wP :bN :wN :bB :wB :bR :wR :bQ :wQ :bK :wK})

(def ^:private flip-castle {:K :k :Q :q :k :K :q :Q})

(defn sq
  "Square index for algebraic name, e.g. (sq \"e4\") => 28."
  [s]
  (+ (- (int (nth s 0)) (int \a))
     (* 8 (- (int (nth s 1)) (int \1)))))

(defn sq-name
  "Algebraic name for a square index, e.g. (sq-name 28) => \"e4\"."
  [i]
  (str (char (+ (int \a) (mod i 8))) (char (+ (int \1) (quot i 8)))))

(def start
  {:board (vec (concat
                [:wR :wN :wB :wQ :wK :wB :wN :wR]
                (repeat 8 :wP)
                (repeat 32 nil)
                (repeat 8 :bP)
                [:bR :bN :bB :bQ :bK :bB :bN :bR]))
   :turn :white
   :castling #{:K :Q :k :q}
   :ep nil
   :halfmove 0
   :fullmove 1})

(defn- parse-rank
  "Vector of 8 entries for a FEN rank string, or nil if malformed."
  [^String s]
  (loop [cs (seq s), out []]
    (cond
      (> (count out) 8) nil
      (empty? cs) (when (= 8 (count out)) out)
      :else
      (let [c (first cs)]
        (cond
          (<= (int \1) (int c) (int \8))
          (recur (rest cs) (into out (repeat (- (int c) (int \0)) nil)))
          (letter->piece c)
          (recur (rest cs) (conj out (letter->piece c)))
          :else nil)))))

(defn- parse-int [s]
  (when (re-matches #"\d{1,9}" s) (parse-long s)))

(defn parse-fen
  "Position for a well-formed FEN string, else nil. The halfmove and fullmove
  numbers may be left off (they default to 0 and 1); the castling letters may
  come in any order."
  [s]
  (when (string? s)
    (let [fields (str/split s #" ")]
      (when (<= 4 (count fields) 6)
        (let [[placement turn castling ep half full] (into fields (drop (- (count fields) 4) ["0" "1"]))
              ranks (str/split placement #"/" -1)
              parsed (when (= 8 (count ranks)) (mapv parse-rank ranks))
              castle-set (when (or (= "-" castling)
                                   (and (re-matches #"[KQkq]{1,4}" castling) (apply distinct? castling)))
                           (if (= "-" castling) #{} (into #{} (map (comp keyword str)) castling)))
              ep-sq (cond (= "-" ep) ::none
                          (re-matches #"[a-h][36]" ep) (sq ep))
              halfmove (parse-int half)
              fullmove (parse-int full)]
          (when (and parsed (every? some? parsed)
                     (#{"w" "b"} turn)
                     castle-set
                     ep-sq
                     halfmove fullmove)
            {:board (vec (mapcat identity (reverse parsed)))
             :turn (if (= "w" turn) :white :black)
             :castling castle-set
             :ep (when-not (= ::none ep-sq) ep-sq)
             :halfmove halfmove
             :fullmove fullmove}))))))

(defn- rank-fen [board r]
  (let [cells (subvec board (* 8 r) (* 8 (inc r)))]
    (->> (partition-by nil? cells)
         (map (fn [run] (if (nil? (first run))
                          (str (count run))
                          (apply str (map piece->letter run)))))
         (apply str))))

(defn fen
  "FEN string for a position."
  [{:keys [board turn castling ep halfmove fullmove]}]
  (str/join " "
            [(str/join "/" (map #(rank-fen board %) (range 7 -1 -1)))
             (if (= turn :white) "w" "b")
             (if (empty? castling)
               "-"
               (apply str (keep #(when (castling %) (name %)) [:K :Q :k :q])))
             (if ep (sq-name ep) "-")
             halfmove
             fullmove]))

(defn uci
  "UCI text for a move, e.g. \"e2e4\" or \"e7e8q\"."
  [{:keys [from to promo]}]
  (str (sq-name from) (sq-name to) (when promo (name promo))))

(defn parse-uci
  "Move map for UCI text, else nil."
  [s]
  (when-let [[_ f t promo] (and (string? s) (re-matches #"([a-h][1-8])([a-h][1-8])([qrbn])?" s))]
    (cond-> {:from (sq f) :to (sq t)}
      promo (assoc :promo (keyword promo)))))

(defn- mirror [i] (+ (* 8 (- 7 (quot i 8))) (mod i 8)))

(defn flip
  "Colours swapped, ranks mirrored, turn swapped, castling case-swapped, ep mirrored."
  [pos]
  (-> pos
      (update :board (fn [b] (vec (map #(some-> (b (mirror %)) flip-piece) (range 64)))))
      (update :turn {:white :black :black :white})
      (update :castling #(into #{} (map flip-castle) %))
      (update :ep #(some-> % mirror))))
