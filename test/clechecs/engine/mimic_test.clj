(ns clechecs.engine.mimic-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.engine.mimic :as mimic]
            [clechecs.game :as g]
            [clechecs.ladder :as ladder]))

(deftest mimic-plays-legal-moves
  (doseq [s [1 2 3]] (is (e/legal? p/start (mimic/mimic-move p/start s)))))

(deftest mimic-takes-mate-in-one
  (is (= {:from 0 :to 56} (mimic/mimic-move (p/parse-fen "6k1/5ppp/8/8/8/8/5PPP/R5K1 w - - 0 1") 1))))

(deftest mimic-is-materialistic
  (is (= {:from 28 :to 35} (mimic/mimic-move (p/parse-fen "4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1") 1))))

(deftest ^:slow ladder-mechanics
  (let [random (fn [g] (rand-nth (e/legal-moves (g/position g))))
        engine (fn [g] (:move (e/search (g/position g) {:time-ms 50 :history (g/history g)})))]
    (let [r (ladder/play-match engine random {:games 4})]
      (is (= 4 (+ (:a r) (:b r) (:draws r)))) (is (>= (:a r) 3)) (is (zero? (:b r))))))
