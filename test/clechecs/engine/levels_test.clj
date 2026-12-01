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

(deftest book-reply-is-asynchronous
  (let [caller (Thread/currentThread)
        seen (promise)]
    (levels/choose-async {:pos p/start :history [] :moves-uci []} :decent
                         #(deliver seen [(Thread/currentThread) %]))
    (let [[t r] (deref seen 8000 nil)]
      (is (not= caller t))
      (is (:book? r))
      (is (e/legal? p/start (:move r))))))

(defn- threads-named
  "The live threads with name nm."
  [nm]
  (set (filter #(= nm (.getName ^Thread %)) (keys (Thread/getAllStackTraces)))))

(defn- start-and-cancel
  "Call choose-async on request at level-id and cancel at once. Returns
  {:threads ts :calls (atom [cancel-returned-before-call? ...])}, where ts are
  the threads named thread-name started since the call and still alive."
  [request level-id thread-name]
  (let [before (threads-named thread-name)
        cancelled (atom false)
        calls (atom [])
        cancel (levels/choose-async request level-id (fn [_] (swap! calls conj @cancelled)))]
    (cancel)
    (reset! cancelled true)
    {:threads (remove before (threads-named thread-name)) :calls calls}))

(defn- finished?
  "True when every thread in ts has ended within ms."
  [ts ms]
  (every? (fn [^Thread t] (.join t (long ms)) (not (.isAlive t))) ts))

(deftest cancel-stops-book-delivery
  ;; The book reply is delivered on its own thread at once, so a cancel can
  ;; race it. The contract: once cancel has returned, the callback is never
  ;; called. Each call records whether cancel had already returned.
  (dotimes [_ 50]
    (let [{:keys [threads calls]} (start-and-cancel {:pos p/start :history [] :moves-uci []}
                                                    :decent "clechecs-book")]
      (is (finished? threads 5000))
      (is (<= (count @calls) 1))
      (is (not-any? true? @calls)))))

(deftest cancel-stops-search
  ;; Fierce from the start with no book: an uncancelled search runs for at
  ;; least half its time limit (1 s or more), so it cannot have delivered before
  ;; the cancel, and it would still be running after 500 ms. A cancelled search
  ;; stops within a few thousand nodes; once its thread has ended, no callback
  ;; can come.
  (is (>= (long (:time-ms (levels/level :fierce))) 2000))
  (let [{:keys [threads calls]} (start-and-cancel {:pos p/start :history [] :moves-uci nil}
                                                  :fierce "clechecs-search")]
    (is (finished? threads 500))
    (is (empty? @calls))))

(deftest failing-search-passes-the-error-through
  ;; final review B3
  (let [old System/err pr (promise)]
    (System/setErr (java.io.PrintStream. (java.io.ByteArrayOutputStream.)))
    (try (levels/choose-async {:pos {:board nil :turn :white} :history [] :moves-uci nil} :terrible #(deliver pr %))
         (let [r (deref pr 5000 nil)]
           (is (= {:move nil :book? false} (dissoc r :error)))
           (is (instance? Throwable (:error r))))
         (finally (System/setErr old)))))

(deftest one-legal-move-is-played-at-once
  ;; final review B5: Fierce would otherwise think for its whole 4 s
  (let [pos (p/parse-fen "7k/8/8/8/8/8/6q1/7K w - - 0 1")
        caller (Thread/currentThread)
        pr (promise)]
    (is (= 1 (count (e/legal-moves pos))))
    (let [t0 (System/nanoTime)]
      (levels/choose-async {:pos pos :history [] :moves-uci nil} :fierce
                           #(deliver pr [(Thread/currentThread) %]))
      (let [[t r] (deref pr 5000 nil)
            ms (/ (- (System/nanoTime) t0) 1e6)]
        (is (< ms 200) (str ms " ms"))
        (is (not= caller t))
        (is (= {:move (first (e/legal-moves pos)) :book? false} r))))))
