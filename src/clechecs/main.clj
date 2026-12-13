(ns clechecs.main
  "Starts Cléchecs. The JVM ends when the window closes.

  The 3D board is only drawn correctly by JavaFX's ES2 pipeline (see
  `clechecs.ui.board3d`). -main chooses it here, before any JavaFX class is
  loaded, unless the command line already set prism.order; that is why this
  namespace requires nothing that loads JavaFX and loads the window dynamically.
  The launchers pass -Dprism.order=es2 as well.

  On Linux, ES2 only starts on a graphics card whose driver names a vendor on
  JavaFX's list (AMD, Intel, Nvidia, nouveau, X.Org). Mesa's driver for Apple
  silicon calls its vendor \"Mesa\", and JavaFX then finds no pipeline at all,
  though the driver draws the board correctly. -main therefore sets
  prism.forceGPU on Linux, which skips that check, unless the command line
  already set it."
  (:gen-class))

(defn -main [& _]
  (when-not (System/getProperty "prism.order")
    (System/setProperty "prism.order" "es2"))
  (when (and (.startsWith (.toLowerCase (System/getProperty "os.name" "")) "linux")
             (not (System/getProperty "prism.forceGPU")))
    (System/setProperty "prism.forceGPU" "true"))
  ((requiring-resolve 'clechecs.ui.app/start!))
  nil)
