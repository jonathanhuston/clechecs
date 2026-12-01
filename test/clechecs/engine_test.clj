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
