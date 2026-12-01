(ns clechecs.demo
  "Renders the 3D board in a window, snapshots it to a PNG and exits.
  Run with `clojure -Srepro -M:dev -m clechecs.demo <scenario> <out.png>`.
  Scenarios: board, board-flipped, board-low, board-high."
  (:require [clechecs.position :as position]
            [clechecs.ui.board3d :as board3d]
            [clechecs.ui.geometry :as geo])
  (:import (javafx.animation AnimationTimer)
           (javafx.application Platform)
           (javafx.scene Parent Scene)
           (javafx.scene.layout StackPane)
           (javafx.stage Stage)))

(def scenarios
  "scenario -> (fn [component]) run once the board is on screen; it may swing the view."
  {"board" (fn [_])
   "board-flipped" (fn [c] (board3d/set-flipped! c true))
   "board-low" (fn [c] (.set ^javafx.beans.property.DoubleProperty (:pitch c) geo/min-pitch))
   "board-high" (fn [c] (.set ^javafx.beans.property.DoubleProperty (:pitch c) geo/max-pitch))})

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
  (let [setup (or (scenarios scenario)
                  (do (println "Unknown scenario" scenario "- one of" (keys scenarios)) (System/exit 2)))]
    (Platform/startup
     (fn []
       (try
         (let [c (board3d/create {:on-move (fn [_ _]) :targets (fn [_] #{})})
               stage (Stage.)]
           (board3d/set-position! c (:board position/start))
           (.setScene stage (Scene. ^Parent (StackPane. (into-array javafx.scene.Node [(board3d/node c)])) 1180.0 860.0))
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
