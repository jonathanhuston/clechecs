(ns clechecs.engine.book-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.engine.book :as book]))

(deftest every-book-line-is-legal
  (doseq [line (book/lines)]
    (is (reduce (fn [pos u] (let [m (p/parse-uci u)] (if (e/legal? pos m) (e/make-move pos m) (reduced nil))))
                p/start line) (str line))
    (is (contains? #{"e2e4" "d2d4" "c2c4" "g1f3"} (first line)))))

(deftest book-has-diamond-chess-lines
  (let [ls (set (book/lines))]
    (doseq [l [["e2e4" "e7e5" "g1f3" "b8c6" "f1b5" "a7a6" "b5a4" "g8f6" "e1g1"]
               ["e2e4" "c7c5"] ["d2d4" "g8f6" "c2c4" "g7g6"] ["g1f3" "d7d5"]
               ["e2e4" "d7d6" "d2d4" "g8f6" "b1c3"]]]
      (is (contains? ls l)))))

(deftest book-lookup
  (is (contains? #{"e2e4" "d2d4" "c2c4" "g1f3"} (book/book-move [] (java.util.Random. 1))))
  (is (nil? (book/book-move ["a2a3"] (java.util.Random. 1))))
  (is (contains? #{"e7e5" "g8f6"} (book/book-move ["c2c4"] (java.util.Random. 1))))
  (is (= "e7e6" (book/book-move ["c2c4" "g8f6" "b1c3"] (java.util.Random. 1))))
  ;; a complete line is not extended by itself
  (is (nil? (book/book-move ["e2e4" "c7c5" "g1f3" "d7d6" "d2d4" "c5d4" "f3d4" "g8f6" "b1c3" "a7a6"]
                            (java.util.Random. 1)))))
