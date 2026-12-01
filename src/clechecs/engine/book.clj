(ns clechecs.engine.book
  "A small opening book: lines of UCI moves from the standard start position."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:private all-lines
  (delay (with-open [r (java.io.PushbackReader. (io/reader (io/resource "clechecs/book.edn")))]
           (vec (edn/read r)))))

(defn lines
  "Every book line, each a vector of UCI strings from the start position."
  []
  @all-lines)

(defn book-move
  "A random next move (UCI string) from the lines that extend moves-uci, using
  the java.util.Random rng, or nil when no line extends it."
  [moves-uci ^java.util.Random rng]
  (let [n (count moves-uci)
        moves-uci (vec moves-uci)
        candidates (filterv #(and (> (count %) n) (= moves-uci (subvec % 0 n))) (lines))]
    (when (seq candidates)
      (nth (nth candidates (.nextInt rng (count candidates))) n))))
