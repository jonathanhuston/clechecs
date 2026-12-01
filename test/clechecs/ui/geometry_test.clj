(ns clechecs.ui.geometry-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.ui.geometry :as geo]))

(deftest squares-in-space
  (is (= [-3.5 -3.5] (geo/square-center 0))) (is (= [3.5 3.5] (geo/square-center 63)))
  (is (every? #(= % (apply geo/point->square (geo/square-center %))) (range 64)))
  (is (nil? (geo/point->square 4.2 0.0))) (is (nil? (geo/point->square 0.0 -4.01))))

(deftest limits
  (is (= 35.0 (geo/clamp-pitch 10.0))) (is (= 75.0 (geo/clamp-pitch 90.0))) (is (= 57.0 (geo/clamp-pitch 57.0)))
  (is (= 9.0 (geo/clamp-distance 1.0))) (is (= 20.0 (geo/clamp-distance 99.0))))

(deftest rays
  (is (= [1.0 2.0] (geo/ray-plane-y [1.0 -5.0 2.0] [0.0 1.0 0.0] 0.0)))
  (is (nil? (geo/ray-plane-y [0.0 -5.0 0.0] [1.0 0.0 0.0] 0.0))))

(deftest sizes
  (is (< 0.59 (* 478 (geo/piece-scale :wB)) 0.61))
  (is (< 0.99 (/ (geo/piece-scale :wP) (* 0.75 (geo/piece-scale :wK))) 1.01)))
