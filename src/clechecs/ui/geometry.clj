(ns clechecs.ui.geometry
  "Pure maths for the 3D board, no JavaFX. Board space: the board lies in the XZ
  plane at y = 0, squares are 1.0 wide, the centre of the board is the origin and
  up is negative y (JavaFX convention). File a..h runs along +x, rank 1..8 along +z.
  Angles are in degrees.")

(set! *warn-on-reflection* true)

(defn square-center
  "[x z] of the centre of square sq (a1 = 0 ... h8 = 63)."
  [sq]
  [(- (double (mod sq 8)) 3.5) (- (double (quot sq 8)) 3.5)])

(defn point->square
  "The square containing board point (x, z), or nil off the board."
  [x z]
  (let [f (long (Math/floor (+ (double x) 4.0)))
        r (long (Math/floor (+ (double z) 4.0)))]
    (when (and (<= 0 f 7) (<= 0 r 7))
      (+ f (* 8 r)))))

(def min-pitch 35.0)
(def max-pitch 75.0)
(def min-distance 9.0)
(def max-distance 20.0)

(defn clamp-pitch
  "Camera pitch (degrees down from the horizontal) limited to [35, 75]."
  [deg]
  (-> (double deg) (max min-pitch) (min max-pitch)))

(defn clamp-distance
  "View distance (zoom-equivalent, see default-view) limited to [9, 20]."
  [d]
  (-> (double d) (max min-distance) (min max-distance)))

(def default-view
  "Yaw 0 looks from White's side; pitch is degrees down from the horizontal.
  Distance is a zoom-equivalent; the 3D board places its long-lens camera at a
  fixed multiple of it."
  {:yaw 0.0 :pitch 45.0 :distance 13.0})

(defn ray-plane-y
  "Where the ray origin + t*dir (t >= 0) meets the horizontal plane at height y,
  as [x z]; nil if the ray is parallel to the plane or points away from it."
  [[ox oy oz] [dx dy dz] y]
  (let [dy (double dy)]
    (when-not (zero? dy)
      (let [t (/ (- (double y) (double oy)) dy)]
        (when (>= t 0.0)
          [(+ (double ox) (* t (double dx))) (+ (double oz) (* t (double dz)))])))))

(def slab-thickness 0.125)

(def ^:private widest-drawing-px
  "Width of the widest drawing (the bishop), which is made 0.6 of a square wide."
  478.0)

(defn piece-scale
  "Board units per drawing pixel: one scale for all non-pawns (the bishop 0.6 of a
  square wide), three-quarters of that for pawns."
  [piece]
  (let [s (/ 0.6 widest-drawing-px)]
    (if (#{:wP :bP} piece) (* 0.75 s) s)))

;; ---------------------------------------------------------------- angles

(defn normalize-angle
  "The angle equivalent to a (mod 360) in [-180, 180)."
  ^double [a]
  (- (mod (+ (double a) 180.0) 360.0) 180.0))

(defn swing-target
  "The angle equivalent to `to` (mod 360) nearest to `from`: where to swing a camera
  at yaw `from` to look from `to` the short way round. When both ways are exactly
  as short (180 degrees apart) it takes the one in [-180, 180), so from a
  normalised yaw the swing out and the swing back turn opposite ways and end on
  normalised angles."
  ^double [from to]
  (let [from (double from)
        d (- (mod (+ (- (double to) from) 180.0) 360.0) 180.0)]
    (if (== d -180.0)
      (let [a (- from 180.0)] (if (>= a -180.0) a (+ from 180.0)))
      (+ from d))))

;; ---------------------------------------------------------------- camera

(defn- v+ [[ax ay az] [bx by bz]] [(+ (double ax) (double bx)) (+ (double ay) (double by)) (+ (double az) (double bz))])
(defn- v- [[ax ay az] [bx by bz]] [(- (double ax) (double bx)) (- (double ay) (double by)) (- (double az) (double bz))])
(defn- v* [[x y z] k] (let [k (double k)] [(* k (double x)) (* k (double y)) (* k (double z))]))
(defn- dot ^double [[ax ay az] [bx by bz]]
  (+ (* (double ax) (double bx)) (* (double ay) (double by)) (* (double az) (double bz))))

(defn camera-pose
  "The orbiting camera in board space. It stands camera-distance from the orbit
  point look-at (given in the yaw frame), pitched down by pitch and turned about
  the board's vertical axis by yaw. Returns {:eye :forward :right :down}: its
  position and the board-space directions of its view axis and of screen right
  and screen down (unit vectors)."
  [{:keys [yaw pitch look-at camera-distance]}]
  (let [ya (Math/toRadians (double yaw)) cy (Math/cos ya) sy (Math/sin ya)
        pa (Math/toRadians (double pitch)) cp (Math/cos pa) sp (Math/sin pa)
        d (double camera-distance)
        turn (fn [[x y z]] (let [x (double x) z (double z)] [(+ (* cy x) (* sy z)) (double y) (- (* cy z) (* sy x))]))
        [lx ly lz] look-at]
    {:eye (turn [lx (- (double ly) (* d sp)) (- (double lz) (* d cp))])
     :forward (turn [0.0 sp cp])
     :right (turn [1.0 0.0 0.0])
     :down (turn [0.0 cp (- sp)])}))

(defn- pixel-scale
  "Board units per pixel per unit of depth, for a vertical field of view of fov
  degrees across h pixels."
  ^double [fov h]
  (/ (Math/tan (Math/toRadians (/ (double fov) 2.0))) (/ (double h) 2.0)))

(defn project
  "The pixel [x y] at which a w x h view with vertical field of view fov shows the
  board point p, or nil if p is not in front of the camera."
  [{:keys [eye forward right down]} fov w h p]
  (let [v (v- p eye) depth (dot v forward) k (pixel-scale fov h)]
    (when (pos? depth)
      [(+ (/ (double w) 2.0) (/ (dot v right) (* depth k)))
       (+ (/ (double h) 2.0) (/ (dot v down) (* depth k)))])))

(defn pixel-ray
  "The ray {:origin :dir} from the camera through pixel (x, y) of a w x h view."
  [{:keys [eye forward right down]} fov w h x y]
  (let [k (pixel-scale fov h)]
    {:origin eye
     :dir (v+ forward (v+ (v* right (* k (- (double x) (/ (double w) 2.0))))
                          (v* down (* k (- (double y) (/ (double h) 2.0))))))}))

(defn pointer-square
  "The square under pixel (x, y): where its ray meets the board, or nil."
  [pose fov w h x y]
  (let [{:keys [origin dir]} (pixel-ray pose fov w h x y)]
    (when-let [[bx bz] (ray-plane-y origin dir 0.0)]
      (point->square bx bz))))

(def ^:private lift-reach
  "How far from the centre a lifted piece may follow the pointer, so a ray that
  grazes the horizon does not fling it out of sight."
  5.0)

(defn lift-point
  "[x z] where the ray meets the plane `lift` above the board, kept within
  lift-reach of the centre on each axis; nil if the ray never meets it."
  [{:keys [origin dir]} lift]
  (when-let [[x z] (ray-plane-y origin dir (- (double lift)))]
    (let [keep-near #(-> (double %) (max (- lift-reach)) (min lift-reach))]
      [(keep-near x) (keep-near z)])))

(defn fov-to-fit
  "The vertical field of view (degrees) at which a camera (see camera-pose) shows
  every board point in `points` within a view of width/height `aspect`, with
  `margin` (a factor) to spare."
  [{:keys [points aspect margin] :as view}]
  (let [{:keys [eye forward right down]} (camera-pose view)
        aspect (double aspect)
        need (fn [p]
               (let [v (v- p eye) depth (dot v forward)]
                 (max (Math/abs (/ (dot v down) depth))
                      (/ (Math/abs (/ (dot v right) depth)) aspect))))
        t (* (double margin) (double (reduce max (map need points))))]
    (Math/toDegrees (* 2.0 (Math/atan t)))))

;; ---------------------------------------------------------------- picking

(defn point-in-polygon?
  "Whether (x, y) lies inside the polygon [[x y] ...] (even-odd rule)."
  [polygon x y]
  (let [x (double x) y (double y) n (count polygon)]
    (loop [i 0 j (dec n) inside false]
      (if (== i n)
        inside
        (let [[xi yi] (nth polygon i) [xj yj] (nth polygon j)
              xi (double xi) yi (double yi) xj (double xj) yj (double yj)
              crosses (and (not= (> yi y) (> yj y))
                           (< x (+ xi (/ (* (- xj xi) (- y yi)) (- yj yi)))))]
          (recur (inc i) i (if crosses (not inside) inside)))))))

(defn slab-hit
  "The ray parameter t (>= 0) at which the ray {:origin :dir} first meets a standing
  slab, or nil if it misses. The slab's base is centred on board point `at` [x z],
  at height `base` (0.0 if not given: standing on the board; negative when it is
  raised or lifted), turned by `yaw` degrees like the pieces; `outline` is its
  shape [[x y] ...] in its own plane (x across, y up negative, base at y = 0),
  and it is `thickness` deep,
  its faces at z = -thickness/2 and +thickness/2 in its own frame. Both faces are
  tested, so a ray that only crosses the rim (entering over the front face's edge
  and leaving through the back face) still hits; the nearer hit is returned."
  [{:keys [origin dir]} {:keys [at base yaw outline thickness] :or {base 0.0}}]
  (let [a (Math/toRadians (double yaw)) c (Math/cos a) s (Math/sin a)
        [ax az] at
        ;; into the slab's frame: undo the translation, then the yaw turn
        local (fn [[x y z]] (let [x (double x) z (double z)] [(- (* c x) (* s z)) (double y) (+ (* s x) (* c z))]))
        [ox oy oz] (local (v- origin [ax (double base) az]))
        [dx dy dz] (local dir)
        half (/ (double thickness) 2.0)
        face-hit (fn [fz]
                   (when-not (zero? (double dz))
                     (let [t (/ (- (double fz) (double oz)) (double dz))]
                       (when (and (>= t 0.0)
                                  (point-in-polygon? outline (+ (double ox) (* t (double dx))) (+ (double oy) (* t (double dy)))))
                         t))))
        hits (keep face-hit [(- half) half])]
    (when (seq hits) (reduce min hits))))

;; ---------------------------------------------------------------- motion

(defn ease-in-out
  "Smoothstep easing of t in [0, 1]."
  ^double [t]
  (let [t (double t)] (* t t (- 3.0 (* 2.0 t)))))

(defn move-point
  "Where a moving piece is at time t in [0, 1] going from board point `from` to
  `to` ([x y z], eased), lifted along the way by a parabolic arc `arc` high at
  the midpoint."
  [from to arc t]
  (let [t (double t) e (ease-in-out t)
        [x y z] (v+ from (v* (v- to from) e))]
    [x (- (double y) (* 4.0 (double arc) t (- 1.0 t))) z]))

(def ^:private topple-landing
  "The fraction of a topple spent falling; the rest is the settle."
  0.78)

(def ^:private topple-bounce
  "How far (degrees) the slab rebounds off the board as it settles."
  5.0)

(def ^:private topple-twist
  "How far (degrees) a toppling king turns about the vertical as it falls. Falling
  straight away from a camera pitched at 45 degrees, a slab half way down faces the
  camera squarely and looks no different from one standing; the twist makes the
  fall sweep sideways on screen, and the king comes to rest at a slant."
  35.0)

(defn topple-pose
  "A king slab of the given height toppling, at time t in [0, 1]: {:angle :slide :twist}.
  :angle (degrees, 0 standing to 90 lying face up) is its tip about the back edge
  of its base, falling slowly at first, then quickly, with a small rebound once
  it lands. :slide (<= 0) moves the base toward the viewer as it tips so that its
  middle stays over the square's centre, as a falling slab's does on a smooth
  board; lying down it is centred on its square. :twist (degrees, 0 to 35) turns it
  about the vertical through its base as it falls."
  [height t]
  (let [t (double t)
        angle (if (< t topple-landing)
                (let [u (/ t topple-landing)] (* 90.0 u u))
                (- 90.0 (* topple-bounce (Math/sin (* Math/PI (/ (- t topple-landing) (- 1.0 topple-landing)))))))]
    {:angle angle
     :twist (* topple-twist (ease-in-out (min 1.0 (/ t topple-landing))))
     :slide (- (* (/ (double height) 2.0) (Math/sin (Math/toRadians angle))))}))
