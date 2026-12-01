(ns clechecs.notation-test
  (:require [clojure.test :refer [deftest is testing]]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.notation :as n]))

(defn s [fen from to & [promo]]
  (n/san (p/parse-fen fen) (cond-> {:from (p/sq from) :to (p/sq to)} promo (assoc :promo promo))))

(deftest san-output
  (is (= "e4"   (s (p/fen p/start) "e2" "e4")))
  (is (= "Nf3"  (s (p/fen p/start) "g1" "f3")))
  (is (= "Nbd2" (s "4k3/8/8/8/8/5N2/8/1N2K3 w - - 0 1" "b1" "d2")))
  (is (= "Nfd2" (s "4k3/8/8/8/8/5N2/8/1N2K3 w - - 0 1" "f3" "d2")))
  (is (= "R1a3" (s "4k3/8/8/R7/8/8/8/R3K3 w - - 0 1" "a1" "a3")))
  (is (= "R5a3" (s "4k3/8/8/R7/8/8/8/R3K3 w - - 0 1" "a5" "a3")))
  (is (= "exd8=Q+" (s "3rk3/4P3/8/8/8/8/8/4K3 w - - 0 1" "e7" "d8" :q)))
  (is (= "exd6" (s "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1" "e5" "d6")))
  (is (= "O-O"   (s "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1" "e1" "g1")))
  (is (= "O-O-O" (s "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1" "e1" "c1")))
  (is (= "Qh4#" (s "rnbqkbnr/pppp1ppp/8/4p3/6P1/5P2/PPPPP2P/RNBQKBNR b KQkq g3 0 2" "d8" "h4")))
  (testing "a pinned piece is not a competitor"
    (is (= "Nd3" (s "4k3/8/8/8/8/8/5N2/r1N1K3 w - - 0 1" "f2" "d3")))))

(deftest san-input
  (is (= {:from 12 :to 28} (n/parse-san p/start "e4")))
  (is (= {:from 6 :to 21}  (n/parse-san p/start "Nf3!?")))
  (is (= {:from 4 :to 6}   (n/parse-san (p/parse-fen "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1") "0-0")))
  (is (= :q (:promo (n/parse-san (p/parse-fen "3rk3/4P3/8/8/8/8/8/4K3 w - - 0 1") "exd8Q"))))
  (doseq [bad ["e5" "Qz9" "" "Nxe4" nil]] (is (nil? (n/parse-san p/start bad))))
  (testing "round trip over every legal move of a busy position"
    (let [pos (p/parse-fen "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")]
      (doseq [m (e/legal-moves pos)] (is (= m (n/parse-san pos (n/san pos m))))))))
