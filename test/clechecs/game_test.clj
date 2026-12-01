(ns clechecs.game-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.game :as g]))

(defn mv [u] (p/parse-uci u))
(defn play-all [g us] (reduce #(g/play %1 (mv %2)) g us))
(def hvc (g/new-game {:players {:white :human :black :computer} :level :novice}))

(deftest playing
  (is (nil? (g/play hvc (mv "e2e5"))))
  (let [g (play-all hvc ["e2e4" "e7e5"])]
    (is (= :white (g/turn g))) (is (= (mv "e7e5") (g/last-move g)))
    (is (= ["e2e4" "e7e5"] (g/moves-uci g))) (is (= 2 (count (g/history g))))))

(deftest defaults-and-normalising
  (let [g (g/new-game {})]
    (is (= {:white :human :black :human} (:players g)))
    (is (= :novice (:level g)))
    (is (= [] (:moves g) (:redo g)))
    (is (= [p/start] (:positions g)))
    (is (nil? (g/last-move g))))
  (is (= [{:from 12 :to 28}]
         (:moves (g/play (g/new-game {}) {:from 12 :to 28 :promo nil})))))

(deftest results
  (let [g (play-all hvc ["f2f3" "e7e5" "g2g4" "d8h4"])]
    (is (= {:outcome :black :reason :checkmate} (g/result g)))
    (is (nil? (g/play g (mv "a2a3")))) (is (false? (g/computer-to-move? g))))
  (let [g (play-all hvc (take 8 (cycle ["g1f3" "g8f6" "f3g1" "f6g8"])))]
    (is (= {:outcome :draw :reason :threefold} (g/result g))))
  (is (= {:outcome :draw :reason :stalemate}
         (g/result (g/new-game {:start (p/parse-fen "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")}))))
  (is (= {:outcome :draw :reason :fifty-move}
         (g/result (g/new-game {:start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 w - - 100 80")}))))
  (is (= {:outcome :draw :reason :insufficient-material}
         (g/result (g/new-game {:start (p/parse-fen "4k3/8/8/8/8/8/8/4K3 w - - 0 1")}))))
  (is (nil? (g/result hvc))))

(deftest computer-to-move
  (is (false? (g/computer-to-move? hvc)))
  (is (true? (g/computer-to-move? (play-all hvc ["e2e4"])))))

(deftest undo-redo
  (is (= hvc (g/undo hvc))) (is (= hvc (g/redo hvc))) (is (= hvc (g/undo-turn hvc)))
  (is (= hvc (g/redo-turn hvc)))
  (let [g2 (play-all hvc ["e2e4" "e7e5"]) g1 (play-all hvc ["e2e4"])]
    (is (= 0 (count (:moves (g/undo-turn g2)))))
    (is (= 0 (count (:moves (g/undo-turn g1)))))
    (is (= g2 (g/redo-turn (g/undo-turn g2))))
    (is (= g1 (g/redo (g/undo g1))))
    (is (empty? (:redo (g/play (g/undo g2) (mv "c7c5")))))))

(deftest undo-redo-turn-variants
  (let [hh (g/new-game {})
        g (play-all hh ["e2e4" "e7e5"])]
    (is (= 1 (count (:moves (g/undo-turn g)))))
    (is (= g (g/redo-turn (g/undo-turn g)))))
  (let [cc (g/new-game {:players {:white :computer :black :computer}})
        g (play-all cc ["e2e4" "e7e5"])]
    (is (= 1 (count (:moves (g/undo-turn g)))))
    (is (= g (g/redo-turn (g/undo-turn g)))))
  (let [cw (g/new-game {:players {:white :computer :black :human}})
        g (play-all cw ["e2e4"])]          ; human to move, only the computer's move played
    (is (= 0 (count (:moves (g/undo-turn g)))))
    (is (= g (g/redo-turn (g/undo-turn g))))
    (let [g3 (play-all cw ["e2e4" "e7e5" "g1f3"])]
      (is (= 1 (count (:moves (g/undo-turn g3)))))
      (is (= g3 (g/redo-turn (g/undo-turn g3)))))))

(deftest captures
  (let [g (play-all hvc ["e2e4" "d7d5" "e4d5" "d8d5"])]
    (is (= {:white [:wP] :black [:bP]} (g/captured g))))
  (let [g (g/play (g/new-game {:start (p/parse-fen "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1")}) (mv "e5d6"))]
    (is (= {:white [] :black [:bP]} (g/captured g)))))

(deftest non-standard-start
  (is (nil? (g/moves-uci (g/new-game {:start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 w - - 0 1")})))))

(deftest draws-and-the-ignore-draws-option
  ;; final review A2
  (let [g (play-all hvc (take 8 (cycle ["g1f3" "g8f6" "f3g1" "f6g8"])))]
    (is (= :threefold (:reason (g/result g))))
    (is (nil? (g/play g (mv "e2e4"))))
    (let [g2 (g/play g (mv "e2e4") {:ignore-draws? true})]
      (is (= 9 (count (:moves g2)))))
    (is (nil? (g/play g (mv "e2e5") {:ignore-draws? true}))))
  (let [mate (play-all hvc ["f2f3" "e7e5" "g2g4" "d8h4"])]
    (is (nil? (g/play mate (mv "a2a3") {:ignore-draws? true})))))
