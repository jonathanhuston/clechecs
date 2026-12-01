(ns clechecs.ui.cutout
  "Pure geometry for the standing cutouts: turns a piece drawing into the mesh
  data of a die-cut slab. Image coordinates have x to the right and y down;
  outline points are pixel-corner coordinates. No JavaFX here, so it tests headless."
  (:require [clojure.java.io :as io])
  (:import (java.awt.image BufferedImage)
           (javax.imageio ImageIO)))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------- art

(def ^:private colour-names {\w "white" \b "black"})
(def ^:private kind-names {\K "king" \Q "queen" \R "rook" \B "bishop" \N "knight" \P "pawn"})

(defn- piece-resource [piece]
  (let [[col kind] (name piece)]
    (str "clechecs/pieces/" (colour-names col) "-" (kind-names kind) ".png")))

(def piece-image
  "(piece-image :wK) -> the piece's drawing as a BufferedImage (loaded once)."
  (memoize
   (fn [piece]
     (let [res (piece-resource piece)]
       (with-open [in (io/input-stream (or (io/resource res)
                                           (throw (ex-info "No such piece art" {:piece piece :resource res}))))]
         (ImageIO/read in))))))

(defn- swap-colours
  "A copy of img with every pixel's red, green and blue replaced by 255 minus
  their value and its alpha kept (non-premultiplied ARGB)."
  ^BufferedImage [^BufferedImage img]
  (let [w (.getWidth img) h (.getHeight img)
        argb (.getRGB img 0 0 w h nil 0 w)
        out (BufferedImage. w h BufferedImage/TYPE_INT_ARGB)]
    (dotimes [i (alength argb)]
      (aset argb i (unchecked-int (bit-xor (aget argb i) 0x00ffffff))))
    (.setRGB out 0 0 w h argb 0 w)
    out))

(def display-image
  "(display-image :wK) -> the picture shown for the piece. A black piece is shown
  as drawn; a white piece is shown as the black piece of its kind with black and
  white swapped, so both colours carry the black drawings' heavier line weight.
  The two drawings of a kind share one silhouette, so outlines still come from
  piece-image. Built once per piece."
  (memoize
   (fn [piece]
     (let [[col kind] (name piece)]
       (if (= \w col)
         (swap-colours (piece-image (keyword (str "b" kind))))
         (piece-image piece))))))

;; ---------------------------------------------------------------- mask

(def ^:private alpha-threshold 128)

(defn- flood!
  "Label the 8-connected opaque region containing pixel `seed` with `k`; returns its size."
  [^booleans raw ^ints label ^ints stack w h seed k]
  (aset label seed (int k))
  (aset stack 0 (int seed))
  (loop [sp 1, size 0]
    (if (zero? sp)
      size
      (let [p (long (aget stack (dec sp))) px (rem p w) py (quot p w)
            sp (long (loop [j 0, sp (dec sp)]
                 (if (= j 9)
                   sp
                   (let [nx (+ px (dec (rem j 3))) ny (+ py (dec (quot j 3)))
                         q (+ nx (* ny w))]
                     (if (and (< -1 nx w) (< -1 ny h) (aget raw q) (zero? (aget label q)))
                       (do (aset label q (int k)) (aset stack sp (int q))
                           (recur (inc j) (inc sp)))
                       (recur (inc j) sp))))))]
        (recur sp (inc size))))))

(defn- opaque-mask
  "boolean-array of w*h: alpha >= 128, restricted to the largest 8-connected component."
  ^booleans [^BufferedImage img]
  (let [w (.getWidth img) h (.getHeight img) n (* w h)
        raw (boolean-array n)
        label (int-array n)
        stack (int-array n)]
    (dotimes [y h]
      (dotimes [x w]
        (when (>= (bit-and 0xff (unsigned-bit-shift-right (.getRGB img x y) 24)) alpha-threshold)
          (aset raw (+ x (* y w)) true))))
    (let [best (some-> (loop [i 0, k 0, best nil]
                     (if (= i n)
                       best
                       (if (and (aget raw i) (zero? (aget label i)))
                         (let [k (inc k) size (flood! raw label stack w h i k)]
                           (recur (inc i) k (if (or (nil? best) (> size (second best))) [k size] best)))
                         (recur (inc i) k best)))) first)
          mask (boolean-array n)]
      (when best
        (dotimes [i n] (when (== (long best) (aget label i)) (aset mask i true))))
      mask)))

;; ---------------------------------------------------------------- trace

(defn- trace-boundary
  "Outer boundary of the mask as pixel-corner points, following the crack between
  inside and outside with the inside on the right. 8-connected. Returns only the
  corners where the direction changes, clockwise on screen (positive shoelace)."
  [^booleans mask w h]
  (let [inside? (fn [x y] (and (< -1 x w) (< -1 y h) (aget mask (+ x (* y w)))))
        first-px (loop [i 0] (cond (= i (* w h)) nil (aget mask i) i :else (recur (inc i))))]
    (when first-px
      (let [x0 (rem first-px w) y0 (quot first-px w)
            dxs [1 0 -1 0] dys [0 1 0 -1]]
        ;; direction 0 east, 1 south, 2 west, 3 north; we arrive at the start heading north
        (loop [x x0, y y0, d 3, acc []]
          (let [left? (case (int d)
                        0 (inside? x (dec y)) 1 (inside? x y)
                        2 (inside? (dec x) y) 3 (inside? (dec x) (dec y)))
                right? (case (int d)
                         0 (inside? x y) 1 (inside? (dec x) y)
                         2 (inside? (dec x) (dec y)) 3 (inside? x (dec y)))
                nd (long (cond left? (mod (+ d 3) 4) right? d :else (mod (inc d) 4)))
                acc (if (= nd d) acc (conj acc [x y]))
                nx (+ x (dxs nd)) ny (+ y (dys nd))]
            (if (and (= nx x0) (= ny y0))
              acc
              (recur nx ny nd acc))))))))

;; ---------------------------------------------------------------- simplify

(defn- dist-to-chord
  "Distance from p to the line through a and b (to a if a = b)."
  ^double [[ax ay] [bx by] [px py]]
  (let [ax (double ax) ay (double ay) dx (- (double bx) ax) dy (- (double by) ay) len (Math/hypot dx dy)]
    (if (zero? len)
      (Math/hypot (- (double px) ax) (- (double py) ay))
      (/ (Math/abs (- (* dx (- (double py) ay)) (* dy (- (double px) ax)))) len))))

(defn- farthest-from-chord
  "[index distance] of the vertex strictly between lo and hi (cyclic over v)
  farthest from the chord v[lo]-v[hi]; index is nil when there is none."
  [v lo hi]
  (let [n (count v) a (v (mod lo n)) b (v (mod hi n))]
    (reduce (fn [[bi bd] i] (let [d (dist-to-chord a b (v (mod i n)))] (if (> d bd) [i d] [bi bd])))
            [nil -1.0]
            (range (inc lo) hi))))

(defn- dp-between
  "Douglas-Peucker on the run lo..hi (indices may exceed n: cyclic); the indices
  kept strictly between lo and hi."
  [v lo hi eps]
  (let [[i d] (farthest-from-chord v lo hi)]
    (if (and i (> d eps))
      (concat (dp-between v lo i eps) [i] (dp-between v i hi eps))
      [])))

(defn- orient [[ax ay] [bx by] [cx cy]]
  (Long/signum (long (- (* (- bx ax) (- cy ay)) (* (- by ay) (- cx ax))))))

(defn- on-segment? [[ax ay] [bx by] [px py]]
  (and (<= (min ax bx) px (max ax bx)) (<= (min ay by) py (max ay by))))

(defn- segments-meet? [a b c d]
  (let [o1 (orient a b c) o2 (orient a b d) o3 (orient c d a) o4 (orient c d b)]
    (or (and (not= o1 o2) (not= o3 o4))
        (and (zero? o1) (on-segment? a b c)) (and (zero? o2) (on-segment? a b d))
        (and (zero? o3) (on-segment? c d a)) (and (zero? o4) (on-segment? c d b)))))

(defn- offending-edges
  "Positions (in kept) of edges that cross or touch a non-adjacent edge."
  [v kept]
  (let [m (count kept) n (count v)
        pt (fn [k] (v (kept (mod k m))))]
    (into #{}
          (mapcat (fn [[i j]] (when (segments-meet? (pt i) (pt (inc i)) (pt j) (pt (inc j))) [i j])))
          (for [i (range m) j (range (+ i 2) m) :when (not (and (zero? i) (= j (dec m))))] [i j]))))

(defn- simplify
  "Douglas-Peucker on the closed ring v with tolerance eps, split at vertex 0 and the
  vertex farthest from it. Any simplified edge that crosses or touches another is
  refined by restoring the original vertex farthest from it, until the result is a
  simple polygon (or no edge can be refined further)."
  [v eps]
  (let [n (count v)
        [x0 y0] (v 0)
        far (apply max-key (fn [i] (let [[x y] (v i)] (Math/hypot (- x x0) (- y y0)))) (range n))
        kept (vec (concat [0] (dp-between v 0 far eps) [far] (dp-between v far n eps)))
        ;; a tiny ring can collapse to a segment; keep a real polygon
        kept (if (and (< (count kept) 3) (>= n 3))
               (vec (sort (conj kept (first (farthest-from-chord v far n)))))
               kept)]
    (loop [kept kept]
      (let [m (count kept)
            fixes (into #{}
                        (keep (fn [i] (let [lo (kept i) hi (if (= (inc i) m) (+ n (kept 0)) (kept (inc i)))
                                            [fi _] (farthest-from-chord v lo hi)]
                                        (some-> fi (mod n)))))
                        (offending-edges v kept))]
        (if (empty? fixes)
          (mapv v kept)
          (recur (vec (sort (into (set kept) fixes)))))))))

(defn outline
  "The simplified closed outline of the pixels with alpha >= 128 (largest connected
  component, outer boundary only), as [[x y] ...] pixel-corner coordinates,
  counter-clockwise on screen (y down), Douglas-Peucker tolerance 1.0 px."
  [^BufferedImage img]
  (let [ring (trace-boundary (opaque-mask img) (.getWidth img) (.getHeight img))]
    (when ring
      ;; the trace is clockwise on screen; reverse it
      (vec (reverse (simplify (vec ring) 1.0))))))

(def piece-outline
  "(piece-outline :wN) -> (outline (piece-image :wN)), traced once per run."
  (memoize (fn [piece] (outline (piece-image piece)))))

;; ---------------------------------------------------------------- triangulate

(defn- cross
  "z of (b - a) x (c - a)."
  [^doubles xs ^doubles ys a b c]
  (let [a (long a) b (long b) c (long c)]
    (- (* (- (aget xs b) (aget xs a)) (- (aget ys c) (aget ys a)))
       (* (- (aget ys b) (aget ys a)) (- (aget xs c) (aget xs a))))))

(defn triangulate
  "Ear clipping of a simple polygon given as [[x y] ...] in either orientation.
  Returns n-2 triangles [i j k] of indices into the polygon, each listed in the
  polygon's own winding direction."
  [pts]
  (let [n (count pts)
        xs (double-array (map (comp double first) pts))
        ys (double-array (map (comp double second) pts))
        area2 (loop [i 0, s 0.0] (if (= i n) s (let [j (rem (inc i) n)]
                                                (recur (inc i) (+ s (- (* (aget xs i) (aget ys j)) (* (aget xs j) (aget ys i))))))))
        sign (if (neg? area2) -1.0 1.0)   ; multiply cross by this so convex corners are positive
        prev (int-array (map #(mod (dec %) n) (range n)))
        next (int-array (map #(mod (inc %) n) (range n)))
        convex? (fn [i] (pos? (* sign (cross xs ys (aget prev i) i (aget next i)))))
        flat? (fn [i] (zero? (cross xs ys (aget prev i) i (aget next i))))
        ear? (fn [i strict]
               (let [a (aget prev i) b (aget next i)]
                 (and (if strict (convex? i) (or (convex? i) (flat? i)))
                      ;; no other remaining vertex strictly inside triangle a-i-b
                      (loop [j (aget next b)]
                        (cond (== j a) true
                              (and (pos? (* sign (cross xs ys a i j)))
                                   (pos? (* sign (cross xs ys i b j)))
                                   (pos? (* sign (cross xs ys b a j)))) false
                              :else (recur (aget next j)))))))]
    (loop [remaining n, start 0, out (transient [])]
      (if (< remaining 3)
        (persistent! out)
        (let [ear (or (loop [i start, k 0] (cond (== k remaining) nil (ear? i true) i :else (recur (aget next i) (inc k))))
                      (loop [i start, k 0] (cond (== k remaining) nil (ear? i false) i :else (recur (aget next i) (inc k))))
                      (throw (ex-info "Could not triangulate polygon" {:remaining remaining})))
              a (aget prev ear) b (aget next ear)]
          (aset next a b) (aset prev b a)
          (recur (dec remaining) a (conj! out [a ear b])))))))

;; ---------------------------------------------------------------- slab

(defn slab
  "Mesh data (JavaFX TriangleMesh layout) for a die-cut slab of the outline.
  Pixel (px, py) maps to x = (px - w/2)s, y = (py - h)s (the image bottom at y = 0,
  up is negative y). Front vertices sit at z = -t/2, back vertices at z = +t/2.
  :face has the front and back triangles, u = px/w, v = py/h; :wall is the rim, with
  one dummy tex-coord. Triangles are wound so their right-hand normals point out of
  the slab: front faces -z, back faces +z."
  [outline {:keys [width height scale thickness]}]
  (let [n (count outline) w (double width) h (double height) s (double scale) hz (/ (double thickness) 2.0)
        coords (fn [z] (mapcat (fn [[px py]] [(* (- (double px) (/ w 2.0)) s) (* (- (double py) h) s) z]) outline))
        points #(float-array (concat (coords (- hz)) (coords hz)))
        tex (float-array (mapcat (fn [[px py]] [(/ (double px) w) (/ (double py) h)]) outline))
        ;; vertex i of the front is i, of the back n + i; its tex-coord is i
        v (fn [i] [i (mod i n)])
        front (map (fn [[a b c]] [a b c]) (triangulate outline))   ; outline order is screen-counter-clockwise
        back (map (fn [[a b c]] [(+ n a) (+ n c) (+ n b)]) front)
        wall (mapcat (fn [i] (let [j (mod (inc i) n)]
                               [[i (+ n i) j] [j (+ n i) (+ n j)]]))
                     (range n))]
    {:face {:points (points) :tex-coords tex
            :faces (int-array (mapcat (fn [t] (mapcat v t)) (concat front back)))}
     :wall {:points (points) :tex-coords (float-array [0 0])
            :faces (int-array (mapcat (fn [t] (mapcat (fn [i] [i 0]) t)) wall))}}))
