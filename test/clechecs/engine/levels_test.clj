(ns clechecs.engine.levels-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.position :as p]
            [clechecs.engine :as e]
            [clechecs.engine.levels :as levels]))

(deftest level-table
  (is (= [:terrible :novice :decent :strong :fierce] (mapv :id levels/levels)))
  (is (= "Decent" (:name (levels/level :decent))))
  (is (nil? (levels/level :nope))))

(deftest choosing
  (let [ask (fn [id req] (let [pr (promise)] (levels/choose-async req id #(deliver pr %)) (deref pr 8000 nil)))]
    (is (:book? (ask :novice {:pos p/start :history [] :moves-uci []})))
    (is (false? (:book? (ask :terrible {:pos p/start :history [] :moves-uci []}))))
    (is (false? (:book? (ask :novice {:pos p/start :history [] :moves-uci nil}))))
    (is (e/legal? p/start (:move (ask :decent {:pos p/start :history [] :moves-uci nil}))))))

(deftest unknown-level-throws-on-caller
  (is (= :unknown-level
         (try (levels/choose-async {:pos p/start :history [] :moves-uci []} :nope (fn [_]))
              (catch clojure.lang.ExceptionInfo x (:type (ex-data x)))))))

(deftest book-reply-is-asynchronous-and-cancellable
  (let [caller (Thread/currentThread)
        seen (promise)]
    (levels/choose-async {:pos p/start :history [] :moves-uci []} :decent
                         #(deliver seen [(Thread/currentThread) %]))
    (let [[t r] (deref seen 8000 nil)]
      (is (not= caller t))
      (is (:book? r))
      (is (e/legal? p/start (:move r)))))
  (let [got (atom nil)
        cancel (levels/choose-async {:pos p/start :history [] :moves-uci []} :decent #(reset! got %))]
    (cancel)
    (Thread/sleep 200)
    (is (nil? @got)))
  (let [got (atom nil)
        cancel (levels/choose-async {:pos p/start :history [] :moves-uci nil} :fierce #(reset! got %))]
    (cancel)
    (Thread/sleep 500)
    (is (nil? @got))))
