(ns clechecs.engine.board-test
  (:require [clojure.test :refer [deftest is testing]]
            [clechecs.position :as p]
            [clechecs.engine.board :as b]))

(def fens ["rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
           "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"
           "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1"])
(deftest position-round-trip
  (doseq [f fens] (is (= f (p/fen (b/to-position (b/from-position (p/parse-fen f))))))))

(defn check-make-unmake [fen from to flag expected-fen]
  (let [bd (b/from-position (p/parse-fen fen)) k (b/key bd) m (b/move (p/sq from) (p/sq to) flag)]
    (b/make! bd m)
    (is (= expected-fen (p/fen (b/to-position bd))))
    (is (= (b/key bd) (b/key (b/from-position (p/parse-fen expected-fen)))) "incremental key = fresh key")
    (b/unmake! bd m)
    (is (= fen (p/fen (b/to-position bd))))
    (is (= k (b/key bd)))))
(deftest make-unmake
  (check-make-unmake (first fens) "e2" "e4" 1
    "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1")
  (check-make-unmake "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1" "e1" "g1" 2
    "r3k2r/8/8/8/8/8/8/R4RK1 b kq - 1 1")
  (check-make-unmake "r3k2r/8/8/8/8/8/8/R3K2R b KQkq - 0 1" "e8" "c8" 3
    "2kr3r/8/8/8/8/8/8/R3K2R w KQ - 1 2")
  (check-make-unmake "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1" "e5" "d6" 5
    "4k3/8/3P4/8/8/8/8/4K3 b - - 0 1")
  (check-make-unmake "3rk3/4P3/8/8/8/8/8/4K3 w - - 0 1" "e7" "d8" 15
    "3Qk3/8/8/8/8/8/8/4K3 b - - 0 1")
  (check-make-unmake "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1" "a1" "a8" 4
    "R3k2r/8/8/8/8/8/8/4K2R b Kk - 0 1"))
(deftest repetition
  (let [bd (b/from-position p/start)]
    (doseq [[f t] [["g1" "f3"] ["g8" "f6"] ["f3" "g1"] ["f6" "g8"]]]
      (is (not (b/repetition? bd)))
      (b/make! bd (b/move (p/sq f) (p/sq t) 0)))
    (is (b/repetition? bd))))

(deftest history-repetition
  (let [bd (b/from-position p/start)
        hist (reduce (fn [h [f t]]
                       (let [pos (b/to-position bd)]
                         (b/make! bd (b/move (p/sq f) (p/sq t) 0))
                         (conj h pos)))
                     [] [["g1" "f3"] ["g8" "f6"] ["f3" "g1"] ["f6" "g8"]])
        loaded (b/from-position (b/to-position bd) hist)]
    (is (b/repetition? loaded))
    (is (not (b/repetition? (b/from-position (b/to-position bd)))) "no history, no repetition")
    (is (not (b/repetition? (b/from-position (assoc (b/to-position bd) :halfmove 0) hist)))
        "lookback stops at the halfmove clock")))

(deftest null-move
  (let [fen "4k3/8/8/3pP3/8/8/8/4K3 w - d6 3 7"
        bd (b/from-position (p/parse-fen fen)) k (b/key bd)]
    (b/make-null! bd)
    (is (= b/BLACK (b/side bd)))
    (is (= (b/key bd) (b/key (b/from-position (p/parse-fen "4k3/8/8/3pP3/8/8/8/4K3 b - - 0 7")))))
    (b/unmake-null! bd)
    (is (= fen (p/fen (b/to-position bd))))
    (is (= k (b/key bd)))))

(deftest bitboards-track-mailbox
  (let [bd (b/from-position (p/parse-fen (second fens)))
        ms [(b/move (p/sq "e1") (p/sq "c1") 3) (b/move (p/sq "b4") (p/sq "c3") 4)
            (b/move (p/sq "d5") (p/sq "e6") 4) (b/move (p/sq "e8") (p/sq "g8") 2)]
        same-bb? (fn [x] (= (vec (.bb ^clechecs.engine.board.Board x))
                            (vec (.bb ^clechecs.engine.board.Board (b/from-position (b/to-position x))))))]
    (doseq [m ms] (b/make! bd m) (is (same-bb? bd)))
    (doseq [m (reverse ms)] (b/unmake! bd m) (is (same-bb? bd)))
    (is (= (second fens) (p/fen (b/to-position bd))))
    (is (= b/WK (b/piece-at bd (p/sq "e1"))))
    (is (= b/EMPTY (b/piece-at bd (p/sq "e3"))))))

(deftest move-encoding
  (let [m (b/move 12 28 1)]
    (is (= [12 28 1] [(b/move-from m) (b/move-to m) (b/move-flag m)]))
    (is (= [52 60 15] (let [m (b/move 52 60 15)] [(b/move-from m) (b/move-to m) (b/move-flag m)])))))

(deftest keys-are-fixed
  (is (= 8641452769990217819 (b/key (b/from-position p/start))) "seeded Zobrist keys, same every run"))

(deftest key-index-counts-history
  (let [hist [p/start p/start p/start]
        bd (b/from-position p/start hist)
        idx #(aget ^longs (.st ^clechecs.engine.board.Board bd) b/ST-KEY-IDX)
        m (b/move (p/sq "e2") (p/sq "e4") 1)]
    (is (= 3 (idx)) "starts at (count history), not 0")
    (b/make! bd m) (is (= 4 (idx)))
    (b/make-null! bd) (is (= 5 (idx)))
    (b/unmake-null! bd) (b/unmake! bd m) (is (= 3 (idx)))))

(deftest repetition-draw-rule
  (let [knights [["g1" "f3"] ["g8" "f6"] ["f3" "g1"] ["f6" "g8"]]
        play (fn [bd n] (doseq [[f t] (take n (cycle knights))]
                          (b/make! bd (b/move (p/sq f) (p/sq t) 0))))
        ;; board at the end of n cycle moves, with the earlier positions as history
        loaded (fn [n] (let [bd (b/from-position p/start)
                             h (reduce (fn [h [f t]]
                                         (let [pos (b/to-position bd)]
                                           (b/make! bd (b/move (p/sq f) (p/sq t) 0))
                                           (conj h pos)))
                                       [] (take n (cycle knights)))]
                         (b/from-position (b/to-position bd) h)))]
    (testing "a repeat inside the search path is a draw at once"
      (let [bd (b/from-position p/start) root (b/key-idx bd)]
        (play bd 4)
        (is (b/repetition-draw? bd root))))
    (testing "one occurrence before the root is not enough"
      (let [bd (loaded 4)]
        (is (not (b/repetition-draw? bd (b/key-idx bd))))
        (is (b/repetition? bd) "repetition? keeps its two-fold behaviour")))
    (testing "two occurrences before the root make a third a draw"
      (let [bd (loaded 8)]
        (is (b/repetition-draw? bd (b/key-idx bd)))))))
