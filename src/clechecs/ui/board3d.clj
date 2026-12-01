(ns clechecs.ui.board3d
  "The 3D board: a self-contained JavaFX component (plain interop, no cljfx) that
  shows the pieces as standing die-cut slabs on a board in a SubScene, with an
  orbiting camera.

  Threading: every function in this namespace must be called on the JavaFX
  application thread, including `create`.

  Board space is the one in `clechecs.ui.geometry`: squares 1.0 wide in the XZ
  plane at y = 0, centred on the origin, up is negative y, file a..h along +x,
  rank 1..8 along +z. At yaw 0 the camera stands on White's side (negative z).

  Rendering pipeline: the JVM must run with -Dprism.order=es2 (the :dev and :test
  aliases set it). JavaFX 27's default Metal pipeline on macOS does not depth-test
  materials that have a diffuse map, so a slab further back is painted over one in
  front. This happens even with genuinely opaque (BYTE_RGB) textures, so the
  piece textures being opaque is not enough; see docs/risk-check.md, \"Rendering
  pipeline\". The ES2 (OpenGL) pipeline renders it correctly. Setting the property
  from code is unreliable: loading this namespace already initialises Prism's
  settings."
  (:require [clechecs.ui.cutout :as cutout]
            [clechecs.ui.geometry :as geo]
            [clojure.java.io :as io])
  (:import (java.awt.image BufferedImage)
           (javafx.animation Interpolator KeyFrame KeyValue Timeline)
           (javafx.beans.property DoubleProperty SimpleDoubleProperty)
           (javafx.beans.value ChangeListener)
           (javafx.event EventHandler)
           (javafx.scene AmbientLight Group Node PerspectiveCamera PointLight
                         SceneAntialiasing SnapshotParameters SubScene)
           (javafx.scene.image Image PixelFormat WritableImage)
           (javafx.scene.input MouseEvent ScrollEvent)
           (javafx.scene.layout Pane)
           (javafx.scene.paint Color PhongMaterial)
           (javafx.scene.shape Box CullFace MeshView TriangleMesh)
           (javafx.scene.transform Rotate Scale Translate)
           (javafx.util Duration)
           (javax.imageio ImageIO)))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- look

(def ^:private dark-square (Color/web "#0d0d0d"))
(def ^:private light-square (Color/web "#8c8c8c"))
(def ^:private scene-fill Color/BLACK)

(def ^:private face-colour
  "The colour each drawing's transparent pixels are flattened onto."
  {:white Color/WHITE :black Color/BLACK})

(def ^:private wall-colour
  "The slab's rim. Black pieces get a dark grey rather than near-black so the
  edge still reads against the dark squares and the black surround."
  {:white (Color/web "#f2f2f2") :black (Color/web "#3a3a3a")})

(def ^:private ambient-level 0.7)
(def ^:private point-level 0.5)
(def ^:private light-position
  "Point light in the camera's yaw frame (it orbits with the camera): above, in
  front and to the left, so the slabs' top and left rims catch it."
  [-3.0 -6.0 -9.0])

(def ^:private square-depth 0.08)
(def ^:private look-at
  "The point the camera aims at, in the camera's yaw frame: a little beyond the
  board's centre, which balances the frame between the near edge and the tops of
  the far rank's pieces. Yaw turns about the board's centre, so both sides see
  the same picture."
  [0.0 0.0 0.15])

(def ^:private lens
  "Long-lens factor. The view's distance (geometry/default-view, clamped to [9, 20])
  is a zoom-equivalent: the camera actually stands lens * distance from the orbit
  point, and the field of view is narrowed to match (see fit-field-of-view!). A
  far camera with a narrow lens sees every rank from nearly the same angle, so
  the near pieces are not looked down on much more steeply than the far ones."
  2.5)

(def ^:private fit-margin
  "Extra room around the board, as a factor on the extent it needs."
  1.08)

(def ^:private frame-points
  "[x y z] board points that must stay in view: the board's corners and the tops of
  the tallest pieces that could stand on the corner squares."
  (vec (for [sx [-1.0 1.0] sz [-1.0 1.0]
             p [[(* sx 4.0) 0.0 (* sz 4.0)] [(* sx 3.5) -1.05 (* sz 3.5)]]]
         p)))

(def ^:private blob-radius 0.38)
(def ^:private blob-opacity 0.55)
(def ^:private blob-lift
  "How far the shadow blob floats above the board, against depth fighting."
  0.004)

(def ^:private swing-ms 600.0)

;; ---------------------------------------------------------------- pieces

(defn- side [piece] (if (= \w (first (name piece))) :white :black))

(defn- flattened-texture
  "The drawing with every pixel composited over the face colour by its alpha, so
  the texture is fully opaque. Opaque pixels are left exactly as they are."
  ^Image [piece]
  (let [^BufferedImage img (cutout/piece-image piece)
        w (.getWidth img) h (.getHeight img)
        argb (.getRGB img 0 0 w h nil 0 w)
        ^Color bg (face-colour (side piece))
        br (Math/round (* 255.0 (.getRed bg)))
        bgg (Math/round (* 255.0 (.getGreen bg)))
        bb (Math/round (* 255.0 (.getBlue bg)))
        out (int-array (* w h))]
    (dotimes [i (* w h)]
      (let [p (aget argb i)
            a (bit-and 0xff (unsigned-bit-shift-right p 24))]
        (aset out i
              (if (== a 255)
                p
                (let [mix (fn ^long [^long c ^long b] (quot (+ (* c a) (* b (- 255 a)) 127) 255))
                      r (mix (bit-and 0xff (bit-shift-right p 16)) br)
                      g (mix (bit-and 0xff (bit-shift-right p 8)) bgg)
                      b (mix (bit-and 0xff p) bb)]
                  (unchecked-int (bit-or (bit-shift-left 0xff 24) (bit-shift-left r 16) (bit-shift-left g 8) b)))))))
    ;; Handed to JavaFX as an RGB PNG, so the texture has no alpha channel at all.
    (let [rgb (BufferedImage. w h BufferedImage/TYPE_INT_RGB)
          bytes (java.io.ByteArrayOutputStream.)]
      (.setRGB rgb 0 0 w h out 0 w)
      (ImageIO/write rgb "png" bytes)
      (Image. (java.io.ByteArrayInputStream. (.toByteArray bytes))))))

(defn- triangle-mesh ^TriangleMesh [{:keys [^floats points ^floats tex-coords ^ints faces]}]
  (doto (TriangleMesh.)
    (-> .getPoints (.setAll points))
    (-> .getTexCoords (.setAll tex-coords))
    (-> .getFaces (.setAll faces))))

(def ^:private piece-parts
  "(piece-parts :wN) -> {:face-mesh :face-material :wall-mesh :wall-material},
  built once per kind of piece and shared by every piece of that kind."
  (memoize
   (fn [piece]
     (let [^BufferedImage img (cutout/piece-image piece)
           {:keys [face wall]} (cutout/slab (cutout/outline img)
                                            {:width (.getWidth img) :height (.getHeight img)
                                             :scale (geo/piece-scale piece)
                                             :thickness geo/slab-thickness})
           wall-mesh (triangle-mesh wall)]
       ;; one smoothing group round the rim: soft shading along the outline
       (-> wall-mesh .getFaceSmoothingGroups (.setAll (int-array (quot (alength ^ints (:faces wall)) 6) 1)))
       {:face-mesh (triangle-mesh face)
        :face-material (doto (PhongMaterial. Color/WHITE)
                         (.setDiffuseMap (flattened-texture piece))
                         (.setSpecularColor (Color/gray 0.08)))
        :wall-mesh wall-mesh
        :wall-material (doto (PhongMaterial. (wall-colour (side piece)))
                         (.setSpecularColor (Color/gray 0.25)))}))))

(defn- piece-node
  "A slab standing with its base centred at the origin, facing -z."
  ^Node [piece]
  (let [{:keys [face-mesh face-material wall-mesh wall-material]} (piece-parts piece)]
    (Group. ^"[Ljavafx.scene.Node;"
            (into-array Node [(doto (MeshView. face-mesh) (.setMaterial face-material) (.setCullFace CullFace/BACK))
                              (doto (MeshView. wall-mesh) (.setMaterial wall-material) (.setCullFace CullFace/BACK))]))))

(def ^:private blob-material
  "A soft round shadow: black, its opacity falling smoothly to nothing at the rim."
  (delay
    (let [n 128 img (WritableImage. n n) pw (.getPixelWriter img)]
      (dotimes [y n]
        (dotimes [x n]
          (let [dx (- (/ (+ x 0.5) (/ n 2.0)) 1.0) dy (- (/ (+ y 0.5) (/ n 2.0)) 1.0)
                r (min 1.0 (Math/sqrt (+ (* dx dx) (* dy dy))))
                t (- 1.0 r)
                a (* blob-opacity t t (- 3.0 (* 2.0 t)))]
            (.setColor pw x y (Color/color 0.0 0.0 0.0 a)))))
      (doto (PhongMaterial. Color/WHITE)
        (.setDiffuseMap img)
        (.setSpecularColor Color/BLACK)))))

(def ^:private blob-mesh
  "A flat square in the XZ plane facing up (-y), side 2 * blob-radius."
  (delay
    (let [r (float blob-radius)]
      (triangle-mesh {:points (float-array [(- r) 0 (- r), r 0 (- r), r 0 r, (- r) 0 r])
                      :tex-coords (float-array [0 0, 1 0, 1 1, 0 1])
                      :faces (int-array [0 0 1 1 2 2, 0 0 2 2 3 3])}))))

(defn- blob-node ^Node [x z]
  (doto (MeshView. @blob-mesh)
    (.setMaterial @blob-material)
    (.setCullFace CullFace/NONE)
    (-> .getTransforms (.add (Translate. x (- blob-lift) z)))))

;; ---------------------------------------------------------------- board

(defn- board-node ^Node []
  (Group. ^java.util.Collection
          (vec (for [sq (range 64) :let [[x z] (geo/square-center sq)
                                    light? (odd? (+ (mod sq 8) (quot sq 8)))]]
            (doto (Box. 1.0 square-depth 1.0)
              (.setMaterial (doto (PhongMaterial. (if light? light-square dark-square))
                              (.setSpecularColor (Color/gray 0.05))))
              (.setTranslateX x)
              (.setTranslateY (/ square-depth 2.0))
              (.setTranslateZ z))))))

;; ---------------------------------------------------------------- camera

(defn- fit-field-of-view!
  "Set the vertical field of view so that frame-points fit the window at this yaw,
  pitch and aspect ratio, as seen from the default distance. Zooming changes only
  the distance, so scrolling still zooms; orbiting to a diagonal widens the view a
  little so the corners stay in frame."
  [^PerspectiveCamera camera yaw pitch w h]
  (when (and (pos? w) (pos? h))
    (let [aspect (/ (double w) (double h))
          d (* lens (double (:distance geo/default-view)))
          ya (Math/toRadians yaw) cy (Math/cos ya) sy (Math/sin ya)
          pa (Math/toRadians pitch) cp (Math/cos pa) sp (Math/sin pa)
          [lx ly lz] look-at
          need (fn [[x y z]]
                 ;; into the yaw frame, relative to the orbit point, then pitched
                 (let [x (double x) y (double y) z (double z)
                       xr (- (- (* cy x) (* sy z)) (double lx))
                       yr (- y (double ly))
                       zr (- (+ (* sy x) (* cy z)) (double lz))
                       yc (- (* cp yr) (* sp zr))
                       depth (+ (* sp yr) (* cp zr) d)]
                   (max (Math/abs (/ yc depth)) (/ (Math/abs (/ xr depth)) aspect))))
          t (* fit-margin (double (reduce max (map need frame-points))))]
      (.setFieldOfView camera (Math/toDegrees (* 2.0 (Math/atan t)))))))

(defn- shortest-target
  "The angle equivalent to `to` (mod 360) nearest to `from`."
  ^double [^double from ^double to]
  (let [d (- (mod (+ (- to from) 180.0) 360.0) 180.0)]
    (+ from d)))

(defn- stop-animation! [{:keys [anim]}]
  (when-let [^Timeline t @anim] (.stop t))
  (reset! anim nil))

(defn- animate-view!
  "Swing yaw (the short way round), and optionally pitch and distance, over swing-ms."
  [{:keys [anim ^DoubleProperty yaw ^DoubleProperty pitch ^DoubleProperty distance] :as c}
   {to-yaw :yaw to-pitch :pitch to-distance :distance}]
  (stop-animation! c)
  (let [kv (fn [^DoubleProperty p v] (KeyValue. p (double v) Interpolator/EASE_BOTH))
        values (cond-> [(kv yaw (shortest-target (.get yaw) (double to-yaw)))]
                 to-pitch (conj (kv pitch to-pitch))
                 to-distance (conj (kv distance to-distance)))
        t (Timeline. ^"[Ljavafx.animation.KeyFrame;"
                     (into-array KeyFrame [(KeyFrame. (Duration/millis swing-ms) nil nil
                                                      ^"[Ljavafx.animation.KeyValue;" (into-array KeyValue values))]))]
    (.setOnFinished t (reify EventHandler (handle [_ _] (compare-and-set! anim t nil))))
    (reset! anim t)
    (.play t)))

(defn- install-mouse!
  "Drag to orbit (horizontal: yaw, vertical: pitch within the clamp), scroll to zoom."
  [{:keys [^SubScene subscene ^DoubleProperty yaw ^DoubleProperty pitch ^DoubleProperty distance] :as c}]
  (let [press (atom nil)]
    (.setOnMousePressed subscene
                        (reify EventHandler
                          (handle [_ e]
                            (let [^MouseEvent e e]
                              (stop-animation! c)
                              (reset! press [(.getSceneX e) (.getSceneY e) (.get yaw) (.get pitch)])))))
    (.setOnMouseDragged subscene
                        (reify EventHandler
                          (handle [_ e]
                            (let [^MouseEvent e e]
                              (when-let [[x0 y0 yaw0 pitch0] @press]
                                (.set yaw (+ (double yaw0) (* 0.4 (- (.getSceneX e) (double x0)))))
                                (.set pitch (geo/clamp-pitch (+ (double pitch0) (* 0.25 (- (.getSceneY e) (double y0)))))))))))
    (.setOnMouseReleased subscene (reify EventHandler (handle [_ _] (reset! press nil))))
    (.setOnScroll subscene
                  (reify EventHandler
                    (handle [_ e]
                      (let [^ScrollEvent e e]
                        (.set distance (geo/clamp-distance (* (.get distance) (Math/exp (* -0.003 (.getDeltaY e))))))))))))

;; ---------------------------------------------------------------- component

(defn create
  "A new 3D board, empty until set-position! is called. opts:
  :on-move (fn [from to]) and :targets (fn [from] -> #{sq}), used by piece
  interaction (not yet wired in this version)."
  [opts]
  (let [{dyaw :yaw dpitch :pitch ddist :distance} geo/default-view
        yaw (SimpleDoubleProperty. (double dyaw))
        pitch (SimpleDoubleProperty. (double dpitch))
        distance (SimpleDoubleProperty. (double ddist))
        yaw-rotate (Rotate. 0.0 Rotate/Y_AXIS)
        pitch-rotate (Rotate. 0.0 Rotate/X_AXIS)
        dolly (Translate.)
        [lx ly lz] look-at
        camera (doto (PerspectiveCamera. true)
                 (.setNearClip 0.5)
                 (.setFarClip 200.0)
                 (-> .getTransforms (.setAll ^"[Ljavafx.scene.transform.Transform;"
                                             (into-array javafx.scene.transform.Transform
                                                         [yaw-rotate (Translate. lx ly lz) pitch-rotate dolly]))))
        [px py pz] light-position
        point (doto (PointLight. (Color/gray point-level))
                (-> .getTransforms (.setAll ^"[Ljavafx.scene.transform.Transform;"
                                            (into-array javafx.scene.transform.Transform
                                                        [yaw-rotate (Translate. px py pz)]))))
        pieces (Group.)
        blobs (Group.)
        ;; blobs before the pieces, so a translucent blob can never be painted over a
        ;; piece; a piece behind a blob never overlaps it on screen (it rises above
        ;; its own base, and blobs stay inside their squares)
        root (Group. ^"[Ljavafx.scene.Node;"
                     (into-array Node [(AmbientLight. (Color/gray ambient-level)) point
                                       (board-node) blobs pieces camera]))
        subscene (doto (SubScene. root 1180.0 860.0 true SceneAntialiasing/BALANCED)
                   (.setFill scene-fill)
                   (.setCamera camera)
                   (.setManaged false))
        pane (doto (Pane. ^"[Ljavafx.scene.Node;" (into-array Node [subscene]))
               (.setMinSize 0.0 0.0)
               (.setPrefSize 1180.0 860.0)
               (.setStyle "-fx-background-color: black;"))
        c {:opts opts :pane pane :subscene subscene :camera camera
           :pieces pieces :blobs blobs :yaw-rotate yaw-rotate
           :yaw yaw :pitch pitch :distance distance
           :flipped (atom false) :anim (atom nil)}]
    (.bind (.angleProperty yaw-rotate) yaw)
    (.bind (.angleProperty pitch-rotate) (.negate pitch))   ; negative X rotation looks down
    (.bind (.zProperty dolly) (.multiply distance (double (- lens))))
    (.bind (.widthProperty subscene) (.widthProperty pane))
    (.bind (.heightProperty subscene) (.heightProperty pane))
    (let [refit (reify ChangeListener
                  (changed [_ _ _ _] (fit-field-of-view! camera (.get yaw) (.get pitch) (.getWidth subscene) (.getHeight subscene))))]
      (.addListener (.widthProperty subscene) refit)
      (.addListener (.heightProperty subscene) refit)
      (.addListener yaw refit)
      (.addListener pitch refit))
    (fit-field-of-view! camera (.get yaw) (.get pitch) 1180.0 860.0)
    (install-mouse! c)
    c))

(defn node
  "The board's JavaFX node: a Pane that fills its layout cell; the 3D view resizes with it."
  ^Node [c]
  (:pane c))

(defn set-position!
  "Show the pieces of `board`: a 64-vector, a1 = 0 ... h8 = 63, each nil or a piece
  keyword such as :wP."
  [{:keys [^Group pieces ^Group blobs yaw-rotate]} board]
  (let [placed (keep-indexed (fn [sq piece] (when piece [sq piece])) board)]
    (.setAll (.getChildren pieces)
             ^java.util.Collection
             (vec (for [[sq piece] placed :let [[x z] (geo/square-center sq)]]
               (doto (piece-node piece)
                 ;; stand on the square, turned to face the camera's yaw
                 (-> .getTransforms (.setAll ^"[Ljavafx.scene.transform.Transform;"
                                             (into-array javafx.scene.transform.Transform
                                                         [(Translate. x 0.0 z) yaw-rotate])))))))
    (.setAll (.getChildren blobs)
             ^java.util.Collection
             (mapv (fn [[sq _]] (let [[x z] (geo/square-center sq)] (blob-node x z))) placed))))

(defn set-flipped!
  "Swing the camera to Black's side (true, yaw 180) or White's (false, yaw 0) over
  600 ms, the shorter way round."
  [c flipped?]
  (reset! (:flipped c) (boolean flipped?))
  (animate-view! c {:yaw (if flipped? 180.0 0.0)}))

(defn reset-view!
  "Back to the default pitch and distance, with the yaw of the current flipped state."
  [c]
  (animate-view! c {:yaw (if @(:flipped c) 180.0 0.0)
                    :pitch (:pitch geo/default-view)
                    :distance (:distance geo/default-view)}))

(defn snapshot!
  "Write the current rendering to `file` as a PNG, at the window's output scale
  (2x on a Retina display), i.e. the pixels the screen shows."
  [{:keys [^SubScene subscene]} file]
  (let [window (some-> subscene .getScene .getWindow)
        s (if window (.getOutputScaleX window) 1.0)
        params (doto (SnapshotParameters.)
                 (.setTransform (Scale. s s)))
        ^WritableImage img (.snapshot subscene params nil)
        w (int (.getWidth img)) h (int (.getHeight img))
        px (int-array (* w h))
        _ (.getPixels (.getPixelReader img) 0 0 w h (PixelFormat/getIntArgbInstance) px 0 w)
        out (BufferedImage. w h BufferedImage/TYPE_INT_ARGB)]
    (.setRGB out 0 0 w h px 0 w)
    (io/make-parents (io/file file))
    (ImageIO/write out "png" (io/file file))))
