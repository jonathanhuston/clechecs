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
