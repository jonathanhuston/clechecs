(ns clechecs.demo
  "Renders the 3D board in a window, snapshots it to a PNG and exits.
  Run with `clojure -Srepro -M:dev -m clechecs.demo <scenario> <out.png>`.
  Scenarios: board, board-flipped, board-low, board-high, board-wide (1600 x 900),
  board-orbit (yaw 35)."
  (:require [clechecs.position :as position]
            [clechecs.ui.board3d :as board3d]
            [clechecs.ui.geometry :as geo])
  (:import (javafx.animation AnimationTimer)
           (javafx.application Platform)
           (javafx.scene Parent Scene)
           (javafx.scene.layout StackPane)
           (javafx.stage Stage)))

(defn- set-view! [c k v] (.set ^javafx.beans.property.DoubleProperty (k c) (double v)))

(def scenarios
  "scenario -> {:size [w h], :setup (fn [component])}; setup runs once the board is
  on screen and may swing the view."
  {"board" {:size [1180 860] :setup (fn [_])}
   "board-flipped" {:size [1180 860] :setup (fn [c] (board3d/set-flipped! c true))}
   "board-low" {:size [1180 860] :setup (fn [c] (set-view! c :pitch geo/min-pitch))}
   "board-high" {:size [1180 860] :setup (fn [c] (set-view! c :pitch geo/max-pitch))}
   "board-wide" {:size [1600 900] :setup (fn [_])}
   "board-orbit" {:size [1180 860] :setup (fn [c] (set-view! c :yaw 35.0))}})

(defn- after-frames!
  "Call f on the FX thread once `ready?` has held for n consecutive pulses."
  [n ready? f]
  (let [count (atom 0)]
    (.start (proxy [AnimationTimer] []
              (handle [_]
                (if (ready?) (swap! count inc) (reset! count 0))
                (when (>= @count n)
                  (.stop ^AnimationTimer this)
                  (f)))))))

(defn- quit! [status]
  (Platform/exit)
  (System/exit status))

(defn -main [scenario out]
  (let [{:keys [setup] [w h] :size} (or (scenarios scenario)
                                       (do (println "Unknown scenario" scenario "- one of" (keys scenarios)) (System/exit 2)))]
    (Platform/startup
     (fn []
       (try
         (let [c (board3d/create {:on-move (fn [_ _]) :targets (fn [_] #{})})
               stage (Stage.)]
           (board3d/set-position! c (:board position/start))
           (.setScene stage (Scene. ^Parent (StackPane. (into-array javafx.scene.Node [(board3d/node c)])) (double w) (double h)))
           (.setTitle stage "Cléchecs demo")
           (.show stage)
           (setup c)
           ;; wait for the view to settle (any swing finished) and a few frames to render
           (after-frames! 20 #(nil? @(:anim c))
                          (fn []
                            (try
                              (board3d/snapshot! c out)
                              (println "wrote" out)
                              (quit! 0)
                              (catch Throwable t (.printStackTrace t) (quit! 1))))))
         (catch Throwable t (.printStackTrace t) (quit! 1)))))))
