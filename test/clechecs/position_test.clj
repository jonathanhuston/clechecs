(ns clechecs.position-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [clechecs.position :as p]))

(deftest squares
  (is (= 0 (p/sq "a1"))) (is (= 7 (p/sq "h1"))) (is (= 28 (p/sq "e4"))) (is (= 63 (p/sq "h8")))
  (is (every? #(= % (p/sq (p/sq-name %))) (range 64))))
(deftest fen-round-trip
  (is (= "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" (p/fen p/start)))
  (doseq [f ["r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"
             "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1"
             "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1"]]
    (is (= f (p/fen (p/parse-fen f))))))
(deftest flip-mirrors-and-recolours-the-board
  (is (= "4k3/8/8/8/3Pp3/8/8/4K3 b - d3 0 1"
         (p/fen (p/flip (p/parse-fen "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1"))))))
(deftest fen-rejects-junk
  (doseq [bad ["" "hello" nil 42 "8/8/8/8/8/8/8 w - - 0 1" "9/8/8/8/8/8/8/8 w - - 0 1"
               "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNX w KQkq - 0 1"]]
    (is (nil? (p/parse-fen bad)))))
(deftest uci-text
  (is (= "e2e4" (p/uci {:from 12 :to 28})))
  (is (= "e7e8q" (p/uci {:from 52 :to 60 :promo :q})))
  (is (= {:from 52 :to 60 :promo :q} (p/parse-uci "e7e8q")))
  (is (= {:from 12 :to 28} (p/parse-uci "e2e4")))
  (is (nil? (p/parse-uci "zz"))))
(deftest flip-is-an-involution
  (is (= p/start (p/flip (p/flip p/start))))
  (is (= :black (:turn (p/flip p/start))))
  (let [e (p/parse-fen "4k3/8/8/3pP3/8/8/8/4K3 w Kq d6 0 1")
        f (p/flip e)]
    (is (= #{:k :Q} (:castling f)))
    (is (= (p/sq "d3") (:ep f)))
    (is (= e (p/flip f)))))
(deftest fen-rejects-inconsistent-fields
  (is (nil? (p/parse-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq e4 0 1")))
  (is (nil? (p/parse-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - x 1")))
  (is (nil? (p/parse-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 one"))))
(deftest fen-without-move-counters
  ;; final review B9
  (let [six (p/parse-fen "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1")]
    (is (= six (p/parse-fen "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3")))
    (is (= six (p/parse-fen "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0")))
    (is (= 7 (:halfmove (p/parse-fen "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 7"))))
    (is (= 1 (:fullmove (p/parse-fen "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 7")))))
  (is (nil? (p/parse-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq")))
  (is (nil? (p/parse-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1 9"))))
(deftest fen-castling-in-any-order
  (let [f "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"]
    (doseq [c ["kqKQ" "qkQK" "QKqk"]]
      (is (= #{:K :Q :k :q} (:castling (p/parse-fen (str/replace f "KQkq" c)))) c))
    (is (= f (p/fen (p/parse-fen (str/replace f "KQkq" "qkQK")))))
    (is (= #{:K :q} (:castling (p/parse-fen (str/replace f "KQkq" "qK")))))
    (doseq [c ["KK" "KQkqK" "KX" "Kq-" ""]]
      (is (nil? (p/parse-fen (str/replace f "KQkq" c))) c))))
