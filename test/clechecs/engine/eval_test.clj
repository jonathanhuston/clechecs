(ns clechecs.engine.eval-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine.board :as b]
            [clechecs.engine.eval :as ev]))

(def kiwi  "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")
(def pos3  "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1")
(def pos4  "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1")
(def pos5  "rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8")
(def pos6  "r4rk1/1pp1qppp/p1np1n2/2b1p1B1/2B1P1b1/P1NP1N2/1PP1QPPP/R4RK1 w - - 0 10")

(defn ev [f] (ev/evaluate (b/from-position (p/parse-fen f))))

(deftest balanced-start (is (<= -30 (ev (p/fen p/start)) 30)))

(deftest colour-symmetry
  (doseq [f [kiwi pos3 pos4 pos5 pos6]]
    (is (= (ev f) (ev (p/fen (p/flip (p/parse-fen f))))))))

(deftest material-and-structure
  (is (> (ev "4k3/8/8/8/8/8/8/Q3K3 w - - 0 1") 800))
  (is (< (ev "4k3/8/8/8/8/8/8/Q3K3 b - - 0 1") -800))
  (is (> (ev "4k3/8/P7/8/8/8/8/4K3 w - - 0 1") (ev "4k3/8/8/8/8/8/P7/4K3 w - - 0 1")))
  (is (> (ev "4k3/8/8/8/8/3P4/4P3/4K3 w - - 0 1") (ev "4k3/8/8/8/8/4P3/4P3/4K3 w - - 0 1"))))

(deftest mop-up
  (is (> (ev "7k/8/5K2/8/8/8/8/Q7 w - - 0 1") (ev "8/8/8/4k3/8/2K5/8/Q7 w - - 0 1"))))
