(ns clechecs.engine.search-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine.board :as b]
            [clechecs.engine.movegen :as mg]
            [clechecs.engine.search :as s])
  (:import [java.util.concurrent.atomic AtomicBoolean]))

(def kiwi "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")

(defn board [f] (b/from-position (p/parse-fen f)))

(defn legal-line?
  "True when every move of pv is legal in turn from the position of FEN f."
  [f pv]
  (let [bd (board f) buf (long-array 256)]
    (every? (fn [m] (let [n (mg/gen-legal! bd buf 0)]
                      (when (some #{m} (take n buf)) (b/make! bd m) true)))
            pv)))

(deftest mate-constant (is (= 30000 s/MATE)))

(deftest result-shape
  (let [r (s/search! (board kiwi) {:max-depth 4})]
    (is (= 4 (:depth r)))
    (is (pos? (:nodes r)))
    (is (= (:move r) (first (:pv r))))
    (is (legal-line? kiwi (:pv r)))
    (is (every? #(contains? r %) [:move :score :depth :nodes :pv :time-ms]))))

(deftest board-is-restored
  (let [bd (board kiwi) before (b/to-position bd)]
    (s/search! bd {:max-depth 4})
    (is (= before (b/to-position bd)))))

(deftest stalemate-and-mate-at-root
  (let [r (s/search! (board "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1") {:max-depth 3})]
    (is (nil? (:move r))) (is (= 0 (:score r))) (is (= [] (:pv r)))))

(deftest cancelled-search-still-completes-depth-1
  (let [r (s/search! (board kiwi) {:cancel (AtomicBoolean. true)})]
    (is (some? (:move r))) (is (= 1 (:depth r)))))

(deftest noise-never-throws-away-a-mate
  (doseq [seed (range 10)]
    (is (= (b/move 0 56 b/QUIET)
           (:move (s/search! (board "6k1/5ppp/8/8/8/8/5PPP/R5K1 w - - 0 1")
                             {:max-depth 3 :noise 500 :seed seed}))))))

(deftest never-stalemates-a-bare-king
  ;; Qg6 here stalemates; the search must win instead.
  (let [bd (board "7k/5K2/8/6Q1/8/8/8/8 w - - 0 1")
        r (s/search! bd {:max-depth 5})]
    (is (> (:score r) 20000))
    (b/make! bd (:move r))
    (is (or (mg/in-check? bd) (pos? (mg/gen-legal! bd (long-array 256) 0))))))

(deftest fifty-move-rule-is-a-draw
  ;; Every White move here is quiet and not a pawn move, so the clock hits 100.
  (is (= 0 (:score (s/search! (board "4k3/8/8/8/8/8/8/Q3K3 w - - 99 80") {:max-depth 4})))))

(deftest takes-free-queen-at-every-depth
  ;; Shallow depths are where futility and reverse-futility pruning act.
  (doseq [d [1 2 3 4 5]]
    (is (= (b/move 28 35 b/CAPTURE)
           (:move (s/search! (board "4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1") {:max-depth d}))))))
