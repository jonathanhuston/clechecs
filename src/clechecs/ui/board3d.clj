(ns clechecs.ui.board3d
  "The 3D board: a self-contained JavaFX component (plain interop, no cljfx) that
  shows the pieces as standing die-cut slabs on a board in a SubScene, with an
  orbiting camera, and lets the user move them.

  Threading: every function in this namespace must be called on the JavaFX
  application thread, including `create`, and every callback it makes (on-move,
  on-touch, targets, on-finished) is made on that thread.

  Board space is the one in `clechecs.ui.geometry`: squares 1.0 wide in the XZ
  plane at y = 0, centred on the origin, up is negative y, file a..h along +x,
  rank 1..8 along +z. At yaw 0 the camera stands on White's side (negative z).
  The maths (camera rays, picking, motion paths, toppling) lives in geometry;
  this namespace only wires it to JavaFX.

  The component knows no chess. It is told which squares a pressed piece may go
  to (`:targets`), reports what the user tried (`:on-move`), and moves pieces
  only when told (animate-move!, snap-back!, set-position!, topple-kings!).
  With set-show-targets! off the targets still decide what may be picked up and
  where it may go, but are never marked; a piece selected by a click is raised
  a little instead, so it reads as in hand.
  It reports each time the user takes hold of a piece (`:on-touch`), and can be
  told to keep one piece as the selection (lock-selection!), for Touch-Move.
  A press on a target of the selected piece is a move at once while targets are
  marked and nothing is locked; with targets not marked or a selection locked it
  is decided at release: released where it was pressed it is the move, dragged
  more than 4 px it orbits the camera instead and the selection stays.

  Rendering pipeline: the JVM must run with -Dprism.order=es2 (the :dev, :test
  and :run aliases and the packaged app pass it, and `clechecs.main` sets it
  before any JavaFX class loads). JavaFX 27's default Metal pipeline on macOS does not depth-test
  materials that have a diffuse map, so a slab further back is painted over one in
  front. This happens even with genuinely opaque (BYTE_RGB) textures, so the
  piece textures being opaque is not enough; see docs/risk-check.md, \"Rendering
  pipeline\". The ES2 (OpenGL) pipeline renders it correctly. Setting the property
  from code once this namespace is loaded is too late: loading it already
  initialises Prism's settings."
  (:require [clechecs.ui.cutout :as cutout]
            [clechecs.ui.geometry :as geo]
            [clojure.java.io :as io])
  (:import (java.awt BasicStroke RenderingHints)
           (java.awt.geom Ellipse2D$Double Rectangle2D$Double)
           (java.awt.image BufferedImage)
           (javafx.animation Interpolator KeyFrame KeyValue Timeline)
           (javafx.application Platform)
           (javafx.beans.property DoubleProperty SimpleDoubleProperty)
           (javafx.beans.value ChangeListener)
           (javafx.event EventHandler)
           (javafx.geometry Point2D)
           (javafx.scene AmbientLight Group Node PerspectiveCamera PointLight
                         SceneAntialiasing SnapshotParameters SubScene)
           (javafx.scene.image Image PixelFormat WritableImage)
           (javafx.scene.input MouseButton MouseEvent ScrollEvent)
           (javafx.scene.layout Pane)
           (javafx.scene.paint Color PhongMaterial)
           (javafx.scene.shape CullFace MeshView TriangleMesh Box)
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
(def ^:private mark-lift
  "How far the square markings float above the board: under the blobs and pieces."
  0.002)

(def ^:private swing-ms 600.0)

;; motion
(def ^:private drag-threshold-px 4.0)
(def ^:private lift
  "How high a picked-up piece floats above the board."
  0.35)
(def ^:private slide-ms 220.0)
(def ^:private slide-arc
  "The hop of a piece moved from rest (a click or the computer's move), so it does
  not slide through the pieces it passes."
  0.2)
(def ^:private rook-arc
  "The castling rook's hop: high enough to clear the king it passes."
  1.2)
(def ^:private capture-ms 200.0)
(def ^:private capture-rise 0.5)
(def ^:private snap-back-ms 150.0)
(def ^:private raise
  "How high a piece selected by a click stands while targets are not shown."
  0.12)
(def ^:private raise-ms 100.0)
(def ^:private topple-ms 600.0)

;; ---------------------------------------------------------------- pieces

(defn- side [piece] (if (= \w (first (name piece))) :white :black))

(defn- flattened-texture
  "The drawing with every pixel composited over the face colour by its alpha, so
  the texture is fully opaque. Opaque pixels are left exactly as they are."
  ^Image [piece]
  (let [^BufferedImage img (cutout/display-image piece)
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
  "(piece-parts :wN) -> {:face-mesh :face-material :wall-mesh :wall-material
  :outline :height}, built once per kind of piece and shared by every piece of
  that kind. :outline is the slab's shape in its own plane in board units (base
  at y = 0, up negative), for picking; :height is the slab's height."
  (memoize
   (fn [piece]
     (let [^BufferedImage img (cutout/piece-image piece)
           w (.getWidth img) h (.getHeight img) s (geo/piece-scale piece)
           outline (cutout/piece-outline piece)
           {:keys [face wall]} (cutout/slab outline {:width w :height h :scale s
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
                         (.setSpecularColor (Color/gray 0.25)))
        :outline (mapv (fn [[px py]] [(* (- (double px) (/ w 2.0)) s) (* (- (double py) h) s)]) outline)
        :height (* h s)}))))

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

(defn- flat-quad
  "A flat square in the XZ plane facing up (-y), side 2r, centred on the origin."
  ^TriangleMesh [r]
  (let [r (float r)]
    (triangle-mesh {:points (float-array [(- r) 0 (- r), r 0 (- r), r 0 r, (- r) 0 r])
                    :tex-coords (float-array [0 0, 1 0, 1 1, 0 1])
                    :faces (int-array [0 0 1 1 2 2, 0 0 2 2 3 3])})))

(def ^:private blob-mesh (delay (flat-quad blob-radius)))

;; A piece on the board is an entry: its JavaFX nodes and the transforms that pose
;; them, kept for the life of the component and reused across set-position!.
;; Node transforms: [pos yaw-rotate twist slide tip]; pos is where the base centre
;; is (y = 0 on the board, negative when lifted); twist, slide and tip topple it.

(defn- new-entry [{:keys [^Group pieces ^Group blobs yaw-rotate]}]
  (let [pos (Translate.)
        twist (Rotate. 0.0 Rotate/Y_AXIS)
        slide (Translate.)
        tip (Rotate. 0.0 0.0 0.0 (/ geo/slab-thickness 2.0) Rotate/X_AXIS)
        face (doto (MeshView.) (.setCullFace CullFace/BACK))
        wall (doto (MeshView.) (.setCullFace CullFace/BACK))
        node (Group. ^"[Ljavafx.scene.Node;" (into-array Node [face wall]))
        blob-pos (Translate.)
        blob (doto (MeshView. @blob-mesh) (.setCullFace CullFace/NONE))]
    (-> node .getTransforms (.setAll ^"[Ljavafx.scene.transform.Transform;"
                                     (into-array javafx.scene.transform.Transform [pos yaw-rotate twist slide tip])))
    (-> blob .getTransforms (.setAll ^"[Ljavafx.scene.transform.Transform;"
                                     (into-array javafx.scene.transform.Transform [blob-pos])))
    (.add (.getChildren pieces) node)
    (.add (.getChildren blobs) blob)
    {:node node :face face :wall wall :pos pos :twist twist :slide slide :tip tip :blob blob :blob-pos blob-pos}))

(defn- dress!
  "Make the entry show `piece`, upright, opaque and visible."
  [{:keys [^Node node ^MeshView face ^MeshView wall ^MeshView blob ^Rotate twist ^Translate slide ^Rotate tip]} piece]
  (let [{:keys [face-mesh face-material wall-mesh wall-material]} (piece-parts piece)]
    (doto face (.setMesh face-mesh) (.setMaterial face-material))
    (doto wall (.setMesh wall-mesh) (.setMaterial wall-material))
    (.setMaterial blob @blob-material)
    (.setAngle twist 0.0)
    (.setZ slide 0.0)
    (.setAngle tip 0.0)
    (.setVisible node true)
    (.setVisible blob true)))

(defn- hide! [{:keys [^Node node ^Node blob]}]
  (.setVisible node false)
  (.setVisible blob false))

(defn- position-of [{:keys [^Translate pos]}] [(.getX pos) (.getY pos) (.getZ pos)])
(defn- blob-position-of [{:keys [^Translate blob-pos]}] [(.getX blob-pos) 0.0 (.getZ blob-pos)])

(defn- place-blob! [{:keys [^Translate blob-pos ^Node blob]} x z]
  (doto blob-pos (.setX (double x)) (.setY (- blob-lift)) (.setZ (double z))))

(defn- place!
  "Put the entry's base at [x y z], its shadow on the board below."
  [{:keys [^Translate pos] :as e} [x y z]]
  (doto pos (.setX (double x)) (.setY (double y)) (.setZ (double z)))
  (place-blob! e x z))

(defn- home [sq] (let [[x z] (geo/square-center sq)] [x 0.0 z]))

(defn- fade!
  "Show the entry at opacity a, through materials of its own (the shared ones are
  restored by dress!)."
  [{:keys [^MeshView face ^MeshView wall ^MeshView blob]} piece a]
  (let [a (-> (double a) (max 0.0) (min 1.0))
        {:keys [^PhongMaterial face-material ^PhongMaterial wall-material]} (piece-parts piece)
        own (fn ^PhongMaterial [^MeshView v ^PhongMaterial shared]
              (let [m (.getMaterial v)]
                (if (identical? m shared)
                  (let [copy (doto (PhongMaterial.)
                               (.setDiffuseMap (.getDiffuseMap shared))
                               (.setSpecularColor (.getSpecularColor shared)))]
                    (.setMaterial v copy)
                    copy)
                  m)))
        tint (fn [^Color c] (Color/color (.getRed c) (.getGreen c) (.getBlue c) a))]
    (let [^PhongMaterial f (own face face-material)
          ^PhongMaterial w (own wall wall-material)
          ^PhongMaterial b (own blob @blob-material)]
      (.setDiffuseColor f (tint (.getDiffuseColor face-material)))
      (.setDiffuseColor w (tint (.getDiffuseColor wall-material)))
      (.setDiffuseColor b (tint Color/WHITE)))))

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

;; ---------------------------------------------------------------- square markings

;; Each square has one flat quad, its texture drawn for the set of markings on it:
;;   :target   a soft dot (a legal target that is empty)
;;   :capture  an inset ring (a legal target with a piece on it)
;;   :last     a soft tint over the whole square (both squares of the last move):
;;             it lightens a dark square and, as :last-light, darkens a light one
;;   :hint     a dashed light outline (both squares of the hint)
;;   :check    a solid muted-red outline (the king's square) - the one accent colour

(def ^:private mark-px 256)

(defn- awt-colour ^java.awt.Color [r g b a]
  (java.awt.Color. (int r) (int g) (int b) (int (Math/round (* 255.0 (double a))))))

(def ^:private mark-material
  (memoize
   (fn [kinds]
     (let [n mark-px
           img (BufferedImage. n n BufferedImage/TYPE_INT_ARGB)
           g (.createGraphics img)
           frac (fn [f] (* (double f) n))]
       (.setRenderingHint g RenderingHints/KEY_ANTIALIASING RenderingHints/VALUE_ANTIALIAS_ON)
       (.setRenderingHint g RenderingHints/KEY_STROKE_CONTROL RenderingHints/VALUE_STROKE_PURE)
       (when (kinds :last)
         (.setColor g (awt-colour 255 255 255 0.24))
         (.fill g (Rectangle2D$Double. 0.0 0.0 n n)))
       (when (kinds :last-light)
         (.setColor g (awt-colour 0 0 0 0.34))
         (.fill g (Rectangle2D$Double. 0.0 0.0 n n)))
       (when (kinds :check)
         (let [w (frac 0.07) i (+ (frac 0.03) (/ w 2.0))]
           (.setColor g (awt-colour 200 70 60 0.25))
           (.fill g (Rectangle2D$Double. 0.0 0.0 n n))
           (.setStroke g (BasicStroke. (float w)))
           (.setColor g (awt-colour 205 72 60 0.95))
           (.draw g (Rectangle2D$Double. i i (- n i i) (- n i i)))))
       (when (kinds :hint)
         (let [w (frac 0.04) i (+ (frac 0.05) (/ w 2.0)) len (- n i i)
               dash (float (/ len 7.0))]
           (.setStroke g (BasicStroke. (float w) BasicStroke/CAP_BUTT BasicStroke/JOIN_MITER 10.0
                                       (float-array [(* 0.6 dash) (* 0.4 dash)]) (float (* 0.3 dash))))
           (.setColor g (awt-colour 255 255 255 0.9))
           (.draw g (Rectangle2D$Double. i i len len))))
       (when (kinds :target)
         (let [r (frac 0.13)]
           (.setColor g (awt-colour 255 255 255 0.6))
           (.fill g (Ellipse2D$Double. (- (/ n 2.0) r) (- (/ n 2.0) r) (* 2 r) (* 2 r)))))
       (when (kinds :capture)
         (let [w (frac 0.055) r (- (frac 0.47) (/ w 2.0))]
           (.setStroke g (BasicStroke. (float w)))
           (.setColor g (awt-colour 255 255 255 0.6))
           (.draw g (Ellipse2D$Double. (- (/ n 2.0) r) (- (/ n 2.0) r) (* 2 r) (* 2 r)))))
       (.dispose g)
       (let [^ints px (.getRGB img 0 0 n n nil 0 n)
             tex (WritableImage. n n)]
         (.setPixels (.getPixelWriter tex) 0 0 (int n) (int n) (PixelFormat/getIntArgbInstance) px 0 (int n))
         (doto (PhongMaterial. Color/WHITE)
           (.setDiffuseMap tex)
           (.setSpecularColor Color/BLACK)))))))

(defn- marks-node
  "The 64 marking quads, hidden until something marks their square."
  [^Group marks]
  (let [mesh (flat-quad 0.5)
        views (vec (for [sq (range 64) :let [[x z] (geo/square-center sq)]]
                     (doto (MeshView. mesh)
                       (.setCullFace CullFace/NONE)
                       (.setVisible false)
                       (.setTranslateX x)
                       (.setTranslateY (- mark-lift))
                       (.setTranslateZ z))))]
    (.setAll (.getChildren marks) ^java.util.Collection views)
    views))

(declare sync-raise!)

(defn- refresh-marks!
  "Draw the highlights and, when they are shown, the legal targets of the
  selected piece; then raise or lower pieces to match the selection."
  [{:keys [mark-views state] :as c}]
  (let [{:keys [highlights show-targets? entries]} @state
        targets (when show-targets? (:targets @state))
        {:keys [last-move check hint]} highlights
        add (fn [m sq k] (if sq (update m sq (fnil conj #{}) k) m))
        kinds (as-> {} m
                (reduce #(add %1 %2 (if (odd? (+ (mod %2 8) (quot %2 8))) :last-light :last)) m last-move)
                (reduce #(add %1 %2 :hint) m hint)
                (add m check :check)
                (reduce #(add %1 %2 (if (entries %2) :capture :target)) m targets))]
    (dotimes [sq 64]
      (let [^MeshView v (nth mark-views sq)]
        (if-let [k (kinds sq)]
          (doto v (.setMaterial (mark-material k)) (.setVisible true))
          (.setVisible v false))))
    (sync-raise! c)))

;; ---------------------------------------------------------------- timelines

(defn- run-timeline!
  "Play a timeline of `ms` milliseconds that calls (frame! fraction) every pulse
  with fraction going linearly from 0 to 1, then (done!)."
  ^Timeline [ms frame! done!]
  (let [p (SimpleDoubleProperty. 0.0)
        t (Timeline. ^"[Ljavafx.animation.KeyFrame;"
                     (into-array KeyFrame [(KeyFrame. (Duration/millis ms) nil nil
                                                      ^"[Ljavafx.animation.KeyValue;"
                                                      (into-array KeyValue [(KeyValue. p 1.0 Interpolator/LINEAR)]))]))]
    (.addListener p (reify ChangeListener (changed [_ _ _ v] (frame! (double v)))))
    (.setOnFinished t (reify EventHandler (handle [_ _] (done!))))
    (.play t)
    t))

;; ---------------------------------------------------------------- camera

(defn- fit-field-of-view!
  "Set the vertical field of view so that frame-points fit the window at this yaw,
  pitch and aspect ratio, as seen from the default distance. Zooming changes only
  the distance, so scrolling still zooms; orbiting to a diagonal widens the view a
  little so the corners stay in frame."
  [^PerspectiveCamera camera yaw pitch w h]
  (when (and (pos? w) (pos? h))
    (.setFieldOfView camera (geo/fov-to-fit {:points frame-points :look-at look-at :yaw yaw :pitch pitch
                                             :camera-distance (* lens (double (:distance geo/default-view)))
                                             :aspect (/ (double w) (double h)) :margin fit-margin}))))

(defn- stop-view-animation! [{:keys [anim]}]
  (when-let [^Timeline t @anim] (.stop t))
  (reset! anim nil))

(defn- normalize-yaw! [{:keys [^DoubleProperty yaw]}]
  (.set yaw (geo/normalize-angle (.get yaw))))

(defn- animate-view!
  "Swing yaw (the short way round), and optionally pitch and distance, over swing-ms."
  [{:keys [anim ^DoubleProperty yaw ^DoubleProperty pitch ^DoubleProperty distance] :as c}
   {to-yaw :yaw to-pitch :pitch to-distance :distance}]
  (stop-view-animation! c)
  (let [kv (fn [^DoubleProperty p v] (KeyValue. p (double v) Interpolator/EASE_BOTH))
        values (cond-> [(kv yaw (geo/swing-target (.get yaw) to-yaw))]
                 to-pitch (conj (kv pitch to-pitch))
                 to-distance (conj (kv distance to-distance)))
        t (Timeline. ^"[Ljavafx.animation.KeyFrame;"
                     (into-array KeyFrame [(KeyFrame. (Duration/millis swing-ms) nil nil
                                                      ^"[Ljavafx.animation.KeyValue;" (into-array KeyValue values))]))]
    (.setOnFinished t (reify EventHandler (handle [_ _] (when (compare-and-set! anim t nil) (normalize-yaw! c)))))
    (reset! anim t)
    (.play t)))

(defn- view-pose [{:keys [^DoubleProperty yaw ^DoubleProperty pitch ^DoubleProperty distance]}]
  (geo/camera-pose {:yaw (.get yaw) :pitch (.get pitch) :look-at look-at
                    :camera-distance (* lens (.get distance))}))

(defn- ray-at
  "The camera ray through node-local pixel (x, y)."
  [{:keys [^SubScene subscene ^PerspectiveCamera camera] :as c} x y]
  (geo/pixel-ray (view-pose c) (.getFieldOfView camera) (.getWidth subscene) (.getHeight subscene) x y))

(defn- square-at
  "The square under node-local pixel (x, y), or nil."
  [{:keys [^SubScene subscene ^PerspectiveCamera camera] :as c} x y]
  (geo/pointer-square (view-pose c) (.getFieldOfView camera) (.getWidth subscene) (.getHeight subscene) x y))

;; ---------------------------------------------------------------- component state

;; (:state c) holds:
;;   :entries     {sq entry} for the pieces on the board, each entry also carrying :piece
;;   :spare       entries not in use (hidden), kept for reuse
;;   :input       the sides whose pieces may be picked up
;;   :selected    the square of the selected (or dragged) piece, or nil
;;   :targets     its legal targets
;;   :lock        {:sq :targets} of the piece locked as the selection (lock-selection!), or nil
;;   :show-targets? whether targets are marked (else a clicked selection is raised)
;;   :raised      the square of the piece raised as the selection, or nil
;;   :highlights  as last given to set-highlights!
;;   :press       the pointer press in progress: {:mode :piece|:target|:orbit|:none ...};
;;                :target is a press on a target decided at release (a move, or an orbit)
;;   :held        the square of a dragged (or raised) piece left where it was let go, awaiting the shell
;;   :move        the running animate-move!: {:timeline :finish}
;;   :glides      {sq timeline} for pieces gliding home
;;   :topples     {sq timeline} for kings toppling or toppled; :toppled the squares of fallen kings

(defn- entry-at [c sq] (get-in @(:state c) [:entries sq]))

(defn- stop-glide! [c sq]
  (when-let [^Timeline t (get-in @(:state c) [:glides sq])]
    (.stop t)
    (swap! (:state c) update :glides dissoc sq)))

(defn- glide-home!
  "Glide the piece on `sq` back onto its square over snap-back-ms."
  [c sq]
  (when-let [e (entry-at c sq)]
    (stop-glide! c sq)
    (let [start (position-of e) blob-start (blob-position-of e) end (home sq)]
      (when (not= start end)
        (let [t (run-timeline! snap-back-ms
                               (fn [f]
                                 (let [[x y z] (geo/move-point start end 0.0 f)
                                       [bx _ bz] (geo/move-point blob-start end 0.0 f)]
                                   (place! e [x y z])
                                   (place-blob! e bx bz)))
                               (fn [] (swap! (:state c) update :glides dissoc sq)))]
          (swap! (:state c) assoc-in [:glides sq] t))))))

(defn- ease-height!
  "Ease the piece on `sq` over raise-ms to height y (0 on the board) exactly
  above its own square, from wherever it is (a glide home it interrupts is
  finished on the way); its shadow eases from where it is to the square too."
  [c sq y]
  (when-let [e (entry-at c sq)]
    (stop-glide! c sq)
    (let [[x0 y0 z0] (position-of e)
          [bx0 _ bz0] (blob-position-of e)
          [hx _ hz] (home sq)
          to [hx (double y) hz]]
      (when (not= [x0 y0 z0] to)
        (let [t (run-timeline! raise-ms
                               (fn [f] (let [k (geo/ease-in-out f)
                                             step (fn [a b] (+ (double a) (* (- (double b) (double a)) k)))]
                                         (place! e (mapv step [x0 y0 z0] to))
                                         (place-blob! e (step bx0 hx) (step bz0 hz))))
                               (fn [] (swap! (:state c) update :glides dissoc sq)))]
          (swap! (:state c) assoc-in [:glides sq] t))))))

(defn- sync-raise!
  "With targets not shown, keep the piece selected by a click (not one being
  dragged, which is lifted already) raised, and lower the one that was."
  [c]
  (let [{:keys [show-targets? selected press raised]} @(:state c)
        want (when (and (not show-targets?) selected (not (:dragging? press))) selected)]
    (when (not= want raised)
      (swap! (:state c) assoc :raised want)
      (when raised (ease-height! c raised 0.0))
      (when want (ease-height! c want (- raise))))))

(defn- deselect!
  "Drop the selection. A piece locked as the selection stays it, unless it is
  held where it was let go, awaiting the shell."
  [c]
  (swap! (:state c) (fn [{:keys [lock held] :as st}]
                      (if (and lock (not= held (:sq lock)))
                        (assoc st :selected (:sq lock) :targets (:targets lock))
                        (assoc st :selected nil :targets #{}))))
  (refresh-marks! c))

(defn- cancel-pick!
  "Drop any selection, drag or held piece: lifted pieces glide home. A locked
  piece glides home too, and stays the selection."
  [c]
  (let [{:keys [press held selected lock]} @(:state c)
        lifted (remove nil? [held (when (:dragging? press) selected)])
        locked (:sq lock)]
    (swap! (:state c) assoc :press (when (= :orbit (:mode press)) press) :held nil)
    ;; before it is selected again, so that a raise (targets hidden) takes over the glide
    (when (some #{locked} lifted) (glide-home! c locked))
    (deselect! c)
    (doseq [sq lifted :when (not= sq locked)] (glide-home! c sq))))

;; ---------------------------------------------------------------- pointer

(defn- piece-input?
  "Whether pieces of this side may be picked up now."
  [st colour]
  (and (contains? (:input st) colour) (nil? (:move st))))

(defn- pick-piece
  "The square of the standing piece whose slab is nearest the camera under the ray,
  each slab tested where it is drawn (a raised or lifted one at its height)."
  [c ray]
  (let [{:keys [entries toppled held]} @(:state c)
        yaw (.get ^DoubleProperty (:yaw c))]
    (->> entries
         (keep (fn [[sq e]]
                 (when-not (or (contains? toppled sq) (= sq held))
                   (let [[x y z] (position-of e)]
                     (when-let [t (geo/slab-hit ray {:at [x z] :base y :yaw yaw :thickness geo/slab-thickness
                                                     :outline (:outline (piece-parts (:piece e)))})]
                       [t sq])))))
         (sort-by first)
         first
         second)))

(declare press!)

(defn- move-selected!
  "Report the click-move of the selected piece on `from` to `to`."
  [{:keys [state opts] :as c} from to]
  ;; a raised piece stays up, held for the shell's answer like a dropped one
  (swap! state #(assoc % :raised nil :held (when (= from (:raised %)) from)))
  (deselect! c)
  ((:on-move opts) from to))

(defn pointer-press!
  "The pointer went down at node-local pixel (x, y). Selects a piece of a side
  that has input (lighting its targets, and calling on-touch if it was not the
  selection already), moves the selected piece to a pressed target, or else
  deselects and starts orbiting the camera (stopping any camera swing). With
  targets not shown or a selection locked, a press on a target is not a move
  yet: pointer-release! makes it one if the pointer has not dragged, and a drag
  orbits the camera instead, the selection kept. Ignored while an earlier press
  has not been released."
  [c x y]
  (when-not (:press @(:state c))
    (press! c x y)))

(defn- press! [c x y]
  (when (:held @(:state c)) (cancel-pick! c))
  (let [{:keys [opts state]} c
        st @state
        hit (or (pick-piece c (ray-at c x y)) (square-at c x y))
        piece (get-in st [:entries hit :piece])
        own? (and piece (piece-input? st (side piece)) (not (contains? (:toppled st) hit)))]
    (cond
      own?
      (let [targets (set ((:targets opts) hit))]
        (if (seq targets)
          (let [touched? (not= hit (:selected st))]
            (swap! state assoc :selected hit :targets targets
                   :press {:mode :piece :sq hit :x x :y y :was-selected? (not touched?)})
            (refresh-marks! c)
            ;; last: the shell may answer at once (lock-selection!)
            (when-let [on-touch (and touched? (:on-touch opts))] (on-touch hit)))
          (do (swap! state assoc :press {:mode :none})
              (deselect! c))))

      ;; (a selection only outlives its side's input when it is locked)
      (and (:selected st) (contains? (:targets st) hit)
           (piece-input? st (side (get-in st [:entries (:selected st) :piece]))))
      (if (or (not (:show-targets? st)) (:lock st))
        ;; unmarked targets, or a locked selection: decided at release
        (swap! state assoc :press {:mode :target :from (:selected st) :to hit :x x :y y})
        (do (swap! state assoc :press {:mode :none})
            (move-selected! c (:selected st) hit)))

      :else
      (do (stop-view-animation! c)
          (swap! state assoc :press {:mode :orbit :x x :y y
                                     :yaw0 (.get ^DoubleProperty (:yaw c)) :pitch0 (.get ^DoubleProperty (:pitch c))})
          (deselect! c)))))

(defn- follow-pointer!
  "Hold the dragged piece `lift` above the board under the pointer, its shadow on
  the square it would drop on."
  [c sq x y]
  (when-let [e (entry-at c sq)]
    (let [ray (ray-at c x y)]
      (when-let [[lx lz] (geo/lift-point ray lift)]
        (place! e [lx (- lift) lz])
        (when-let [[bx bz] (geo/lift-point ray 0.0)]
          (place-blob! e bx bz))))))

(defn pointer-drag!
  "The pointer moved to node-local pixel (x, y) with the button down: drags the
  pressed piece once it has moved more than 4 px, or orbits the camera."
  [c x y]
  (let [{:keys [state ^DoubleProperty yaw ^DoubleProperty pitch]} c
        {:keys [mode sq dragging?] :as press} (:press @state)
        dx (- (double x) (double (:x press 0.0))) dy (- (double y) (double (:y press 0.0)))]
    (case mode
      :piece (when (or dragging? (> (Math/hypot dx dy) drag-threshold-px))
               (when-not dragging?
                 (stop-glide! c sq)
                 ;; lifted by the drag now, no longer merely raised
                 (swap! state #(-> % (assoc-in [:press :dragging?] true)
                                   (update :raised (fn [r] (when (not= r sq) r))))))
               (follow-pointer! c sq x y))
      :orbit (do (.set yaw (+ (double (:yaw0 press)) (* 0.4 dx)))
                 (.set pitch (geo/clamp-pitch (+ (double (:pitch0 press)) (* 0.25 dy)))))
      ;; a press on a target that drags is an orbit from here on, not a move
      :target (when (> (Math/hypot dx dy) drag-threshold-px)
                (stop-view-animation! c)
                (swap! state assoc :press {:mode :orbit :x x :y y :yaw0 (.get yaw) :pitch0 (.get pitch)}))
      nil)))

(defn pointer-release!
  "The pointer went up at node-local pixel (x, y). A dragged piece is reported with
  (on-move from to), to being nil unless the pointer is over one of its targets,
  and stays where it was dropped until animate-move!, snap-back! or set-position!.
  Releasing an undragged press on the piece that was already selected deselects it,
  unless it is locked: then it stays selected. An undragged press on a target that
  was left for the release (targets not shown, or a selection locked) is the move
  now: (on-move from to)."
  [c x y]
  (let [{:keys [state opts]} c
        {:keys [mode sq dragging? was-selected? from to] :as press} (:press @state)]
    (swap! state assoc :press nil)
    (case mode
      :piece (if dragging?
               (let [_ (follow-pointer! c sq x y)
                     drop-sq (square-at c x y)
                     to (when (contains? (:targets @state) drop-sq) drop-sq)]
                 (swap! state assoc :held sq)
                 (deselect! c)
                 ((:on-move opts) sq to))
               (when was-selected? (deselect! c)))
      :target (let [st @state
                    still? (<= (Math/hypot (- (double x) (double (:x press))) (- (double y) (double (:y press))))
                               drag-threshold-px)]
                (when (and still? (= from (:selected st)) (contains? (:targets st) to))
                  (move-selected! c from to)))
      :orbit (normalize-yaw! c)
      nil)
    nil))

(defn square->screen
  "The node-local pixel [x y] where the centre of square sq appears."
  [{:keys [^SubScene subscene ^PerspectiveCamera camera] :as c} sq]
  (let [[x z] (geo/square-center sq)]
    (geo/project (view-pose c) (.getFieldOfView camera) (.getWidth subscene) (.getHeight subscene) [x 0.0 z])))

(defn- install-mouse!
  "Primary-button presses, drags and releases go to the pointer functions; scroll zooms."
  [{:keys [^SubScene subscene ^Pane pane ^DoubleProperty distance] :as c}]
  (let [local (fn [^MouseEvent e] (.sceneToLocal pane (.getSceneX e) (.getSceneY e)))
        ;; only the primary button moves pieces and orbits; other buttons' events
        ;; (a right-click or two-finger click during a drag) are ignored
        handler (fn [primary? f] (reify EventHandler
                                   (handle [_ e]
                                     (let [^MouseEvent e e]
                                       (when (primary? e)
                                         (let [^Point2D p (local e)] (f c (.getX p) (.getY p))))))))
        button? (fn [^MouseEvent e] (= MouseButton/PRIMARY (.getButton e)))
        held? (fn [^MouseEvent e] (.isPrimaryButtonDown e))
        press (fn [c x y]
                ;; a primary press while one is still recorded means its release was
                ;; lost (the window lost the mouse mid-drag): end that one here first
                (when (:press @(:state c)) (pointer-release! c x y))
                (pointer-press! c x y))]
    (.setOnMousePressed subscene (handler button? press))
    (.setOnMouseDragged subscene (handler held? pointer-drag!))
    (.setOnMouseReleased subscene (handler button? pointer-release!))
    (.setOnScroll subscene
                  (reify EventHandler
                    (handle [_ e]
                      (let [^ScrollEvent e e]
                        (.set distance (geo/clamp-distance (* (.get distance) (Math/exp (* -0.003 (.getDeltaY e))))))))))))

;; ---------------------------------------------------------------- component

(defn create
  "A new 3D board, empty until set-position! is called, with input off. opts:
  :on-move (fn [from to]) - the user tried to move the piece on `from` to `to`;
    to is nil when it was dropped anywhere but one of its targets.
  :targets (fn [from] -> #{sq}) - the legal targets of the piece on `from`,
    asked when it is pressed; an empty set means it cannot be picked up.
  :on-touch (fn [sq]) - optional: a press took hold of the piece on `sq` (it
    has targets and was not the selection already), whether it becomes a
    click-selection or a drag. Called last, so it may call lock-selection!."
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
        marks (Group.)
        pieces (Group.)
        blobs (Group.)
        ;; translucent layers before the pieces, lowest first: markings, then shadow
        ;; blobs, so neither can be painted over a piece; a piece behind them never
        ;; overlaps them on screen (it rises above its own base, and they stay
        ;; inside their squares)
        root (Group. ^"[Ljavafx.scene.Node;"
                     (into-array Node [(AmbientLight. (Color/gray ambient-level)) point
                                       (board-node) marks blobs pieces camera]))
        subscene (doto (SubScene. root 1180.0 860.0 true SceneAntialiasing/BALANCED)
                   (.setFill scene-fill)
                   (.setCamera camera)
                   (.setManaged false))
        pane (doto (Pane. ^"[Ljavafx.scene.Node;" (into-array Node [subscene]))
               (.setMinSize 0.0 0.0)
               (.setPrefSize 1180.0 860.0)
               (.setStyle "-fx-background-color: black;"))
        c {:opts opts :pane pane :subscene subscene :camera camera
           :pieces pieces :blobs blobs :mark-views (marks-node marks) :yaw-rotate yaw-rotate
           :yaw yaw :pitch pitch :distance distance
           :flipped (atom false) :anim (atom nil)
           :state (atom {:entries {} :spare [] :input #{} :selected nil :targets #{} :lock nil
                         :show-targets? true :raised nil :highlights {} :press nil :held nil :move nil
                         :glides {} :topples {} :toppled #{}})}]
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

(defn- stop-motion!
  "Stop every piece animation. A running animate-move!'s on-finished is not called."
  [c]
  (let [{:keys [move glides topples]} @(:state c)]
    (when-let [^Timeline t (:timeline move)] (.stop t))
    (doseq [^Timeline t (concat (vals glides) (vals topples))] (.stop t))
    (swap! (:state c) assoc :move nil :glides {} :topples {} :toppled #{})))

(defn set-position!
  "Show the pieces of `board`: a 64-vector, a1 = 0 ... h8 = 63, each nil or a piece
  keyword such as :wP. Stops any piece animation at once (its on-finished is never
  called), stands fallen kings up, drops any selection, drag or held piece, and
  puts every piece on its square. Highlights are left as they are; a locked
  selection is released. Piece nodes are reused, those already showing the
  right piece on the right square first."
  [c board]
  (stop-motion! c)
  (let [{:keys [state]} c
        {:keys [entries spare]} @state
        wanted (into {} (keep-indexed (fn [sq piece] (when piece [sq piece])) board))
        kept (into {} (filter (fn [[sq e]] (= (:piece e) (wanted sq))) entries))
        free (concat (vals (apply dissoc entries (keys kept))) spare)
        missing (remove kept (keys wanted))
        ;; new entries only for what the free ones cannot cover (made eagerly: a
        ;; lazy supply would be realised one past what is needed)
        fresh (vec (repeatedly (max 0 (- (count missing) (count free))) #(new-entry c)))
        reused (map vector missing (concat free fresh))
        entries' (into kept (map (fn [[sq e]] [sq (assoc e :piece (wanted sq))]) reused))
        spare' (vec (drop (count missing) free))]
    (doseq [[sq e] entries']
      (dress! e (:piece e))
      (place! e (home sq)))
    (run! hide! spare')
    (swap! state assoc :entries entries' :spare spare'
           :selected nil :targets #{} :held nil :lock nil
           :press (let [p (:press @state)] (when (= :orbit (:mode p)) p)))
    (refresh-marks! c)))

(defn set-input!
  "Let the pieces of `sides` (a set of :white/:black) be picked up; #{} turns piece
  input off. A selection or drag of a piece whose side loses input is cancelled
  (the piece glides home), except that a locked selection stays selected (only
  lock-selection! nil releases it). A piece already dropped and reported with
  on-move is left where it is, for the shell's answer. Camera orbit and zoom
  always work."
  [c sides]
  (let [{:keys [state]} c
        sides (set sides)
        {:keys [selected entries]} (swap! state assoc :input sides)]
    (when (and selected (not (some-> (entries selected) :piece side sides)))
      (cancel-pick! c))))

(defn set-highlights!
  "Mark the board: {:last-move [from to]|nil :check sq|nil :hint [from to]|nil}."
  [c highlights]
  (swap! (:state c) assoc :highlights highlights)
  (refresh-marks! c))

(defn set-show-targets!
  "Mark the legal targets of a selected or dragged piece (true, the default), or
  never mark them (false): then a piece selected by a click stands raised a
  little while it is the selection. Takes effect at once, on a selection too."
  [c on?]
  (swap! (:state c) assoc :show-targets? (boolean on?))
  (refresh-marks! c))

(defn snap-back!
  "Glide a dragged or dropped piece home (about 150 ms) and drop any selection;
  a locked piece stays the selection."
  [c]
  (cancel-pick! c))

(defn lock-selection!
  "With a square: the piece on it becomes the selection and stays it (Touch-Move)
  until released. Presses elsewhere do not deselect it, a drop on a non-target
  and snap-back! leave it selected, and set-input! does not release it. It is
  shown in hand like any selection: its targets marked, or, with targets not
  shown, raised. A move to one of its targets is reported with on-move as usual.
  With nil: release the lock; a piece merely selected (not dragged or dropped)
  stops being the selection. set-position! and animate-move! of that piece also
  release it. Locking an empty square or the square already locked does nothing."
  [c sq]
  (let [{:keys [state opts]} c
        {:keys [lock selected entries]} @state
        locked (:sq lock)]
    (cond
      (nil? sq)
      (when locked
        (swap! state assoc :lock nil)
        (let [{:keys [selected press held]} @state]
          (when (and (= selected locked) (not= held locked) (not (:dragging? press)))
            (deselect! c))))

      (or (= sq locked) (nil? (entries sq))) nil

      :else
      (let [targets (if (= sq selected) (:targets @state) (set ((:targets opts) sq)))]
        (when (and selected (not= sq selected)) (cancel-pick! c))
        (swap! state assoc :lock {:sq sq :targets targets} :selected sq :targets targets)
        (refresh-marks! c)))))

(defn animate-move!
  "Play a move: {:from :to :captured-sq :rook {:from :to} :promo piece}. The piece
  slides from wherever it is (a dropped piece from where it was let go) to `to`
  over 220 ms; a piece on :captured-sq rises and fades over 200 ms, and so does a
  piece found on `to` even without :captured-sq; a castling rook moves at the same
  time, hopping over the king; with :promo the slab is swapped for that piece on
  arrival. Piece input is off while it runs.

  Calls (on-finished) exactly once, on the JavaFX thread, when everything has
  finished, unless set-position! interrupts it first (then never). From
  on-finished the shell may call anything here, including animate-move! and
  set-position!. If animate-move! is called again while a move is running, the
  running move is completed at once and its on-finished is delivered later
  (Platform/runLater), after the new move has started, never from inside this call."
  [c {:keys [from to captured-sq rook promo]} on-finished]
  (let [{:keys [state]} c
        locked (get-in @state [:lock :sq])]
    (when-let [finish (:finish (:move @state))] (finish :superseded))
    ;; a locked piece that moves, or is captured or displaced, is released
    (when (and locked (contains? (set [from to captured-sq (:from rook)]) locked))
      (swap! state assoc :lock nil))
    (let [{:keys [held press selected]} @state
          dragged (when (:dragging? press) selected)]
      ;; a different piece lifted by the user goes home; the mover keeps its place
      (swap! state assoc :press (when (= :orbit (:mode press)) press) :held nil)
      (deselect! c)
      (doseq [sq [held dragged] :when (and sq (not= sq from))] (glide-home! c sq)))
    (doseq [sq [from to captured-sq (:from rook)] :when sq] (stop-glide! c sq))
    (let [{:keys [entries]} @state
          mover (entries from)
          ;; whatever stands where a piece is captured or where the mover lands
          victim-squares (distinct (remove #(or (nil? %) (= % from)) [captured-sq to]))
          victims (vec (keep (fn [sq] (when-let [e (entries sq)] [sq e])) victim-squares))
          castle-rook (when rook (entries (:from rook)))
          from-pos (some-> mover position-of)
          from-blob (some-> mover blob-position-of)
          rook-pos (some-> castle-rook position-of)
          ;; a lifted piece comes straight down; one at rest hops
          arc (if (and from-pos (< (double (second from-pos)) -0.01)) 0.0 slide-arc)
          total (max slide-ms (if (seq victims) capture-ms 0.0))
          entries' (cond-> (apply dissoc entries from victim-squares)
                     castle-rook (-> (dissoc (:from rook)) (assoc (:to rook) castle-rook))
                     mover (assoc to (cond-> mover promo (assoc :piece promo))))
          frame! (fn [f]
                   (let [ms (* (double f) total)
                         s (min 1.0 (/ ms slide-ms))]
                     (when mover
                       (let [[x y z] (geo/move-point from-pos (home to) arc s)
                             [bx _ bz] (geo/move-point from-blob (home to) 0.0 s)]
                         (place! mover [x y z])
                         (place-blob! mover bx bz)))
                     (when castle-rook
                       (place! castle-rook (geo/move-point rook-pos (home (:to rook)) rook-arc s)))
                     (doseq [[sq victim] victims]
                       (let [u (min 1.0 (/ ms capture-ms))
                             [x _ z] (home sq)]
                         (place! victim [x (- (* capture-rise (geo/ease-in-out u))) z])
                         (fade! victim (:piece victim) (- 1.0 u))))))
          done (atom false)
          finish (fn finish [how]
                   (when (compare-and-set! done false true)
                     (let [{:keys [move]} @state]
                       (when (= finish (:finish move))
                         (when-let [^Timeline t (:timeline move)] (.stop t))))
                     (frame! 1.0)
                     (when (and mover promo) (dress! mover promo))
                     (doseq [[_ victim] victims] (hide! victim))
                     ;; clear :move only if it is still this move's
                     (swap! state (fn [st] (if (= finish (:finish (:move st))) (assoc st :move nil) st)))
                     (refresh-marks! c)
                     (if (= how :superseded)
                       (Platform/runLater on-finished)
                       (on-finished))))]
      (doseq [[_ victim] victims]
        ;; drawn last, so its fading slab blends over everything behind it
        (.toFront ^Node (:node victim)))
      ;; captured pieces are spare from now on, so set-position! can reuse them
      (swap! state (fn [st] (-> st
                                (assoc :entries entries' :move {:finish finish})
                                (update :spare into (map second victims)))))
      (refresh-marks! c)
      (let [t (run-timeline! total frame! #(finish :done))]
        (swap! state (fn [st] (if (= finish (:finish (:move st))) (assoc-in st [:move :timeline] t) st)))))))

(defn topple-kings!
  "Tip the kings of `sides` (a set of :white/:black) over onto the board, face up,
  over 600 ms, falling away from the viewer and turning a little as they go. They stay down until the next set-position!."
  [c sides]
  (let [{:keys [state]} c
        {:keys [entries toppled]} @state]
    (doseq [[sq e] entries
            :let [piece (:piece e)]
            :when (and (#{:wK :bK} piece) (contains? (set sides) (side piece)) (not (contains? toppled sq)))]
      (let [{:keys [^Rotate twist ^Translate slide ^Rotate tip]} e
            height (:height (piece-parts piece))
            t (run-timeline! topple-ms
                             (fn [f]
                               (let [pose (geo/topple-pose height f)]
                                 (.setAngle twist (double (:twist pose)))
                                 (.setAngle tip (- (double (:angle pose))))
                                 (.setZ slide (double (:slide pose)))))
                             (fn []))]
        (swap! state (fn [st] (-> st (update :toppled conj sq) (assoc-in [:topples sq] t))))))))

(defn set-flipped!
  "Swing the camera to Black's side (true, yaw 180) or White's (false, yaw 0) over
  600 ms, the shorter way round; at exactly half a turn, back the way it came."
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
