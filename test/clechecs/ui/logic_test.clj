(ns clechecs.ui.logic-test
  (:require [clojure.test :refer [deftest is testing]]
            [clechecs.ui.logic :as l]
            [clechecs.game :as g]
            [clechecs.notation :as n]
            [clechecs.position :as p]
            [clechecs.prefs :as prefs]))

(defn run [state & events] (reduce (fn [[s fx] e] (let [[s' fx'] (l/step s e)] [s' (into fx fx')])) [state []] events))
(defn fx-of [fx k] (filter #(= k (first %)) fx))
(def s0 (l/init prefs/defaults))
(def e2e4 {:type :board-move :from 12 :to 28})
(deftest titles
  (is (= "White's turn  –  Novice" (l/title s0)))
  (let [[s] (run s0 e2e4)] (is (= "Black's turn  –  Novice  (1. e4)" (l/title s))))
  (let [[s] (run s0 {:type :new-game :mode :human-vs-human} e2e4 {:type :animation-done}
                 {:type :board-move :from 52 :to 36})]
    (is (= "White's turn  (1. ... e5)" (l/title s)))))
(deftest human-then-computer
  (let [[s fx] (run s0 e2e4)]
    (is (= 1 (count (fx-of fx :animate)))) (is (empty? (fx-of fx :think))) (is (:animating? s))
    (let [[s fx] (run s {:type :animation-done})
          [_ {:keys [search-id level]}] (first (fx-of fx :think))]
      (is (:thinking? s)) (is (= :novice level))
      (let [[s2 fx2] (run s {:type :engine-move :search-id search-id :move {:from 52 :to 36}})]
        (is (= 2 (count (:moves (:game s2))))) (is (= 1 (count (fx-of fx2 :animate)))) (is (not (:thinking? s2))))
      (testing "Review Focus 1: a stale reply is dropped"
        (let [[s2 fx2] (run s {:type :undo})]
          (is (= 1 (count (fx-of fx2 :cancel-search)))) (is (= 0 (count (:moves (:game s2)))))
          (let [[s3 fx3] (run s2 {:type :engine-move :search-id search-id :move {:from 52 :to 36}})]
            (is (= s2 s3)) (is (empty? fx3)))))
      (testing "New Game while thinking cancels too"
        (let [[_ fx2] (run s {:type :new-game :mode :human-vs-human})] (is (seq (fx-of fx2 :cancel-search))))))))
(deftest moves-that-do-not-complete            ; Review Focus 3
  (doseq [e [{:type :board-move :from 12 :to 12} {:type :board-move :from 12 :to 44}
             {:type :board-move :from 52 :to 36} {:type :board-move :from 12 :to nil}]]
    (let [[s fx] (run s0 e)] (is (= (:game s0) (:game s))) (is (= [[:snap-back]] fx))))
  (let [promo (assoc s0 :game (g/new-game {:players {:white :human :black :human}
                                           :start (p/parse-fen "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")}))
        [s fx] (run promo {:type :board-move :from 48 :to 56})]
    (is (= [[:ask-promotion {:from 48 :to 56}]] fx)) (is (empty? (:moves (:game s))))
    (let [[s2 fx2] (run s {:type :promotion-cancelled})]
      (is (= (:game promo) (:game s2))) (is (= [[:snap-back]] fx2)) (is (nil? (:pending-promotion s2))))
    (let [[s2] (run s {:type :promotion-chosen :piece :n})]
      (is (= :wN (get-in (g/position (:game s2)) [:board 56]))))))
(deftest edges                                 ; Review Focus 4
  (is (= s0 (first (run s0 {:type :undo})))) (is (= s0 (first (run s0 {:type :redo}))))
  (let [mate (assoc s0 :game (reduce #(g/play %1 (p/parse-uci %2)) (:game s0) ["f2f3" "e7e5" "g2g4" "d8h4"]))]
    (is (= "0–1  –  Novice  (2. ... Qh4#)" (l/title mate)))
    (is (= [[:snap-back]] (second (run mate {:type :board-move :from 12 :to 28}))))
    (is (empty? (second (run mate {:type :hint}))))
    (is (= 2 (count (:moves (:game (first (run mate {:type :undo}))))))))
  (let [[_ fx] (run s0 {:type :new-game :mode :human-vs-human}
                    {:type :board-move :from 13 :to 21} {:type :animation-done}
                    {:type :board-move :from 52 :to 36} {:type :animation-done}
                    {:type :board-move :from 14 :to 30} {:type :animation-done}
                    {:type :board-move :from 59 :to 31} {:type :animation-done})]
    (is (= [[:topple #{:white}]] (fx-of fx :topple)))))
(deftest outside-input                         ; Review Focus 2
  (doseq [t ["" "hello" "8/8/8/8/8/8/8/8 w - - 0 1" "4k3/8/8/8/8/8/8/4RK2 w - - 0 1"]]
    (let [[s fx] (run s0 {:type :paste-fen :text t})]
      (is (= (:game s0) (:game s))) (is (= [[:alert "That isn't a valid chess position."]] fx))))
  (let [[s fx] (run s0 {:type :paste-fen :text "4k3/8/8/8/8/8/8/R3K3 w Q - 0 1"})]
    (is (= :wR (get-in (g/position (:game s)) [:board 0]))) (is (seq (fx-of fx :show-position))))
  (is (= [[:alert "Couldn't read that PGN file."]] (second (run s0 {:type :open-pgn :text ""}))))
  (is (= [[:alert "Couldn't read that PGN file. The problem is at move 2."]]
         (second (run s0 {:type :open-pgn :text "1. e4 e5 2. Ke3"}))))
  (let [[s] (run s0 {:type :open-pgn :text "1. e4 e5 2. Nf3 *"})] (is (= 3 (count (:moves (:game s)))))))
(deftest modes-levels-view
  (let [[s fx] (run s0 {:type :new-game :mode :computer-vs-black})]
    (is (:flipped? s)) (is (seq (fx-of fx :set-flipped))) (is (seq (fx-of fx :think))))
  (let [[s fx] (run s0 {:type :set-level :level :fierce})]
    (is (= :fierce (get-in s [:prefs :level]))) (is (seq (fx-of fx :save-prefs))))
  (is (= s0 (first (run s0 {:type :set-level :level :nope}))))
  (is (seq (fx-of (second (run s0 {:type :hint})) :hint-search))))

;; ---------------------------------------------------------------- beyond the brief

(def hvh (first (run s0 {:type :new-game :mode :human-vs-human})))
(defn bm [u] (assoc (p/parse-uci u) :type :board-move))
(defn moves [s & us] (apply run s (mapcat (fn [u] [(bm u) {:type :animation-done}]) us)))
(defn pasted [s fen] (first (run s {:type :paste-fen :text fen})))

(deftest init-state
  (is (= {:game (g/new-game {:players {:white :human :black :computer} :level :novice})
          :mode :white-vs-computer :search-id 0 :thinking? false :animating? false
          :pending-promotion nil :hint nil :hinting? false :flipped? false :prefs prefs/defaults}
         s0))
  (let [s (l/init (assoc prefs/defaults :mode :computer-vs-black :level :decent))]
    (is (:flipped? s)) (is (= :decent (:level (:game s))))
    (is (= {:white :computer :black :human} (:players (:game s))))))

(deftest new-game-effects
  (let [[s fx] (run s0 {:type :new-game :mode :computer-vs-black})
        id (:search-id s)]
    (is (= [[:set-flipped true]
            [:show-position (:board p/start)]
            [:think {:search-id id :level :novice
                     :request {:pos p/start :history [] :moves-uci []}}]
            [:save-prefs (assoc prefs/defaults :mode :computer-vs-black)]]
           fx))
    (is (= :computer-vs-black (get-in s [:prefs :mode]))) (is (:thinking? s)))
  (is (= {:white :human :black :human} (:players (:game hvh))))
  (is (= s0 (first (run s0 {:type :new-game :mode :sideways})))))

(deftest animate-shapes
  (testing "plain move and highlights"
    (is (= [[:animate {:from 12 :to 28 :captured-sq nil :rook nil :promo nil}]
            [:highlights {:last-move [12 28] :check nil :hint nil}]]
           (second (run s0 e2e4)))))
  (testing "en passant"
    (let [[s] (moves hvh "e2e4" "a7a6" "e4e5" "d7d5")]
      (is (= [:animate {:from 36 :to 43 :captured-sq 35 :rook nil :promo nil}]
             (first (fx-of (second (run s (bm "e5d6"))) :animate))))))
  (testing "castling both ways"
    (let [s (pasted s0 "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")]
      (is (= [:animate {:from 4 :to 6 :captured-sq nil :rook {:from 7 :to 5} :promo nil}]
             (first (fx-of (second (run s (bm "e1g1"))) :animate))))
      (is (= [:animate {:from 4 :to 2 :captured-sq nil :rook {:from 0 :to 3} :promo nil}]
             (first (fx-of (second (run s (bm "e1c1"))) :animate))))))
  (testing "capturing promotion"
    (let [s (pasted hvh "1b2k3/P7/8/8/8/8/8/4K3 w - - 0 1")
          [s fx] (run s {:type :board-move :from 48 :to 57})]
      (is (= [[:ask-promotion {:from 48 :to 57}]] fx))
      (is (= [[:snap-back]] (second (run s (bm "e1e2")))))
      (is (= [:animate {:from 48 :to 57 :captured-sq 57 :rook nil :promo :wQ}]
             (first (fx-of (second (run s {:type :promotion-chosen :piece :q})) :animate))))
      (is (= [s []] (run s {:type :promotion-chosen :piece :k})))
      (is (= [hvh []] (run hvh {:type :promotion-chosen :piece :q})))
      (is (= [hvh []] (run hvh {:type :promotion-cancelled}))))))

(deftest check-highlight
  (let [[_ fx] (moves hvh "e2e4" "f7f6" "d1h5")]
    (is (= [:highlights {:last-move [3 39] :check 60 :hint nil}] (last (fx-of fx :highlights))))))

(deftest hints
  (let [[s fx] (run s0 {:type :hint})
        [[_ {:keys [search-id pos history]}]] fx]
    (is (= 1 (count fx))) (is (= search-id (:search-id s)))
    (is (= p/start pos)) (is (= [] history))
    (is (= [s []] (run s {:type :hint})) "a pending hint is not asked for twice")
    (is (= [s []] (run s {:type :hint-result :search-id (dec search-id) :move {:from 12 :to 28}})))
    (let [[s2 fx2] (run s {:type :hint-result :search-id search-id :move {:from 12 :to 28}})]
      (is (= [12 28] (:hint s2)))
      (is (= [[:highlights {:last-move nil :check nil :hint [12 28]}]] fx2))
      (is (= [s2 []] (run s2 {:type :hint-result :search-id search-id :move {:from 6 :to 21}})))
      (testing "a move clears the hint"
        (let [[s3 fx3] (run s2 (bm "d2d4"))]
          (is (nil? (:hint s3))) (is (empty? (fx-of fx3 :cancel-search)))
          (is (= [[:highlights {:last-move [11 27] :check nil :hint nil}]] (fx-of fx3 :highlights))))))
    (testing "a move while the hint is pending cancels it once"
      (let [[s2 fx2] (run s e2e4)]
        (is (= [:cancel-search] (first fx2))) (is (= 1 (count (fx-of fx2 :cancel-search))))
        (is (= [s2 []] (run s2 {:type :hint-result :search-id search-id :move {:from 12 :to 28}})))))
    (testing "undo or redo with nothing to undo leaves the pending hint alone"
      (is (= [s []] (run s {:type :undo})))))
  (testing "no hint while animating, or with the computer to move"
    (let [[s] (run s0 e2e4)] (is (= [s []] (run s {:type :hint}))))
    (let [[s] (run s0 {:type :new-game :mode :computer-vs-black})] (is (= [s []] (run s {:type :hint}))))))

(deftest busy-board
  (let [[thinking] (run s0 e2e4 {:type :animation-done})]
    (is (= [thinking [[:snap-back]]] (run thinking (bm "d2d4"))))
    (is (= [thinking [[:snap-back]]] (run thinking (bm "e7e5")))))
  (let [[animating] (run s0 e2e4)]
    (is (= [animating [[:snap-back]]] (run animating (bm "e7e5"))))
    (let [[s fx] (run animating {:type :animation-done})]
      (is (not (:animating? s))) (is (= 1 (count fx)))
      (is (= [s []] (run s {:type :animation-done}))))))

(deftest engine-replies
  (let [[s fx] (run s0 e2e4 {:type :animation-done})
        id (:search-id s)]
    (is (= [:think {:search-id id :level :novice
                    :request {:pos (g/position (:game s)) :history [p/start] :moves-uci ["e2e4"]}}]
           (first (fx-of fx :think))))
    (testing "an illegal reply is dropped"
      (let [[s2 fx2] (run s {:type :engine-move :search-id id :move {:from 52 :to 20}})]
        (is (= (assoc s :thinking? false) s2)) (is (empty? fx2))))
    (is (= [s []] (run s {:type :engine-move :search-id (inc id) :move {:from 52 :to 36}})))
    (is (= [hvh []] (run hvh {:type :engine-move :search-id 0 :move {:from 12 :to 28}})))))

(deftest draw-topples-both
  (let [s (pasted hvh "4k3/8/8/8/8/8/3p4/4K3 w - - 0 1")
        [s fx] (run s (bm "e1d2"))]
    (is (empty? (fx-of fx :topple)))
    (is (= [[:topple #{:white :black}]] (second (run s {:type :animation-done}))))))

(deftest paste-with-computer-to-move
  (let [fen "4k3/8/8/8/8/8/8/R3K3 b Q - 0 1"
        pos (p/parse-fen fen)
        flipped (assoc s0 :flipped? true)
        [s fx] (run flipped {:type :paste-fen :text (str "  " fen "\n")})]
    (is (= [[:show-position (:board pos)]
            [:think {:search-id (:search-id s) :level :novice
                     :request {:pos pos :history [] :moves-uci nil}}]]
           fx))
    (is (:flipped? s)) (is (= :white-vs-computer (:mode s)))
    (is (= {:white :human :black :computer} (:players (:game s))))
    (testing "a valid paste while thinking cancels first"
      (let [[_ fx2] (run s {:type :paste-fen :text fen})]
        (is (= [:cancel-search] (first fx2))) (is (= 1 (count (fx-of fx2 :cancel-search))))))
    (testing "an invalid paste while thinking changes nothing"
      (is (= [s [[:alert "That isn't a valid chess position."]]] (run s {:type :paste-fen :text "x"}))))))

(deftest open-pgn-ending-in-mate
  (let [[s fx] (run (assoc s0 :flipped? true) {:type :open-pgn :text "1. f3 e5 2. g4 Qh4# 0-1"})]
    (is (= [:show-position :highlights :topple] (mapv first fx)))
    (is (= [:highlights {:last-move [59 31] :check 4 :hint nil}] (second fx)))
    (is (= [:topple #{:white}] (last fx)))
    (is (= {:white :human :black :computer} (:players (:game s))))
    (is (= :novice (:level (:game s)))) (is (:flipped? s))))

(deftest undo-redo
  (let [[s] (run s0 e2e4 {:type :animation-done})
        [s] (run s {:type :engine-move :search-id (:search-id s) :move {:from 52 :to 36}}
                 {:type :animation-done})
        [u ufx] (run s {:type :undo})]
    (is (= 0 (count (:moves (:game u)))))
    (is (= [[:show-position (:board p/start)] [:highlights {:last-move nil :check nil :hint nil}]] ufx))
    (let [[r rfx] (run u {:type :redo})]
      (is (= (:game s) (:game r)))
      (is (= [[:show-position (:board (g/position (:game s)))]
              [:highlights {:last-move [52 36] :check nil :hint nil}]]
             rfx))
      (is (= [r []] (run r {:type :redo})))))
  (testing "undo back to the computer's turn asks it to think"
    (let [[s] (run s0 {:type :new-game :mode :computer-vs-black})
          [s] (run s {:type :engine-move :search-id (:search-id s) :move {:from 12 :to 28}}
                   {:type :animation-done})
          [u fx] (run s {:type :undo})]
      (is (empty? (fx-of fx :cancel-search)))
      (is (= [:show-position :highlights :think] (mapv first fx)))
      (is (:thinking? u)))))

(deftest view-and-prefs
  (is (= [(assoc s0 :flipped? true) [[:set-flipped true]]] (run s0 {:type :flip})))
  (is (= [s0 [[:reset-view]]] (run s0 {:type :reset-view})))
  (let [[s fx] (run s0 {:type :window-resized :width 1400 :height 900})]
    (is (= {:width 1400 :height 900} (get-in s [:prefs :window])))
    (is (= [[:save-prefs (:prefs s)]] fx)))
  (is (= [s0 []] (run s0 {:type :window-resized :width 1180 :height 860})))
  (is (= [s0 []] (run s0 {:type :window-resized :width 0 :height 860})))
  (let [[s fx] (run s0 {:type :set-level :level :fierce})]
    (is (= :fierce (:level (:game s)))) (is (= [[:save-prefs (:prefs s)]] fx))
    (is (= "White's turn  –  Fierce" (l/title s))))
  (is (= [s0 []] (run s0 {:type :set-level :level :novice}))))

(deftest targets-and-text
  (is (= #{20 28} (l/targets s0 12)))
  (is (= #{} (l/targets s0 52))) (is (= #{} (l/targets s0 28))) (is (= #{} (l/targets s0 nil)))
  (is (= #{} (l/targets (first (run s0 e2e4)) 52)))
  (is (= #{} (l/targets (first (run s0 {:type :new-game :mode :computer-vs-black})) 12)))
  (is (= #{20 28} (l/targets hvh 12)))
  (is (= "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1" (l/fen-text s0)))
  (let [text (l/pgn-text (first (run s0 e2e4)) "2026.11.30")]
    (is (re-find #"\[Date \"2026.11.30\"\]" text)) (is (re-find #"1\. e4 \*" text)))
  (is (= "½–½  (1. Kxd2)"
         (l/title (first (run (pasted hvh "4k3/8/8/8/8/8/3p4/4K3 w - - 0 1") (bm "e1d2")))))))

(deftest unknown-event
  (is (= [s0 []] (run s0 {:type :dance})))
  (is (= [s0 []] (run s0 {}))))

(deftest input-and-menus
  (is (= #{:white} (l/input-sides s0)))
  (is (= {:undo false :redo false :hint true :level true} (l/menu-state s0)))
  (let [[animating] (run s0 e2e4)
        [thinking] (run animating {:type :animation-done})]
    (is (= #{} (l/input-sides animating))) (is (= #{} (l/input-sides thinking)))
    (is (= {:undo true :redo false :hint false :level true} (l/menu-state thinking)))
    (let [[undone] (run thinking {:type :undo})]
      (is (= #{:white} (l/input-sides undone)))
      (is (= {:undo false :redo true :hint true :level true} (l/menu-state undone)))))
  (let [[s] (run s0 {:type :new-game :mode :computer-vs-black})]
    (is (= #{} (l/input-sides s))) (is (false? (:hint (l/menu-state s)))))
  (let [[s] (moves hvh "e2e4")]
    (is (= #{:black} (l/input-sides s))) (is (false? (:level (l/menu-state s)))))
  (let [[s] (run (pasted hvh "4k3/P7/8/8/8/8/8/4K3 w - - 0 1") {:type :board-move :from 48 :to 56})]
    (is (= #{} (l/input-sides s))))
  (let [[s] (run s0 {:type :hint})] (is (false? (:hint (l/menu-state s)))))
  (let [[s] (moves hvh "f2f3" "e7e5" "g2g4" "d8h4")]
    (is (= #{} (l/input-sides s))) (is (false? (:hint (l/menu-state s))))))

(deftest move-list-rows
  (is (= [] (l/move-rows s0)))
  (let [[s] (moves hvh "e2e4" "e7e5" "g1f3")]
    (is (= [["1." "e4" "e5"] ["2." "Nf3" ""]] (l/move-rows s))))
  (testing "a game begun with Black to move starts with … in White's column"
    (let [s (pasted hvh "4k3/8/8/8/8/8/4P3/4K3 b - - 0 7")]
      (is (= [] (l/move-rows s)))
      (let [[s] (moves s "e8d7" "e2e4" "d7e6")]
        (is (= [["7." "…" "Kd7"] ["8." "e4" "Ke6"]] (l/move-rows s)))))))

(deftest resync-after-trouble
  (let [[s] (run s0 e2e4)                     ; animating
        [s' fx] (l/resync s)]
    (is (not (:animating? s'))) (is (nil? (:pending-promotion s')))
    (is (= [:show-position (:board (g/position (:game s)))] (first fx)))
    (is (= [:highlights {:last-move [12 28] :check nil :hint nil}] (first (fx-of fx :highlights))))
    (is (seq (fx-of fx :think)) "the computer, now to move, is asked"))
  (let [[s] (moves hvh "f2f3" "e7e5" "g2g4" "d8h4")
        [_ fx] (l/resync s)]
    (is (= [[:topple #{:white}]] (fx-of fx :topple))) (is (empty? (fx-of fx :think)))))

(deftest same-window-size-saves-nothing
  (is (= [s0 []] (run s0 {:type :window-resized :width 1180 :height 860}))))

(deftest pasted-fen-is-normalised
  ;; final review A1: an inconsistent FEN is repaired, and the illegal move refused
  (let [[s fx] (run hvh {:type :paste-fen :text "4k3/pppppppp/8/8/8/8/PPPPPPPP/4K3 w KQkq - 0 1"})]
    (is (empty? (fx-of fx :alert)))
    (is (= #{} (:castling (g/position (:game s)))))
    (let [[s2 fx2] (run s {:type :board-move :from (p/sq "e1") :to (p/sq "g1")})]
      (is (= [[:snap-back]] fx2)) (is (empty? (:moves (:game s2))))))
  (let [[s fx] (run hvh {:type :paste-fen :text "4k3/8/8/3P4/8/8/8/4K3 w - e6 0 1"})]
    (is (empty? (fx-of fx :alert)))
    (let [[s2 fx2] (run s {:type :board-move :from (p/sq "d5") :to (p/sq "e6")})]
      (is (= [[:snap-back]] fx2)) (is (empty? (:moves (:game s2)))))))

(deftest engine-failures
  ;; final review B3
  (let [alert [[:alert "The computer couldn't find a move. You can undo or start a new game."]]
        [s] (run s0 e2e4 {:type :animation-done})
        id (:search-id s)]
    (is (:thinking? s))
    (let [[s2 fx] (run s {:type :engine-failed :search-id id})]
      (is (not (:thinking? s2))) (is (= alert fx)))
    (let [[s2 fx] (run s {:type :engine-failed :search-id (dec id)})]
      (is (= s s2)) (is (empty? fx)))
    (let [[h] (run hvh {:type :hint})
          [h2 fx] (run h {:type :engine-failed :search-id (:search-id h)})]
      (is (:hinting? h))
      (is (not (:hinting? h2))) (is (= alert fx)))))

(deftest move-rows-are-cached
  ;; final review B7
  (let [[s] (moves hvh "e2e4" "e7e5" "g1f3" "b8c6")
        calls (atom 0)
        san n/san]
    (with-redefs [n/san (fn [& args] (swap! calls inc) (apply san args))]
      (let [rows (l/move-rows s)]
        (reset! calls 0)
        (is (= rows (l/move-rows s)))
        (is (= 0 @calls))
        (let [[s2] (moves s "f1b5")]
          (reset! calls 0)
          (is (= [["1." "e4" "e5"] ["2." "Nf3" "Nc6"] ["3." "Bb5" ""]] (l/move-rows s2)))
          (is (= 1 @calls)))))))

(deftest computer-vs-computer
  (let [[s fx] (run s0 {:type :new-game :mode :computer-vs-computer})
        [_ {:keys [search-id]}] (first (fx-of fx :think))]
    (is (not (:flipped? s))) (is (:thinking? s)) (is (= 1 (count (fx-of fx :think))))
    (is (= #{} (l/input-sides s)))
    (is (= "White's turn  –  Novice" (l/title s)))
    (is (not-any? (l/menu-state s) [:undo :redo :hint])) (is (:level (l/menu-state s)))
    (testing "it keeps going by itself"
      (let [[s1 fx1] (run s {:type :engine-move :search-id search-id :move {:from 12 :to 28}})
            [s2 fx2] (run s1 {:type :animation-done})]
        (is (= 1 (count (fx-of fx1 :animate)))) (is (empty? (fx-of fx1 :think)))
        (is (= 1 (count (fx-of fx2 :think)))) (is (:thinking? s2))
        (testing "undo, redo, hint and the board do nothing"
          (doseq [e [{:type :undo} {:type :redo} {:type :hint}]]
            (is (= [s2 []] (l/step s2 e))))
          (is (= [s2 [[:snap-back]]] (l/step s2 {:type :board-move :from 52 :to 36}))))
        (testing "another New Game stops it"
          (let [[s3 fx3] (run s2 {:type :new-game :mode :human-vs-human})
                [_ {id2 :search-id}] (first (fx-of fx2 :think))]
            (is (= 1 (count (fx-of fx3 :cancel-search)))) (is (not (:thinking? s3)))
            (is (= [s3 []] (l/step s3 {:type :engine-move :search-id id2 :move {:from 52 :to 36}})))))))
    (testing "it stops at the end of the game"
      (let [mate (assoc s :thinking? false
                        :game (reduce #(g/play %1 (p/parse-uci %2)) (:game s) ["f2f3" "e7e5" "g2g4" "d8h4"]))
            [s' fx'] (run (assoc mate :animating? true) {:type :animation-done})]
        (is (empty? (fx-of fx' :think))) (is (= [[:topple #{:white}]] (fx-of fx' :topple)))
        (is (not (:thinking? s')))))))

;; ---------------------------------------------------------------- Show Highlights

(def blank {:last-move nil :check nil :hint nil})
(deftest highlights-toggle
  (is (= [s0 []] (l/step s0 {:type :set-highlights :on? true})) "no change, no effects")
  (let [[off fx] (run s0 {:type :set-highlights :on? false})]
    (is (false? (get-in off [:prefs :highlights?])))
    (is (= [[:show-targets false] [:highlights blank] [:save-prefs (:prefs off)]] fx))
    (is (= [off []] (l/step off {:type :hint})))
    (is (not (:hint (l/menu-state off))))
    (testing "moves are made without markings"
      (let [[s fx] (run off {:type :board-move :from 12 :to 28})]
        (is (= 1 (count (fx-of fx :animate))))
        (is (every? #(= blank (second %)) (fx-of fx :highlights)))))
    (testing "check is not marked either (Ra1-a8+ would mark e8 with highlights on)"
      (let [rook-check (g/new-game {:players {:white :human :black :human}
                                    :start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 w - - 0 1")})
            [_ fx-off] (run (assoc off :game rook-check) {:type :board-move :from 0 :to 56})
            [_ fx-on]  (run (assoc s0 :game rook-check) {:type :board-move :from 0 :to 56})]
        (is (= 1 (count (fx-of fx-off :animate))))
        (is (every? #(= blank (second %)) (fx-of fx-off :highlights)))
        (is (= 60 (:check (second (last (fx-of fx-on :highlights))))))))
    (testing "turning it back on restores the markings"
      (let [[moved] (run off {:type :new-game :mode :human-vs-human} {:type :board-move :from 12 :to 28})
            [on fx] (run moved {:type :set-highlights :on? true})]
        (is (true? (get-in on [:prefs :highlights?])))
        (is (= [:show-targets true] (first fx)))
        (is (= [12 28] (:last-move (second (first (fx-of fx :highlights)))))))))
  (testing "turning it off cancels a hint in progress and clears a shown hint"
    (let [[hinting fx] (run s0 {:type :hint})
          [_ {:keys [search-id]}] (first (fx-of fx :hint-search))
          [off fx2] (run hinting {:type :set-highlights :on? false})]
      (is (= [:cancel-search] (first fx2))) (is (not (:hinting? off)))
      (is (= [off []] (l/step off {:type :hint-result :search-id search-id :move {:from 12 :to 28}})))
      (let [[shown] (run hinting {:type :hint-result :search-id search-id :move {:from 12 :to 28}})
            [off2 fx3] (run shown {:type :set-highlights :on? false})]
        (is (nil? (:hint off2))) (is (= blank (second (first (fx-of fx3 :highlights)))))))))
(deftest start-up-tells-the-board
  (let [[_ fx] (run (l/init (assoc prefs/defaults :highlights? false)) {:type :new-game :mode :white-vs-computer})]
    (is (= [[:show-targets false]] (fx-of fx :show-targets)))))

;; beyond the brief
(deftest highlights-toggle-edges
  (testing "the toggle's value is reported for the menu's check mark"
    (is (= {:highlights? true :touch-move? false} (l/toggles s0)))
    (is (= {:highlights? false :touch-move? false} (l/toggles (first (run s0 {:type :set-highlights :on? false}))))))
  (testing "a value that is not a boolean changes nothing"
    (is (= [s0 []] (l/step s0 {:type :set-highlights :on? nil})))
    (is (= [s0 []] (l/step s0 {:type :set-highlights :on? "no"}))))
  (testing "the exact order, with a hint search outstanding"
    (let [[hinting] (run s0 {:type :hint})
          [off fx] (run hinting {:type :set-highlights :on? false})]
      (is (= [[:cancel-search] [:show-targets false] [:highlights blank] [:save-prefs (:prefs off)]] fx))))
  (testing "turning it off while the computer thinks leaves the computer thinking"
    (let [[thinking] (run s0 e2e4 {:type :animation-done})
          [off fx] (run thinking {:type :set-highlights :on? false})]
      (is (:thinking? off)) (is (= (:search-id thinking) (:search-id off)))
      (is (empty? (fx-of fx :cancel-search)))))
  (testing "turning it off while a move animates leaves the animation running"
    (let [[animating] (run s0 e2e4)
          [off fx] (run animating {:type :set-highlights :on? false})]
      (is (:animating? off)) (is (= [:show-targets :highlights :save-prefs] (mapv first fx)))
      (is (seq (fx-of (second (run off {:type :animation-done})) :think)))))
  (testing "resync re-tells the board the setting"
    (let [[off] (run s0 {:type :set-highlights :on? false} e2e4)
          [_ fx] (l/resync off)]
      (is (= [[:show-targets false]] (fx-of fx :show-targets)))
      (is (every? #(= blank (second %)) (fx-of fx :highlights))))
    (is (= [[:show-targets true]] (fx-of (second (l/resync s0)) :show-targets))))
  (testing "init reflects the saved value"
    (is (false? (:highlights? (l/toggles (l/init (assoc prefs/defaults :highlights? false))))))))

(deftest engine-failure-with-no-human
  (let [[s fx] (run s0 {:type :new-game :mode :computer-vs-computer})
        [_ {:keys [search-id]}] (first (fx-of fx :think))]
    (is (= [[:alert "The computer couldn't find a move. Start a new game to continue."]]
           (second (run s {:type :engine-failed :search-id search-id}))))))

(deftest touch-move
  (testing "off by default: touching obliges nothing"
    (is (= [hvh []] (l/step hvh {:type :piece-touched :sq 12})))
    (is (= [hvh []] (l/step hvh {:type :set-touch-move :on? false}))))
  (let [[tm fx] (run hvh {:type :set-touch-move :on? true})]
    (is (= [[:save-prefs (:prefs tm)]] fx)) (is (:touch-move? (l/toggles tm)))
    (testing "a piece that cannot move does not become touched"
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 0}))))          ; the a1 rook
    (testing "an opponent's piece does not become touched"
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 52}))))
    (let [[t fx] (run tm {:type :piece-touched :sq 12})]
      (is (= 12 (:touched t))) (is (= [[:lock-selection 12]] fx))
      (is (= [t []] (l/step t {:type :piece-touched :sq 6})) "already holding one")
      (is (= #{20 28} (l/targets t 12))) (is (= #{} (l/targets t 6)))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 12 :to nil})))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 12 :to 36})))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 6 :to 21})))
      (testing "moving it ends the obligation"
        (let [[m fx] (run t {:type :board-move :from 12 :to 28})]
          (is (nil? (:touched m))) (is (= 1 (count (:moves (:game m)))))
          (is (= [:lock-selection nil] (first fx))) (is (= 1 (count (fx-of fx :animate))))))
      (testing "whatever replaces the position ends it"
        (doseq [e [{:type :new-game :mode :human-vs-human}
                   {:type :paste-fen :text "4k3/8/8/8/8/8/8/R3K3 w Q - 0 1"}
                   {:type :open-pgn :text "1. d4 d5 *"}]]
          (let [[r fx] (run t e)]
            (is (nil? (:touched r)) (str e)) (is (= [[:lock-selection nil]] (fx-of fx :lock-selection))))))
      (testing "switching it off ends it"
        (let [[r fx] (run t {:type :set-touch-move :on? false})]
          (is (nil? (:touched r))) (is (= [:lock-selection nil] (first fx)))))))
  (testing "undo ends it"
    (let [[tm] (run hvh {:type :set-touch-move :on? true} {:type :board-move :from 12 :to 28} {:type :animation-done}
                    {:type :piece-touched :sq 52})
          [r fx] (run tm {:type :undo})]
      (is (= 52 (:touched tm))) (is (nil? (:touched r)))
      (is (= [[:lock-selection nil]] (fx-of fx :lock-selection)))))
  (testing "a cancelled promotion leaves the pawn touched and able to promote"
    (let [promo (-> hvh (assoc :game (g/new-game {:players {:white :human :black :human}
                                                  :start (p/parse-fen "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")})))
          [t] (run promo {:type :set-touch-move :on? true} {:type :piece-touched :sq 48}
                   {:type :board-move :from 48 :to 56} {:type :promotion-cancelled})]
      (is (= 48 (:touched t))) (is (nil? (:pending-promotion t)))
      (let [[d] (run t {:type :board-move :from 48 :to 56} {:type :promotion-chosen :piece :q})]
        (is (nil? (:touched d))) (is (= :wQ (get-in (g/position (:game d)) [:board 56]))))))
  (testing "against the computer it binds only the human"
    (let [[t] (run s0 {:type :set-touch-move :on? true} {:type :piece-touched :sq 12})
          [m] (run t {:type :board-move :from 12 :to 28} {:type :animation-done})]
      (is (= 12 (:touched t))) (is (nil? (:touched m))) (is (:thinking? m))
      (is (= [m []] (l/step m {:type :piece-touched :sq 6})) "not while the computer is to move")))
  (testing "with highlights off as well, the piece can still be moved"
    (let [[t] (run hvh {:type :set-highlights :on? false} {:type :set-touch-move :on? true} {:type :piece-touched :sq 12})
          [m fx] (run t {:type :board-move :from 12 :to 28})]
      (is (= #{20 28} (l/targets t 12))) (is (= 1 (count (fx-of fx :animate)))))))

;; beyond the brief
(deftest touch-move-edges
  (let [[tm] (run hvh {:type :set-touch-move :on? true})
        [t] (run tm {:type :piece-touched :sq 12})]
    (testing "the toggle's value is reported, and read from saved prefs"
      (is (= {:highlights? true :touch-move? false} (l/toggles hvh)))
      (is (= {:highlights? true :touch-move? true} (l/toggles tm)))
      (is (true? (:touch-move? (l/toggles (l/init (assoc prefs/defaults :touch-move? true))))))
      (is (= [t []] (l/step t {:type :set-touch-move :on? true})) "no change, no effects"))
    (testing "a value that is not a boolean changes nothing"
      (is (= [hvh []] (l/step hvh {:type :set-touch-move :on? nil})))
      (is (= [tm []] (l/step tm {:type :set-touch-move :on? "no"}))))
    (testing "switching it off with nothing touched only saves"
      (let [[off fx] (run tm {:type :set-touch-move :on? false})]
        (is (= [[:save-prefs (:prefs off)]] fx)) (is (false? (get-in off [:prefs :touch-move?])))))
    (testing "nothing is touched while a move animates, a promotion is asked, or the game is over"
      (let [[animating] (run tm e2e4)]
        (is (= [animating []] (l/step animating {:type :piece-touched :sq 52}))))
      (let [[asking] (run (assoc tm :game (g/new-game {:players {:white :human :black :human}
                                                      :start (p/parse-fen "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")}))
                          {:type :board-move :from 48 :to 56})]
        (is (= [asking []] (l/step asking {:type :piece-touched :sq 4}))))
      (let [[mate] (moves tm "f2f3" "e7e5" "g2g4" "d8h4")]
        (is (= [mate []] (l/step mate {:type :piece-touched :sq 12})))))
    (testing "an empty square or a bad value is not touched"
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 28})))
      (is (= [tm []] (l/step tm {:type :piece-touched :sq nil}))))
    ;; amended in the final fix wave (item 3): the touch itself now cancels the
    ;; hint search, so the move no longer has one to cancel
    (testing "a move to a target from the touched square, after a hint search was out, still releases the lock"
      (let [[h] (run tm {:type :hint})
            [th tfx] (run h {:type :piece-touched :sq 12})
            [m fx] (run th e2e4)]
        (is (= 12 (:touched th)))
        (is (= [:cancel-search :lock-selection] (map first tfx)))
        (is (= [:lock-selection :animate] (take 2 (map first fx))))
        (is (nil? (:touched m)))))
    (testing "resync puts the lock back after the position"
      (let [[r fx] (l/resync t)
            kinds (mapv first fx)]
        (is (= 12 (:touched r)))
        (is (= [[:lock-selection 12]] (fx-of fx :lock-selection)))
        (is (< (.indexOf kinds :show-position) (.indexOf kinds :lock-selection))))
      (is (empty? (fx-of (second (l/resync tm)) :lock-selection))))))

(deftest hint-while-touched
  (let [[tm] (run hvh {:type :set-touch-move :on? true})
        [t fx] (run tm {:type :piece-touched :sq 12})]
    (testing "the plain case is still exactly the lock"
      (is (= [[:lock-selection 12]] fx)))
    (testing "no Hint while a piece is touched"
      (is (= [t []] (l/step t {:type :hint})))
      (is (false? (:hint (l/menu-state t)))))
    (testing "available again after the move"
      (let [[m] (run t e2e4 {:type :animation-done})]
        (is (nil? (:touched m))) (is (true? (:hint (l/menu-state m))))
        (is (seq (fx-of (second (run m {:type :hint})) :hint-search))))))
  (testing "touching during a hint search cancels it; a late result is dropped"
    (let [[tm] (run hvh {:type :set-touch-move :on? true})
          [h hfx] (run tm {:type :hint})
          [_ {:keys [search-id]}] (first (fx-of hfx :hint-search))
          [t fx] (run h {:type :piece-touched :sq 12})]
      (is (= [[:cancel-search] [:lock-selection 12]] fx))
      (is (not (:hinting? t))) (is (= (inc search-id) (:search-id t)))
      (is (= [t []] (l/step t {:type :hint-result :search-id search-id :move {:from 6 :to 21}})))))
  (testing "touching with a hint shown clears it"
    (let [[tm] (run hvh {:type :set-touch-move :on? true})
          [h hfx] (run tm {:type :hint})
          [_ {:keys [search-id]}] (first (fx-of hfx :hint-search))
          [shown] (run h {:type :hint-result :search-id search-id :move {:from 6 :to 21}})
          [t fx] (run shown {:type :piece-touched :sq 12})]
      (is (= [6 21] (:hint shown)))
      (is (nil? (:hint t))) (is (= 12 (:touched t)))
      (is (= [[:lock-selection 12] [:highlights blank]] fx)))))

(deftest features-together
  (testing "in Computer vs. Computer touching does nothing and the toggle only saves"
    (let [[cvc] (run s0 {:type :new-game :mode :computer-vs-computer})
          [tm fx] (run cvc {:type :set-touch-move :on? true})]
      (is (= [[:save-prefs (:prefs tm)]] fx))
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 12})))))
  (let [[t] (run hvh {:type :set-touch-move :on? true} {:type :piece-touched :sq 12})]
    (testing "Show Highlights either way keeps the touched piece and says nothing of the lock"
      (let [[off fx] (run t {:type :set-highlights :on? false})
            [on fx2] (run off {:type :set-highlights :on? true})]
        (is (= 12 (:touched off))) (is (empty? (fx-of fx :lock-selection)))
        (is (= 12 (:touched on))) (is (empty? (fx-of fx2 :lock-selection)))))
    (testing "resync with a touched piece and highlights off"
      (let [[off] (run t {:type :set-highlights :on? false})
            [_ fx] (l/resync off)
            kinds (mapv first fx)]
        (is (some #{[:show-targets false]} fx))
        (is (some #{[:lock-selection 12]} fx))
        (is (< (.indexOf kinds :show-position) (.indexOf kinds :lock-selection))))))
  (testing "switching Touch-Move off with the promotion chooser open keeps the choice"
    (let [promo (assoc hvh :game (g/new-game {:players {:white :human :black :human}
                                              :start (p/parse-fen "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")}))
          [asking] (run promo {:type :set-touch-move :on? true} {:type :piece-touched :sq 48}
                        {:type :board-move :from 48 :to 56})
          [off] (run asking {:type :set-touch-move :on? false})]
      (is (= {:from 48 :to 56} (:pending-promotion asking)))
      (is (= {:from 48 :to 56} (:pending-promotion off))) (is (nil? (:touched off))))))
