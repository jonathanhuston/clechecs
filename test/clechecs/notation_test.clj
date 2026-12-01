(ns clechecs.notation-test
  (:require [clojure.test :refer [deftest is testing]]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.game :as g]
            [clojure.string :as str]
            [clechecs.notation :as n]))

(defn mv [u] (p/parse-uci u))
(defn play-all [g us] (reduce #(g/play %1 (mv %2)) g us))
(def hvc (g/new-game {:players {:white :human :black :computer} :level :novice}))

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

(def scholars ["e2e4" "e7e5" "f1c4" "b8c6" "d1h5" "g8f6" "h5f7"])
(deftest pgn-out
  (let [g (play-all hvc scholars) text (n/pgn g "2026.11.30")]
    (is (= ["e4" "e5" "Bc4" "Nc6" "Qh5" "Nf6" "Qxf7#"] (n/san-list g)))
    (is (str/includes? text "[White \"Human\"]"))
    (is (str/includes? text "[Black \"Cléchecs (Novice)\"]"))
    (is (str/includes? text "[Result \"1-0\"]"))
    (is (str/ends-with? (str/trim text) "1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0"))))
(deftest pgn-round-trip
  (let [g (play-all hvc scholars)]
    (is (= (:moves g) (:moves (n/parse-pgn (n/pgn g "2026.11.30"))))))
  (let [g (g/play (g/new-game {:start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 w Q - 0 1")}) (mv "a1a8"))
        back (n/parse-pgn (n/pgn g "2026.11.30"))]
    (is (= (g/position g) (g/position back)))))
(deftest pgn-from-elsewhere
  (let [g (n/parse-pgn "[Event \"x\"]\n\n1. e4 {best by test} e5 $1 2. Nf3 (2. f4 exf4 (2... d5)) 2... Nc6 ; rest\n3. Bb5 a6 *\n\n[Event \"second game\"]\n\n1. d4 *")]
    (is (= ["e4" "e5" "Nf3" "Nc6" "Bb5" "a6"] (n/san-list g))))
  (is (= ["e4" "e5" "Nf3"] (n/san-list (n/parse-pgn "1.e4 e5 2.Nf3"))))
  (is (= ["e4"] (n/san-list (n/parse-pgn "1. e4 {unterminated"))))
  (is (= ["e4" "e5"] (n/san-list (n/parse-pgn "1. e4 e5 (2. Nf3 Nc6")))))
(deftest pgn-bad
  (doseq [[text ply] [["" 0] ["[Event \"x\"]\n\n*" 0] ["not a game" 1] ["1. e4 e5 2. Ke3" 3] ["1. e4 e5 2. Nf3 Qz" 4]]]
    (is (= {:type :bad-pgn :ply ply}
           (try (n/parse-pgn text) (catch clojure.lang.ExceptionInfo x (select-keys (ex-data x) [:type :ply])))))))

(defn- bad-ply [x]
  (try (n/parse-pgn x) nil (catch clojure.lang.ExceptionInfo e (select-keys (ex-data e) [:type :ply]))))

(deftest pgn-edge-cases
  (is (= {:type :bad-pgn :ply 0} (bad-ply nil)))
  (is (= {:type :bad-pgn :ply 0} (bad-ply "[FEN \"nonsense\"]\n\n1. e4 *")))
  (is (= {:type :bad-pgn :ply 0} (bad-ply "[FEN \"8/8/8/8/8/8/8/8 w - - 0 1\"]\n\n1. Ke2 *")))
  (testing "moves after the game has ended are illegal"
    (is (= {:type :bad-pgn :ply 5} (bad-ply "1. f3 e5 2. g4 Qh4# 2. a3")))
    (is (= {:type :bad-pgn :ply 5} (bad-ply "1. f3 e5 2. g4 Qh4# 3. a3"))))
  (testing "FEN tag sets the start; black to move writes N..."
    (let [fen "4k3/8/8/8/8/8/4p3/7K b - - 0 7"
          g (n/parse-pgn (str "[SetUp \"1\"]\n[FEN \"" fen "\"]\n\n7... e1=Q+"))]
      (is (= fen (p/fen (first (:positions g)))))))
  (testing "tags are escaped and ordered"
    (let [g (g/new-game {:start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 b Q - 3 9")})
          text (n/pgn (g/play g (mv "e8d8")) "2026.01.02")]
      (is (str/includes? text "[Event \"Cléchecs game\"]\n[Site \"?\"]\n[Date \"2026.01.02\"]\n[Round \"-\"]\n[White \"Human\"]\n[Black \"Human\"]\n[Result \"*\"]\n[SetUp \"1\"]\n[FEN \"4k3/8/8/8/8/8/8/R3K3 b Q - 3 9\"]\n\n9... Kd8 *\n")))))

(deftest pgn-long-game
  (let [start (System/nanoTime)
        game (loop [game (g/new-game {}) i 0]
               (if (or (g/result game) (>= i 160))
                 game
                 (let [m (:move (e/search (g/position game) {:max-depth 1 :seed i :noise 40
                                                             :history (g/history game)}))]
                   (recur (g/play game m) (inc i)))))
        text (n/pgn game "2026.11.30")]
    (is (>= (count (:moves game)) 60))
    (is (every? #(<= (count %) 80) (str/split-lines text)))
    (let [t0 (System/nanoTime)
          back (n/parse-pgn text)
          ms (/ (- (System/nanoTime) t0) 1e6)]
      (is (= (:moves game) (:moves back)))
      (is (< ms 1000) (str "parse took " ms " ms")))))

(deftest pgn-tokenising
  (testing "BOM"
    (is (= ["e4" "e5"] (n/san-list (n/parse-pgn "﻿[Event \"x\"]\n\n1. e4 e5 *")))))
  (testing "0-0 castling"
    (is (= "O-O" (peek (n/san-list (n/parse-pgn "1. e4 e5 2. Nf3 Nc6 3. Bc4 Nf6 4. 0-0 *"))))))
  (testing "percent escape line"
    (is (= ["e4" "e5"] (n/san-list (n/parse-pgn "%escaped 1. d4\n1. e4 e5 *")))))
  (testing "glued results"
    (is (= ["e4" "e5"] (n/san-list (n/parse-pgn "1. e4 e5*"))))
    (is (= ["f3" "e5" "g4" "Qh4#"]
           (n/san-list (n/parse-pgn "1. f3 e5 2. g4 Qh4#0-1 3. a3")))))
  (testing "stand-alone annotations"
    (is (= ["e4" "e5"] (n/san-list (n/parse-pgn "1. e4 ! e5 ?! *"))))))

(deftest pgn-fen-tag-is-normalised
  ;; final review A1: castling rights the pieces cannot back up are dropped
  (is (= {:type :bad-pgn :ply 1}
         (bad-ply "[SetUp \"1\"]\n[FEN \"4k3/pppppppp/8/8/8/8/PPPPPPPP/4K3 w KQkq - 0 1\"]\n\n1. O-O O-O-O *"))))

(deftest pgn-plays-on-past-automatic-draws
  ;; final review A2: the reader plays by legality only
  (let [g (n/parse-pgn "1. Nf3 Nf6 2. Ng1 Ng8 3. Nf3 Nf6 4. Ng1 Ng8 5. e4 e5 *")]
    (is (= 10 (count (:moves g))))
    (is (nil? (g/result g))))
  (let [g (n/parse-pgn "1. Nf3 Nf6 2. Ng1 Ng8 3. Nf3 Nf6 4. Ng1 Ng8 1/2-1/2")]
    (is (= 8 (count (:moves g))))
    (is (= {:outcome :draw :reason :threefold} (g/result g)))))
