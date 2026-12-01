(ns clechecs.engine.movegen-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as m]))

(defn perft [fen d] (m/perft (b/from-position (p/parse-fen fen)) d))
(def start "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
(def kiwi  "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")
(def pos3  "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1")
(def pos4  "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1")
(def pos5  "rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8")
(def pos6  "r4rk1/1pp1qppp/p1np1n2/2b1p1B1/2B1P1b1/P1NP1N2/1PP1QPPP/R4RK1 w - - 0 10")
(deftest perft-fast
  (is (= [20 400 8902 197281] (mapv #(perft start %) [1 2 3 4])))
  (is (= [48 2039 97862]      (mapv #(perft kiwi %)  [1 2 3])))
  (is (= [14 191 2812 43238]  (mapv #(perft pos3 %)  [1 2 3 4])))
  (is (= [6 264 9467]         (mapv #(perft pos4 %)  [1 2 3])))
  (is (= [44 1486 62379]      (mapv #(perft pos5 %)  [1 2 3])))
  (is (= [46 2079 89890]      (mapv #(perft pos6 %)  [1 2 3]))))
(deftest ^:slow perft-deep
  (is (= 4865609 (perft start 5))) (is (= 4085603 (perft kiwi 4)))
  (is (= 674624  (perft pos3 5)))  (is (= 422333  (perft pos4 4)))
  (is (= 2103487 (perft pos5 4)))  (is (= 3894594 (perft pos6 4))))
(deftest noisy-is-the-capturing-subset
  (let [bd (b/from-position (p/parse-fen kiwi)) all (long-array 256) noisy (long-array 256)
        n (m/gen-legal! bd all 0) k (m/gen-noisy! bd noisy 0)]
    (is (= 8 k))
    (is (every? (set (take n all)) (take k noisy)))))

(defn moves [fen gen]
  (let [buf (long-array 256) n (gen (b/from-position (p/parse-fen fen)) buf 0)]
    (set (map #(str (p/sq-name (b/move-from %)) (p/sq-name (b/move-to %)) ":" (b/move-flag %))
              (take n buf)))))
(deftest attacks-and-check
  (let [bd (b/from-position (p/parse-fen "4k3/8/8/8/8/8/4r3/4K3 w - - 0 1"))]
    (is (m/in-check? bd))
    (is (not (m/attacked? bd (p/sq "e8") b/WHITE)) "white king does not reach e8")
    (is (m/attacked? bd (p/sq "e2") b/WHITE) "white king guards the rook's square")
    (is (m/attacked? bd (p/sq "a2") b/BLACK))
    (is (not (m/attacked? bd (p/sq "a3") b/BLACK))))
  (is (not (m/in-check? (b/from-position p/start)))))
(deftest special-moves
  (is (= #{"a7a8:8" "a7a8:9" "a7a8:10" "a7a8:11"}
         (moves "8/P6k/8/8/8/8/8/K7 w - - 0 1" m/gen-noisy!))
      "noisy includes non-capturing promotions")
  (is (not (contains? (moves "8/8/8/K2pP2r/8/8/8/7k w - d6 0 1" m/gen-legal!) "e5d6:5"))
      "en passant that exposes the king along the rank is illegal")
  (is (contains? (moves "8/8/8/K2pP3/8/8/8/7k w - d6 0 1" m/gen-legal!) "e5d6:5")))
