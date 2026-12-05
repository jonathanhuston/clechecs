;; Draws the Cléchecs icon: the white knight on a #0d0d0d rounded square.
;;   package/Clechecs.icns  for the Mac, on the macOS icon grid (1024 px canvas, 824 px square,
;;                          corner radius 185), built with sips and iconutil, so only on a Mac;
;;                          docs/screenshots/icon.png is made from the same drawing
;;   package/Clechecs.png   for Linux, 512 px, built anywhere. Linux docks give an icon no
;;                          margin of their own to fill, so the square takes more of the canvas
;; Run through `clojure -Srepro -T:build icon`, or directly with
;; `clojure -Srepro -M package/make-icon.clj`.
(require '[clechecs.ui.cutout :as cutout]
         '[clojure.java.io :as io])
(import '(java.awt Color RenderingHints)
        '(java.awt.geom RoundRectangle2D$Double)
        '(java.awt.image BufferedImage)
        '(javax.imageio ImageIO))

(System/setProperty "java.awt.headless" "true")

(def canvas 1024)
;; each layout: the side and corner radius of the square, and the knight's height, on the canvas
(def mac-layout {:square 824 :radius 185 :knight-height 650.0})
(def linux-layout {:square 960 :radius 216 :knight-height 757.0})

(defn render ^BufferedImage [{:keys [square radius knight-height]}]
  (let [img  (BufferedImage. canvas canvas BufferedImage/TYPE_INT_ARGB)
        g    (.createGraphics img)
        k    (cutout/display-image :wN)
        kh   (.getHeight k)
        kw   (.getWidth k)
        s    (/ knight-height kh)
        w    (* kw s)
        inset (/ (- canvas square) 2.0)]
    (.setRenderingHint g RenderingHints/KEY_ANTIALIASING RenderingHints/VALUE_ANTIALIAS_ON)
    (.setRenderingHint g RenderingHints/KEY_INTERPOLATION RenderingHints/VALUE_INTERPOLATION_BICUBIC)
    (.setRenderingHint g RenderingHints/KEY_RENDERING RenderingHints/VALUE_RENDER_QUALITY)
    (.setColor g (Color/decode "#0d0d0d"))
    (.fill g (RoundRectangle2D$Double. inset inset square square (* 2.0 radius) (* 2.0 radius)))
    ;; the knight, at its own aspect ratio, centred
    (.drawImage g k (int (/ (- canvas w) 2.0)) (int (/ (- canvas knight-height) 2.0))
                (int (Math/round w)) (int (Math/round knight-height)) nil)
    (.dispose g)
    img))

(defn halve
  "The image at half its size, each pixel the average of four."
  ^BufferedImage [^BufferedImage img]
  (let [n   (quot (.getWidth img) 2)
        out (BufferedImage. n n BufferedImage/TYPE_INT_ARGB)
        g   (.createGraphics out)]
    (.setRenderingHint g RenderingHints/KEY_INTERPOLATION RenderingHints/VALUE_INTERPOLATION_BILINEAR)
    (.drawImage g img 0 0 n n nil)
    (.dispose g)
    out))

(defn sh! [& args]
  (let [p (-> (ProcessBuilder. ^java.util.List (vec args)) (.inheritIO) (.start))]
    (when-not (zero? (.waitFor p))
      (throw (ex-info "command failed" {:cmd args})))))

(defn mac-icon! []
  (let [tmp  (io/file "target" "icon")
        set  (io/file tmp "Clechecs.iconset")
        big  (io/file tmp "icon-1024.png")]
    (.mkdirs set)
    (ImageIO/write (render mac-layout) "png" big)
    (doseq [n [16 32 128 256 512]
            [suffix px] [["" n] ["@2x" (* 2 n)]]]
      (let [out (io/file set (format "icon_%dx%d%s.png" n n suffix))]
        (if (= px 1024)
          (io/copy big out)
          (sh! "sips" "-z" (str px) (str px) (.getPath big) "--out" (.getPath out)))))
    (sh! "iconutil" "-c" "icns" (.getPath set) "-o" "package/Clechecs.icns")
    (.mkdirs (io/file "docs/screenshots"))
    (sh! "sips" "-z" "512" "512" (.getPath big) "--out" "docs/screenshots/icon.png")
    (println "wrote package/Clechecs.icns and docs/screenshots/icon.png")))

(ImageIO/write (halve (render linux-layout)) "png" (io/file "package/Clechecs.png"))
(println "wrote package/Clechecs.png")
(if (.startsWith (.toLowerCase (System/getProperty "os.name")) "mac")
  (mac-icon!)
  (println "not on a Mac: package/Clechecs.icns left as it is"))
