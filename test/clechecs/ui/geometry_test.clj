(ns clechecs.ui.geometry-test
  (:require [clojure.test :refer [deftest is]]
            [clechecs.ui.geometry :as geo]))

(deftest squares-in-space
  (is (= [-3.5 -3.5] (geo/square-center 0))) (is (= [3.5 3.5] (geo/square-center 63)))
  (is (every? #(= % (apply geo/point->square (geo/square-center %))) (range 64)))
  (is (nil? (geo/point->square 4.2 0.0))) (is (nil? (geo/point->square 0.0 -4.01))))

(deftest limits
  (is (= 35.0 (geo/clamp-pitch 10.0))) (is (= 75.0 (geo/clamp-pitch 90.0))) (is (= 57.0 (geo/clamp-pitch 57.0)))
  (is (= 9.0 (geo/clamp-distance 1.0))) (is (= 20.0 (geo/clamp-distance 99.0))))

(deftest rays
  (is (= [1.0 2.0] (geo/ray-plane-y [1.0 -5.0 2.0] [0.0 1.0 0.0] 0.0)))
  (is (nil? (geo/ray-plane-y [0.0 -5.0 0.0] [1.0 0.0 0.0] 0.0))))

(deftest sizes
  (is (< 0.59 (* 478 (geo/piece-scale :wB)) 0.61))
  (is (< 0.99 (/ (geo/piece-scale :wP) (* 0.75 (geo/piece-scale :wK))) 1.01)))

(defn- close? [a b] (< (Math/abs (- (double a) (double b))) 1e-9))
(defn- close-v? [a b] (every? true? (map close? a b)))

(deftest angles
  (is (= 0.0 (geo/normalize-angle 360.0))) (is (= -180.0 (geo/normalize-angle 180.0)))
  (is (= 170.0 (geo/normalize-angle -190.0))) (is (= -10.0 (geo/normalize-angle 710.0)))
  ;; the short way round
  (is (= 370.0 (geo/swing-target 350.0 10.0)))
  (is (= -30.0 (geo/swing-target 20.0 330.0)))
  ;; at exactly 180 degrees the swing stays within [-180, 180), so flipping to Black
  ;; and back swings out one way and back the other, ending where it began
  (let [out (geo/swing-target 0.0 180.0)
        back (geo/swing-target out 0.0)]
    (is (= -180.0 out)) (is (= 0.0 back)))
  (is (= -170.0 (geo/swing-target 10.0 190.0)))
  (is (= -170.0 (geo/swing-target 10.0 -170.0)))
  (is (= 190.0 (geo/swing-target 170.0 -170.0)) "otherwise the plain nearest angle, normalised or not"))

(def ^:private frame
  (vec (for [sx [-1.0 1.0] sz [-1.0 1.0]
             p [[(* sx 4.0) 0.0 (* sz 4.0)] [(* sx 3.5) -1.05 (* sz 3.5)]]]
         p)))

(deftest field-of-view
  (let [base {:points [[0.0 -1.0 0.0]] :look-at [0.0 0.0 0.0] :yaw 0.0 :pitch 0.0
              :camera-distance 10.0 :aspect 1.0 :margin 1.0}]
    (is (close? (Math/toDegrees (* 2 (Math/atan 0.1))) (geo/fov-to-fit base)))
    (is (close? (Math/toDegrees (* 2 (Math/atan 0.1)))
                (geo/fov-to-fit (assoc base :points [[2.0 0.0 0.0]] :aspect 2.0))) "width limited")
    (is (close? (Math/toDegrees (* 2 (Math/atan 0.11))) (geo/fov-to-fit (assoc base :margin 1.1)))))
  ;; the values the board's own fit gave before it moved here
  (let [board {:points frame :look-at [0.0 0.0 0.15] :camera-distance 32.5 :margin 1.08}]
    (is (< (Math/abs (- 12.236830445639765 (geo/fov-to-fit (assoc board :yaw 0.0 :pitch 45.0 :aspect (/ 1180.0 860.0))))) 1e-9))
    (is (< (Math/abs (- 20.466719451631686 (geo/fov-to-fit (assoc board :yaw 35.0 :pitch 60.0 :aspect (/ 1000.0 750.0))))) 1e-9))))

(def ^:private view {:yaw 0.0 :pitch 45.0 :look-at [0.0 0.0 0.15] :camera-distance 32.5})

(deftest camera
  (let [{:keys [eye forward right down]} (geo/camera-pose view)
        h (/ 32.5 (Math/sqrt 2.0))]
    (is (close-v? [0.0 (- h) (- 0.15 h)] eye) "above the board, on White's side")
    (is (close-v? [0.0 (/ (Math/sqrt 2.0) 2) (/ (Math/sqrt 2.0) 2)] forward))
    (is (close-v? [1.0 0.0 0.0] right))
    (is (close-v? [0.0 (/ (Math/sqrt 2.0) 2) (- (/ (Math/sqrt 2.0) 2))] down)))
  (is (close-v? [-1.0 0.0 0.0] (:right (geo/camera-pose (assoc view :yaw 180.0)))) "from Black's side, file a is on the right")
  (let [pose (geo/camera-pose view)]
    (is (close-v? [590.0 430.0] (geo/project pose 12.0 1180.0 860.0 [0.0 0.0 0.15])) "the orbit point is the centre of the view")
    (is (< (first (geo/project pose 12.0 1180.0 860.0 [-3.5 0.0 -3.5])) 590.0) "a1 is on the left")
    (is (nil? (geo/project pose 12.0 1180.0 860.0 [0.0 -100.0 -100.0])) "behind the camera"))
  ;; a pixel's ray passes back through the point that projects onto it
  (doseq [v [view (assoc view :yaw 35.0 :pitch 60.0) (assoc view :yaw -180.0 :pitch 35.0)]
          p [[0.0 0.0 0.0] [3.5 0.0 -3.5] [-2.2 -0.35 1.7] [1.0 -1.0 3.5]]]
    (let [pose (geo/camera-pose v)
          [x y] (geo/project pose 14.0 1180.0 860.0 p)
          ray (geo/pixel-ray pose 14.0 1180.0 860.0 x y)
          [hx hz] (geo/ray-plane-y (:origin ray) (:dir ray) (second p))]
      (is (< (Math/abs (- hx (first p))) 1e-6))
      (is (< (Math/abs (- hz (nth p 2))) 1e-6)))))

(deftest pointer-on-the-board
  (let [pose (geo/camera-pose view)
        at (fn [sq] (let [[x z] (geo/square-center sq)] (geo/project pose 12.0 1180.0 860.0 [x 0.0 z])))]
    (doseq [sq [0 12 28 63]]
      (let [[x y] (at sq)]
        (is (= sq (geo/pointer-square pose 12.0 1180.0 860.0 x y)))))
    (is (nil? (geo/pointer-square pose 12.0 1180.0 860.0 5.0 5.0)) "outside the board")
    (let [ray (apply geo/pixel-ray pose 12.0 1180.0 860.0 (at 28))
          [x z] (geo/lift-point ray 0.35)]
      (is (< 0.45 x 0.5) "a little nearer the middle, where the camera is")
      (is (< z -0.5) "the lift plane is met before the board, nearer the camera"))
    (is (= [5.0 -5.0] (geo/lift-point {:origin [0.0 -10.0 0.0] :dir [9.0 1.0 -7.0]} 0.0)) "kept near the board")
    (is (nil? (geo/lift-point {:origin [0.0 -10.0 0.0] :dir [0.0 -1.0 0.0]} 0.35)) "pointing away")))

(def ^:private plate [[-0.3 0.0] [0.3 0.0] [0.3 -1.0] [-0.3 -1.0]])

(deftest slab-picking
  (is (geo/point-in-polygon? plate 0.0 -0.5)) (is (not (geo/point-in-polygon? plate 0.31 -0.5)))
  (let [slab {:at [0.0 0.0] :yaw 0.0 :outline plate :thickness 0.125}]
    (is (close? (- 10.0 0.0625) (geo/slab-hit {:origin [0.0 -0.5 -10.0] :dir [0.0 0.0 1.0]} slab)))
    (is (nil? (geo/slab-hit {:origin [0.5 -0.5 -10.0] :dir [0.0 0.0 1.0]} slab)) "beside it")
    (is (nil? (geo/slab-hit {:origin [0.0 -1.5 -10.0] :dir [0.0 0.0 1.0]} slab)) "above it")
    (is (nil? (geo/slab-hit {:origin [0.0 -0.5 10.0] :dir [0.0 0.0 1.0]} slab)) "behind the ray")
    ;; looking down at 45 degrees onto the top rim: above the outline at the front
    ;; face, inside it at the back face
    (is (close? 0.5625 (geo/slab-hit {:origin [0.0 -1.5 -0.5] :dir [0.0 1.0 1.0]} slab)) "the top rim")
    (is (close? 9.9375 (geo/slab-hit {:origin [0.0 -0.5 10.0] :dir [0.0 0.0 -1.0]} slab)) "from behind, the back face"))
  (let [slab {:at [2.0 1.0] :yaw 90.0 :outline plate :thickness 0.125}]
    (is (close? (- 12.0 0.0625) (geo/slab-hit {:origin [-10.0 -0.5 1.2] :dir [1.0 0.0 0.0]} slab)) "turned to face -x")))

(deftest raised-slab-picking
  ;; the plate stands 1.0 high; raised 0.12 it spans y = -0.12 .. -1.12
  (let [slab {:at [0.0 0.0] :yaw 0.0 :outline plate :thickness 0.125}
        raised (assoc slab :base -0.12)
        top-strip {:origin [0.0 -1.06 -10.0] :dir [0.0 0.0 1.0]}
        bottom-strip {:origin [0.0 -0.06 -10.0] :dir [0.0 0.0 1.0]}]
    (is (close? (- 10.0 0.0625) (geo/slab-hit top-strip raised)) "the top strip of the raised slab")
    (is (nil? (geo/slab-hit top-strip slab)) "above the slab at rest")
    (is (nil? (geo/slab-hit bottom-strip raised)) "under the raised slab, where it stood")
    (is (close? (- 10.0 0.0625) (geo/slab-hit bottom-strip slab)))
    (is (close? 0.5625 (geo/slab-hit {:origin [0.0 -1.62 -0.5] :dir [0.0 1.0 1.0]} raised)) "the raised top rim")))

(deftest moves
  (is (= [0.0 0.0 0.0] (geo/move-point [0.0 0.0 0.0] [2.0 0.0 1.0] 0.3 0.0)))
  (is (close-v? [2.0 0.0 1.0] (geo/move-point [0.0 0.0 0.0] [2.0 0.0 1.0] 0.3 1.0)))
  (is (close-v? [1.0 -0.3 0.5] (geo/move-point [0.0 0.0 0.0] [2.0 0.0 1.0] 0.3 0.5)) "half way, at the top of the arc")
  (is (close-v? [1.0 -0.175 0.5] (geo/move-point [0.0 -0.35 0.0] [2.0 0.0 1.0] 0.0 0.5)) "a lifted piece comes down")
  (is (close? 0.0 (geo/ease-in-out 0.0))) (is (close? 1.0 (geo/ease-in-out 1.0))) (is (close? 0.5 (geo/ease-in-out 0.5)))
  (is (< (geo/ease-in-out 0.1) 0.1)))

(deftest toppling
  (is (= {:angle 0.0 :slide 0.0 :twist 0.0} (geo/topple-pose 1.1 0.0)))
  (let [{:keys [angle slide twist]} (geo/topple-pose 1.1 1.0)]
    (is (close? 90.0 angle) "lying flat") (is (close? -0.55 slide) "centred on its square")
    (is (close? 35.0 twist) "turned as it fell, so the fall sweeps sideways on screen"))
  (is (< 0.0 (:twist (geo/topple-pose 1.1 0.4)) 35.0))
  (let [angles (map #(:angle (geo/topple-pose 1.1 (/ % 100.0))) (range 101))]
    (is (every? #(<= 0.0 % 90.0) angles) "never through the board")
    (is (< (:angle (geo/topple-pose 1.1 0.3)) 30.0) "starts slowly, like a fall")
    (is (some #(< % 89.0) (drop 85 angles)) "a little settle after it lands")))
