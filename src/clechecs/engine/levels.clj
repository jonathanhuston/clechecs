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

(defn- forced-move
  "The only legal move of pos, or nil when there are none or several."
  [pos]
  (let [ms (e/legal-moves pos)]
    (when (= 1 (count ms)) (first ms))))

(defn choose-async
  "Choose the computer's move for request {:pos :history :moves-uci} at the
  level with id level-id. Calls callback with {:move move-map :book? bool} on a
  background thread, and returns a cancel function that stops the search and
  prevents a not-yet-delivered callback. A position with one legal move is
  answered at once, without a search. If the search fails, the callback gets
  {:move nil :book? false :error throwable}. Throws ex-info
  {:type :unknown-level} for an unknown level-id."
  [{:keys [pos history] :as request} level-id callback]
  (let [lv (or (level level-id)
               (throw (ex-info "Unknown level" {:type :unknown-level :level-id level-id})))
        cancelled (atom false)
        deliver! (fn [result] (when-not @cancelled (callback result)))
        ;; a position the move generator cannot read fails in the search
        ;; below, which reports it through the callback
        forced (try (forced-move pos) (catch Throwable _ nil))
        book-move (when (and (nil? forced) (:book? lv)) (book-reply request))
        instant (cond forced {:move forced :book? false :thread "clechecs-forced"}
                      book-move {:move book-move :book? true :thread "clechecs-book"})]
    (if instant
      (do (doto (Thread. ^Runnable
                 (fn []
                   (try (deliver! (dissoc instant :thread))
                        (catch Throwable t (.printStackTrace t))))
                 ^String (:thread instant))
            (.setDaemon true)
            (.start))
          (fn [] (reset! cancelled true)))
      (let [opts (assoc (select-keys lv [:max-depth :time-ms :noise]) :history history)
            stop (e/search-async pos opts
                                 (fn [r] (deliver! (cond-> {:move (:move r) :book? false}
                                                     (:error r) (assoc :error (:error r))))))]
        (fn [] (reset! cancelled true) (stop))))))
