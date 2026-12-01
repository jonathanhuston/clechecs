(ns clechecs.engine-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine :as e]))

(defn pos [f] (p/parse-fen f))

(deftest moves
  (is (= 20 (count (e/legal-moves p/start))))
  (is (e/legal? p/start {:from 12 :to 28}))
  (is (not (e/legal? p/start {:from 12 :to 36})))
  (is (= "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
         (p/fen (e/make-move p/start {:from 12 :to 28}))))
  (is (= :illegal-move (try (e/make-move p/start {:from 12 :to 36})
                            (catch clojure.lang.ExceptionInfo x (:type (ex-data x))))))
  (is (= 4 (count (filter :promo (e/legal-moves (pos "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")))))))

(deftest promotion-needs-piece
  (let [q (pos "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")]
    (is (not (e/legal? q {:from 48 :to 56})))
    (is (e/legal? q {:from 48 :to 56 :promo :n}))
    (is (= :illegal-move (try (e/make-move q {:from 48 :to 56})
                              (catch clojure.lang.ExceptionInfo x (:type (ex-data x))))))
    (is (= :wN (get-in (e/make-move q {:from 48 :to 56 :promo :n}) [:board 56])))))

(deftest check
  (is (not (e/in-check? p/start)))
  (is (e/in-check? (pos "4k3/8/8/8/8/8/8/4RK2 b - - 0 1"))))

(deftest statuses
  (is (= :ongoing   (e/status p/start)))
  (is (= :checkmate (e/status (pos "R5k1/5ppp/8/8/8/8/5PPP/6K1 b - - 1 1"))))
  (is (= :stalemate (e/status (pos "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1"))))
  (doseq [f ["4k3/8/8/8/8/8/8/4K3 w - - 0 1" "4k3/8/8/8/8/8/8/3BK3 w - - 0 1"
             "4k3/8/8/8/8/8/8/3NK3 w - - 0 1" "2b1k3/8/8/8/8/8/8/4KB2 w - - 0 1"]]
    (is (= :insufficient-material (e/status (pos f)))))
  (doseq [f ["4k3/8/8/8/8/8/8/3RK3 w - - 0 1" "5b2/4k3/8/8/8/8/8/4KB2 w - - 0 1"
             "4k3/8/8/8/8/8/8/2NNK3 w - - 0 1"]]
    (is (= :ongoing (e/status (pos f))))))

(deftest validity
  (is (e/valid-position? p/start))
  (is (e/valid-position? (pos "4k3/8/8/8/8/8/8/4KR2 w - - 0 1")))
  (doseq [f ["8/8/8/8/8/8/8/4K3 w - - 0 1"
             "8/8/8/8/8/8/8/8 w - - 0 1"
             "4k3/8/8/8/8/8/8/P3K3 w - - 0 1"
             "4k3/8/8/8/8/8/8/4RK2 w - - 0 1"
             "4k2K/8/8/8/8/8/8/4K3 w - - 0 1"]]
    (is (not (e/valid-position? (pos f))) f)))

(deftest promo-nil-is-absent
  (is (e/legal? p/start {:from 12 :to 28 :promo nil}))
  (is (= (e/make-move p/start {:from 12 :to 28})
         (e/make-move p/start {:from 12 :to 28 :promo nil}))))

;; ---------------------------------------------------------------- search

(def kiwi "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")

(defn best [f opts] (e/search (p/parse-fen f) opts))
(defn pv-mates? [f r] (= :checkmate (e/status (reduce e/make-move (p/parse-fen f) (:pv r)))))

(deftest finds-mates
  (let [f "6k1/5ppp/8/8/8/8/5PPP/R5K1 w - - 0 1" r (best f {:max-depth 4})]
    (is (= {:from 0 :to 56} (:move r))) (is (= (- 30000 1) (:score r))))
  (let [f "8/7k/R7/1R6/8/8/8/K7 w - - 0 1" r (best f {:max-depth 6})]
    (is (= (- 30000 3) (:score r))) (is (pv-mates? f r)))
  ;; The brief had 8/8/7k/R7/1R6/8/8/K7 here, but that is a mate in 2 (1. Rg4 Kh7
  ;; 2. Rh5#); with the king on g6 it is a true mate in 3 (checked by brute force).
  (let [f "8/8/6k1/R7/1R6/8/8/K7 w - - 0 1" r (best f {:max-depth 8})]
    (is (= (- 30000 5) (:score r))) (is (pv-mates? f r)))
  (is (= (- 30000 1) (:score (best "7k/5Q2/6K1/8/8/8/8/8 w - - 0 1" {:max-depth 4})))))

(deftest takes-free-material
  (is (= {:from 28 :to 35} (:move (best "4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1" {:max-depth 4})))))

(deftest no-move-when-game-is-over
  (is (nil? (:move (best "R5k1/5ppp/8/8/8/8/5PPP/6K1 b - - 1 1" {:max-depth 3})))))

(deftest respects-time
  (let [r (best kiwi {:time-ms 200})] (is (some? (:move r))) (is (< (:time-ms r) 400))))

(deftest ^:slow mates-with-queen-and-with-rook
  (doseq [f ["8/8/8/4k3/8/8/8/KQ6 w - - 0 1" "8/8/8/4k3/8/8/8/KR6 w - - 0 1"]]
    (let [end (loop [pos (p/parse-fen f) hist [] n 0]
                (if (or (not= :ongoing (e/status pos)) (= n 120)) pos
                    (recur (e/make-move pos (:move (e/search pos {:time-ms 100 :history hist})))
                           (conj hist pos) (inc n))))]
      (is (= :checkmate (e/status end)) f))))

(deftest cancels
  (let [called (atom false)
        cancel (e/search-async (p/parse-fen kiwi) {} (fn [_] (reset! called true)))]
    (Thread/sleep 100) (cancel) (Thread/sleep 400)
    (is (false? @called))
    (is (not-any? #(= "clechecs-search" (.getName ^Thread %)) (keys (Thread/getAllStackTraces))))))

(deftest async-delivers
  (let [p (promise)] (e/search-async p/start {:max-depth 3} #(deliver p %))
    (is (e/legal? p/start (:move (deref p 5000 nil))))))

(deftest noise-is-seeded
  (is (= (:move (best kiwi {:max-depth 2 :noise 80 :seed 7}))
         (:move (best kiwi {:max-depth 2 :noise 80 :seed 7})))))

(deftest repetition-through-history
  ;; K v KQ, Black to move: lost without help (about -1400 for Black). The
  ;; history is the shuffle Kf7 Qd2 Ke8 Qd1 played twice, so after 1... Kf7
  ;; the position with White to move would occur for the third time: a draw
  ;; Black takes. With the shuffle played only once it would be its second
  ;; occurrence, which is not a draw, and Black stays lost.
  (let [p0 (pos "4k3/8/8/8/8/8/8/3QK3 b - - 2 2")
        shuffle [{:from 60 :to 53} {:from 3 :to 11} {:from 53 :to 60} {:from 11 :to 3}]
        line (reductions e/make-move p0 (concat shuffle shuffle))   ; 9 positions
        twice (vec (rest (butlast line)))                           ; A B C P0 A B C
        once (vec (drop 4 (butlast line)))                          ; A B C
        now (last line)]
    (is (< (:score (e/search p0 {:max-depth 4})) -500))
    (let [r (e/search now {:max-depth 4 :history twice})]
      (is (= 0 (:score r))) (is (= {:from 60 :to 53} (:move r))))
    (is (< (:score (e/search now {:max-depth 4 :history once})) -500))))

(deftest mate-beats-the-fifty-move-rule
  ;; Every quiet piece move reaches halfmove 100; Ra8 does so with mate, which
  ;; must still count as mate (the pawn moves reset the clock and score far less).
  (let [r (best "6k1/5ppp/8/8/8/8/5PPP/R5K1 w - - 99 80" {:max-depth 3})]
    (is (= {:from 0 :to 56} (:move r))) (is (= (- 30000 1) (:score r)))))

(deftest external-cancel-stops-async-search
  (let [called (atom false) flag (java.util.concurrent.atomic.AtomicBoolean.)]
    (e/search-async (p/parse-fen kiwi) {:cancel flag} (fn [_] (reset! called true)))
    (Thread/sleep 100) (.set flag true) (Thread/sleep 400)
    (is (false? @called))
    (is (not-any? #(= "clechecs-search" (.getName ^Thread %)) (keys (Thread/getAllStackTraces))))))

(deftest nil-options-are-absent
  (let [r (e/search p/start {:max-depth 2 :time-ms nil :cancel nil :noise nil :seed nil
                             :tt-bits nil :history nil})]
    (is (e/legal? p/start (:move r))) (is (= 2 (:depth r)))))

;; ---------------------------------------------------------------- normalise (final review A1)

(defn- norm [f] (e/normalise (pos f)))

(deftest normalise-drops-impossible-castling
  (let [q (norm "4k3/pppppppp/8/8/8/8/PPPPPPPP/4K3 w KQkq - 0 1")]
    (is (= #{} (:castling q)))
    (is (not (e/legal? q {:from 4 :to 6})))
    (is (not (e/legal? q {:from 4 :to 2}))))
  (let [q (norm "4k3/8/8/8/8/8/8/4K2N w K - 0 1")]
    (is (= #{} (:castling q)))
    (is (not (e/legal? q {:from 4 :to 6}))))
  (is (= #{:K :q} (:castling (norm "r3k2r/8/8/8/8/8/8/R3K2R w Kq - 0 1"))))
  (is (= #{:Q :k} (:castling (norm "4k2r/8/8/8/8/8/8/R3K3 w KQkq - 0 1")))))

(deftest normalise-drops-impossible-en-passant
  (let [q (norm "4k3/8/8/3P4/8/8/8/4K3 w - e6 0 1")]
    (is (nil? (:ep q)))
    (is (not (e/legal? q {:from (p/sq "d5") :to (p/sq "e6")}))))
  (let [q (norm "4k3/8/8/8/8/8/3PP3/4K3 w - e3 0 1")]
    (is (nil? (:ep q)))
    (is (not (e/legal? q {:from (p/sq "d2") :to (p/sq "e3")})))))

(deftest normalise-keeps-consistent-positions
  (is (= p/start (e/normalise p/start)))
  (let [f "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"]
    (is (= (pos f) (norm f)))
    (is (= (p/sq "e3") (:ep (norm f)))))
  (let [f "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1"]
    (is (= (pos f) (norm f)))))

(deftest validity-of-pawns-on-the-edge
  (is (not (e/valid-position? (pos "P3k3/8/8/8/8/8/8/4K3 w - - 0 1"))))
  (is (not (e/valid-position? (pos "4k3/8/8/8/8/8/8/p3K3 w - - 0 1")))))

;; ---------------------------------------------------------------- failing searches (final review B3)

(defn- with-quiet-err
  "Call f with System/err captured; returns [f's result, text printed to it]."
  [f]
  (let [old System/err
        buf (java.io.ByteArrayOutputStream.)]
    (System/setErr (java.io.PrintStream. buf true))
    (try [(f) (str buf)] (finally (System/setErr old)))))

(deftest failing-search-reports-error
  (let [[r err] (with-quiet-err
                  #(let [p (promise)]
                     (e/search-async {:board nil :turn :white} {:max-depth 2} (fn [r] (deliver p r)))
                     (deref p 5000 ::none)))]
    (is (map? r))
    (is (nil? (:move r)))
    (is (instance? Throwable (:error r)))
    (is (seq err) "the stack trace is still printed")))

(deftest cancelled-failing-search-delivers-nothing
  (let [called (atom false)
        _ (with-quiet-err
                  #(with-redefs-fn {#'clechecs.engine/search*
                                    (fn [& _] (Thread/sleep 300) (throw (ex-info "boom" {})))}
                     (fn []
                       (let [cancel (e/search-async p/start {} (fn [_] (reset! called true)))]
                         (Thread/sleep 50) (cancel) (Thread/sleep 500)))))]
    (is (false? @called))))
