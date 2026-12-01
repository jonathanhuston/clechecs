(ns clechecs.main
  "Starts Cléchecs. The JVM ends when the window closes."
  (:require [clechecs.ui.app :as app])
  (:gen-class))

(defn -main [& _]
  (app/start!)
  nil)
