(ns clechecs.ui.cutout-test
  (:require [clojure.test :refer [deftest is testing]]
            [clechecs.ui.cutout :as c])
  (:import (java.awt.image BufferedImage)))

(def pieces [:wK :wQ :wR :wB :wN :wP :bK :bQ :bR :bB :bN :bP])

(defn shoelace
  "Signed sum of x1*y2 - x2*y1 around the ring (negative = counter-clockwise on screen, y down)."
  [pts]
  (reduce + (map (fn [[x1 y1] [x2 y2]] (- (* x1 y2) (* x2 y1)))
                 pts (concat (rest pts) [(first pts)]))))

(defn poly-area [pts] (Math/abs (/ (shoelace pts) 2.0)))

(defn opaque-count [^BufferedImage img]
  (count (for [y (range (.getHeight img)) x (range (.getWidth img))
               :when (>= (bit-and 0xff (unsigned-bit-shift-right (.getRGB img x y) 24)) 128)] 1)))

(defn image-with
  "A w*h transparent image with the given [x y] pixels opaque."
  [w h opaque-pixels]
  (let [img (BufferedImage. w h BufferedImage/TYPE_INT_ARGB)]
    (doseq [[x y] opaque-pixels] (.setRGB img x y (unchecked-int 0xff000000)))
    img))

;; ---- helpers for geometry checks ----

(defn- orient [[ax ay] [bx by] [cx cy]]
  (Math/signum (double (- (* (- bx ax) (- cy ay)) (* (- by ay) (- cx ax))))))

(defn- on-seg? [[ax ay] [bx by] [px py]]
  (and (<= (min ax bx) px (max ax bx)) (<= (min ay by) py (max ay by))))

(defn- segs-meet? [a b c d]
  (let [o1 (orient a b c) o2 (orient a b d) o3 (orient c d a) o4 (orient c d b)]
    (or (and (not= o1 o2) (not= o3 o4) (not-any? zero? [o1 o2 o3 o4]))
        (and (zero? o1) (on-seg? a b c)) (and (zero? o2) (on-seg? a b d))
        (and (zero? o3) (on-seg? c d a)) (and (zero? o4) (on-seg? c d b)))))

(defn simple-polygon? [pts]
  (let [n (count pts) v (vec pts)
        edge (fn [i] [(v i) (v (mod (inc i) n))])]
    (and (= n (count (set pts)))
         (not-any? (fn [[i j]]
                     (and (> (- j i) 1) (not (and (zero? i) (= j (dec n))))
                          (apply segs-meet? (concat (edge i) (edge j)))))
                   (for [i (range n) j (range (inc i) n)] [i j])))))

;; ---- mesh helpers ----

(defn mesh-triangles
  "Vertex positions (as float vectors) of every triangle in a mesh map."
  [{:keys [points faces]}]
  (let [pts (vec points)
        pos (fn [i] [(pts (* 3 i)) (pts (+ 1 (* 3 i))) (pts (+ 2 (* 3 i)))])]
    (for [[a _ b _ cc _] (partition 6 (vec faces))] [(pos a) (pos b) (pos cc)])))

(defn closed-surface?
  "True when, after welding vertices by position, every undirected edge of the
  combined triangles of both meshes is used by exactly two triangles."
  [& meshes]
  (let [tris (mapcat mesh-triangles meshes)
        edges (for [[a b cc] tris e [[a b] [b cc] [cc a]]] (set e))]
    (and (seq tris)
         (every? #(= 2 %) (vals (frequencies edges))))))

(defn signed-volume
  "Divergence theorem: sum of a . (b x c) / 6 over the triangles. Positive when
  triangles are wound so the right-hand-rule normal points outward."
  [& meshes]
  (/ (reduce + (for [[[ax ay az] [bx by bz] [cx cy cz]] (mapcat mesh-triangles meshes)]
                 (+ (* ax (- (* by cz) (* bz cy)))
                    (* ay (- (* bz cx) (* bx cz)))
                    (* az (- (* bx cy) (* by cx))))))
     6.0))

(defn slab-of [pc]
  (let [img (c/piece-image pc) o (c/outline img)]
    (c/slab o {:width (.getWidth img) :height (.getHeight img) :scale 0.001 :thickness 0.125})))

;; ---- tests ----

(deftest art-is-present
  (is (= [386 780] ((juxt #(.getWidth %) #(.getHeight %)) (c/piece-image :wK))))
  (is (= [310 706] ((juxt #(.getWidth %) #(.getHeight %)) (c/piece-image :bN)))))

(deftest block-outline-uses-pixel-corners
  ;; pixels at columns 3-4, rows 5-7: corners run from (3,5) to (5,8)
  (let [o (c/outline (image-with 10 10 (for [x [3 4] y [5 6 7]] [x y])))]
    (is (= #{[3 5] [5 5] [5 8] [3 8]} (set o)))
    (is (= 4 (count o)))
    (is (neg? (shoelace o)))))

(deftest only-the-largest-component-is-outlined
  (let [o (c/outline (image-with 20 10 (concat (for [x (range 2 8) y (range 2 8)] [x y]) [[15 5]])))]
    (is (= 36.0 (poly-area o)))))

(deftest outlines
  (doseq [pc pieces :let [img (c/piece-image pc) o (c/outline img)]]
    (is (<= 20 (count o) 1500) (str pc))
    (is (< (Math/abs (- 1.0 (/ (poly-area o) (opaque-count img)))) 0.03) (str pc))
    (is (neg? (shoelace o)) (str pc " is counter-clockwise on screen"))))

(deftest outlines-are-simple-polygons
  (doseq [pc pieces]
    (is (simple-polygon? (c/outline (c/piece-image pc))) (str pc))))

(deftest triangulation-covers-the-outline
  (doseq [pc pieces :let [o (c/outline (c/piece-image pc)) ts (c/triangulate o)]]
    (is (= (- (count o) 2) (count ts)))
    (is (< (Math/abs (- 1.0 (/ (reduce + (map (fn [t] (poly-area (mapv o t))) ts)) (poly-area o)))) 0.005))))

(deftest slabs-are-closed
  (doseq [pc pieces :let [{:keys [face wall]} (slab-of pc)]]
    (is (closed-surface? face wall) (str pc))
    (is (every? #(<= % 1.0e-6) (take-nth 3 (rest (:points face)))) "nothing below the base")))

(deftest slab-layout
  (let [n (count (c/outline (c/piece-image :wN)))
        {:keys [face wall]} (slab-of :wN)]
    (is (= (* 2 n) (/ (count (:points face)) 3) (/ (count (:points wall)) 3)))
    (is (= (* 6 2 (- n 2)) (count (:faces face))) "front and back triangles, six ints each")
    (is (= (* 6 2 n) (count (:faces wall))) "two triangles per rim edge")
    (is (every? #(zero? (rem (count %) 3)) [(:points face) (:points wall)]))
    (is (zero? (rem (count (:tex-coords face)) 2)))
    (is (= [0.0 0.0] (mapv double (:tex-coords wall))) "wall has a single dummy tex-coord")
    (is (every? #(<= 0.0 % 1.0) (:tex-coords face)))))

(deftest slab-faces-point-outward
  (testing "convention check: a unit cube whose triangles have outward right-hand normals"
    (let [p (fn [x y z] [x y z])
          q [[0 0 0] [1 0 0] [1 1 0] [0 1 0] [0 0 1] [1 0 1] [1 1 1] [0 1 1]]
          quads [[0 3 2 1] [4 5 6 7] [0 1 5 4] [2 3 7 6] [0 4 7 3] [1 2 6 5]] ; each seen from outside is counter-clockwise
          tris (mapcat (fn [[a b cc d]] [[a b cc] [a cc d]]) quads)
          mesh {:points (float-array (mapcat identity q))
                :faces (int-array (mapcat (fn [t] (mapcat (fn [i] [i 0]) t)) tris))}]
      (is (< (Math/abs (- 1.0 (signed-volume mesh))) 1e-9))
      (is (closed-surface? mesh))))
  (testing "every piece's slab has positive (outward) signed volume, about area * thickness"
    (doseq [pc pieces :let [{:keys [face wall]} (slab-of pc)
                            img (c/piece-image pc)
                            expected (* (opaque-count img) 1e-6 0.125)
                            v (signed-volume face wall)]]
      (is (pos? v) (str pc))
      (is (< (Math/abs (- 1.0 (/ v expected))) 0.03) (str pc)))))

(deftest piece-outlines-are-traced-once
  ;; final review B11
  (is (= (c/outline (c/piece-image :wN)) (c/piece-outline :wN)))
  (is (identical? (c/piece-outline :wN) (c/piece-outline :wN))))

(deftest display-images
  (doseq [k ["K" "Q" "R" "B" "N" "P"]
          :let [w (keyword (str "w" k)) b (keyword (str "b" k))
                dw (c/display-image w) raw (c/piece-image w) bl (c/piece-image b)]]
    (is (identical? bl (c/display-image b)) "black pieces are shown as drawn")
    (is (= [(.getWidth raw) (.getHeight raw)] [(.getWidth dw) (.getHeight dw)]))
    (is (identical? dw (c/display-image w)) "built once")
    (testing "every pixel is the black drawing with colours swapped and alpha kept"
      (is (every? true?
                  (for [y (range 0 (.getHeight bl) 7) x (range 0 (.getWidth bl) 7)
                        :let [p (.getRGB bl x y) q (.getRGB dw x y)]]
                    (and (= (unsigned-bit-shift-right p 24) (unsigned-bit-shift-right q 24))
                         (= (bit-and 0xffffff q) (bit-and 0xffffff (bit-not p))))))))
    (testing "more dark ink than the thin original"
      (let [dark (fn [img] (count (for [y (range 0 (.getHeight img) 3) x (range 0 (.getWidth img) 3)
                                         :let [p (.getRGB img x y)]
                                         :when (and (> (unsigned-bit-shift-right p 24) 200)
                                                    (< (bit-and 0xff p) 80))] 1)))]
        (is (> (dark dw) (dark raw)))))))
