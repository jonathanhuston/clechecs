(ns clechecs.notation
  "Standard algebraic notation: writing moves (`san`) and reading them (`parse-san`)."
  (:require [clojure.string :as str]
            [clechecs.position :as p]
            [clechecs.engine :as e]))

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
  [pos {:keys [from to] :as move}]
  (let [piece (get-in pos [:board from])
        rivals (->> (e/legal-moves pos)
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

(defn san
  "Standard algebraic notation for a legal `move` of `pos`."
  [pos {:keys [from to promo] :as move}]
  (let [piece (get-in pos [:board from])
        body (cond
               (castling-move? pos move) (if (> to from) "O-O" "O-O-O")
               (= :P (kind piece)) (str (when (capture? pos move) (file-char from))
                                        (when (capture? pos move) "x")
                                        (p/sq-name to)
                                        (when promo (str "=" (str/upper-case (name promo)))))
               :else (str (piece-letter (kind piece))
                          (disambiguation pos move)
                          (when (capture? pos move) "x")
                          (p/sq-name to)))]
    (str body (check-suffix pos move))))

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
          matches (filter #(= target (normalise (san pos %))) (e/legal-moves pos))]
      (when (and (seq target) (= 1 (count matches)))
        (first matches)))))
