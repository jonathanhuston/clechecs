(ns clechecs.main
  "Starts Cléchecs. The JVM ends when the window closes.

  The 3D board is only drawn correctly by JavaFX's ES2 pipeline (see
  `clechecs.ui.board3d`). -main chooses it here, before any JavaFX class is
  loaded, unless the command line already set prism.order; that is why this
  namespace requires nothing that loads JavaFX and loads the window dynamically.
  The launchers pass -Dprism.order=es2 as well."
  (:gen-class))

(defn -main [& _]
  (when-not (System/getProperty "prism.order")
    (System/setProperty "prism.order" "es2"))
  ((requiring-resolve 'clechecs.ui.app/start!))
  nil)
