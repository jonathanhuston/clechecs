(ns clechecs.engine.levels
  "The five difficulty levels and the computer's move choice."
  (:require [clechecs.engine :as e]
            [clechecs.engine.book :as book]
            [clechecs.position :as p]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def levels
  [{:id :terrible :name "Terrible" :max-depth 1 :noise 225 :book? false}
   {:id :novice   :name "Novice"   :max-depth 2 :noise 225 :book? true}
   {:id :decent   :name "Decent"   :max-depth 3 :noise 140 :book? true}
   {:id :strong   :name "Strong"   :time-ms 500  :book? true}
   {:id :fierce   :name "Fierce"   :time-ms 4000 :book? true}])

(defn level
  "The level map for id, or nil."
  [id]
  (some #(when (= id (:id %)) %) levels))

(defn- book-reply
  "A legal book move for the request, or nil."
  [{:keys [pos moves-uci]}]
  (when moves-uci
    (when-let [m (some-> (book/book-move moves-uci (java.util.Random.)) p/parse-uci)]
      (when (e/legal? pos m) m))))

(defn choose-async
  "Choose the computer's move for request {:pos :history :moves-uci} at the
  level with id level-id. Calls callback with {:move move-map :book? bool} on a
  background thread, and returns a cancel function that stops the search and
  prevents a not-yet-delivered callback. Throws ex-info {:type :unknown-level}
  for an unknown level-id."
  [{:keys [pos history] :as request} level-id callback]
  (let [lv (or (level level-id)
               (throw (ex-info "Unknown level" {:type :unknown-level :level-id level-id})))
        cancelled (atom false)
        deliver! (fn [result] (when-not @cancelled (callback result)))
        book-move (when (:book? lv) (book-reply request))]
    (if book-move
      (do (doto (Thread. ^Runnable
                 (fn []
                   (try (deliver! {:move book-move :book? true})
                        (catch Throwable t (.printStackTrace t))))
                 "clechecs-book")
            (.setDaemon true)
            (.start))
          (fn [] (reset! cancelled true)))
      (let [opts (assoc (select-keys lv [:max-depth :time-ms :noise]) :history history)
            stop (e/search-async pos opts
                                 (fn [r] (deliver! {:move (:move r) :book? false})))]
        (fn [] (reset! cancelled true) (stop))))))
