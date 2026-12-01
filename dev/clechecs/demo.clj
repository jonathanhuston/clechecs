(ns clechecs.demo
  "Renders the 3D board in a window, plays a scripted scenario on it through the
  component's public functions and pointer entry points, snapshots PNGs and exits.

  Run with `clojure -Srepro -M:dev -m clechecs.demo <scenario> <out-dir>`; each
  scenario writes <out-dir>/<scenario>-<moment>.png (a static view writes
  <out-dir>/<scenario>.png, or the given file if <out-dir> ends in .png) and
  prints what on-move was called with. `all` runs every scenario into <out-dir>.

  Static views: board, board-flipped, board-low, board-high, board-wide
  (1600 x 900), board-orbit (yaw 35).
  Interaction: drag, click, illegal, capture, castle, promote, topple, highlights,
  drag-accepted, capture-by-click, en-passant, interrupted, flip-and-back, input-off,
  second-press, held-then-input-off, position-mid-drag, topple-twice, superseded,
  highlights-off, highlights-off-repress, touch-move, raised-head-press,
  orbit-from-target-hidden, click-target-hidden, orbit-from-target-locked.

  The whole app (`clechecs.ui.app`), driven through app/dispatch! and the board's
  pointer entry points with a temporary prefs file, one scenario per run (`all`
  does not include them): app, app-promotion, app-mate, app-black, app-cvc,
  app-undo-while-thinking, app-resize, app-relaunch, app-captures, app-resync, app-huge-prefs,
  app-highlights-off, app-touch-move, app-quit
  (which runs a first app in a child JVM, app-quit-child). They snapshot the whole
  window to <out-dir>/<scenario>[-<moment>].png."
  (:require [clechecs.game :as game]
            [clechecs.position :as position]
            [clechecs.prefs :as prefs]
            [clechecs.engine :as engine]
            [clechecs.engine.levels :as levels]
            [clechecs.notation :as notation]
            [clechecs.ui.app :as app]
            [clechecs.ui.logic :as logic]
            [clechecs.ui.board3d :as board3d]
            [clechecs.ui.geometry :as geo]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (javafx.animation AnimationTimer)
           (javafx.application Platform)
           (javafx.beans.property DoubleProperty)
           (javafx.event Event)
           (javafx.geometry Point2D)
           (java.awt.image BufferedImage)
           (javafx.scene Node Parent Scene SnapshotParameters)
           (javafx.scene.control Button)
           (javafx.scene.image PixelFormat WritableImage)
           (javafx.scene.input KeyCode KeyEvent MouseButton MouseEvent)
           (javafx.scene.paint Color)
           (javafx.scene.transform Rotate Scale Translate)
           (javax.imageio ImageIO)
           (javafx.scene.layout StackPane)
           (javafx.stage Stage)))

(defn- set-view! [c k v] (.set ^DoubleProperty (k c) (double v)))
(defn- yaw [c] (.get ^DoubleProperty (:yaw c)))

(defn- board [fen] (:board (position/parse-fen fen)))
(def ^:private sq position/sq)
(defn- sq-name [s] (if s (position/sq-name s) "nil"))

;; ---------------------------------------------------------------- script steps
;; A step is [:wait ms], [:snap moment] or (fn [ctx]); ctx is {:c component :log atom}.

(defn- log! [{:keys [log]} & xs] (swap! log conj (str/join " " xs)))

(defn- at
  "Node-local pixel of square s's centre, raised dy pixels (negative is up)."
  [c s dy]
  (let [[x y] (board3d/square->screen c (sq s))] [x (+ (double y) (double dy))]))

(def ^:private piece-dy
  "Where to press a piece: a little above the centre of its square, on its slab."
  -15.0)

(defn- press [s & [dy]]
  (fn [{:keys [c]}] (let [[x y] (at c s (or dy piece-dy))] (board3d/pointer-press! c x y))))

(defn- release [s & [dy]]
  (fn [{:keys [c]}] (let [[x y] (at c s (or dy piece-dy))] (board3d/pointer-release! c x y))))

(defn- click [s & [dy]]
  (fn [ctx] ((press s dy) ctx) ((release s dy) ctx)))

(defn- drag-to
  "Move the pointer, button down, from where `from` was pressed to the centre of
  square `to` in 12 steps."
  [from to]
  (fn [{:keys [c]}]
    (let [[x0 y0] (at c from piece-dy) [x1 y1] (at c to 0.0)]
      (doseq [i (range 1 13) :let [f (/ i 12.0)]]
        (board3d/pointer-drag! c (+ x0 (* f (- x1 x0))) (+ y0 (* f (- y1 y0))))))))

(defn- drop-on [s] (release s 0.0))

(defn- animate [ctx payload]
  (board3d/animate-move! (:c ctx) payload
                         (fn []
                           (swap! (:finished ctx) inc)
                           (log! ctx "on-finished called")
                           (board3d/set-highlights! (:c ctx) {:last-move [(:from payload) (:to payload)]}))))

(defn- accept
  "A shell that accepts every move it is told of with this animation payload."
  [payload]
  (fn [ctx from to]
    (if to (animate ctx (assoc payload :from from :to to)) (board3d/snap-back! (:c ctx)))))

(defn- reject [ctx _ _] (board3d/snap-back! (:c ctx)))

;; ---------------------------------------------------------------- inspection
;; Read-only looks at the component's state, for printing evidence.

(defn- entry [c s] (get-in @(:state c) [:entries (sq s)]))
(defn- height [c s] (some-> ^Translate (:pos (entry c s)) .getY))
(defn- tip-angle [c s] (some-> ^Rotate (:tip (entry c s)) .getAngle))
(defn- where [c s]
  (when-let [^Translate p (:pos (entry c s))] (format "[%.3f %.3f %.3f]" (.getX p) (.getY p) (.getZ p))))

(defn- off-the-board
  "Squares whose piece is not resting on the board (lifted or floating)."
  [c]
  (vec (sort (keep (fn [[s e]] (when (not= 0.0 (.getY ^Translate (:pos e))) (sq-name s)))
                   (:entries @(:state c))))))

(defn- marks-shown
  "The squares whose marking quad is visible."
  [c]
  (vec (keep-indexed (fn [i ^Node v] (when (.isVisible v) (sq-name i))) (:mark-views c))))

(defn- offset
  "The piece on s: its base's x and z offset from the square's centre, and its height."
  [c s]
  (when-let [^Translate p (:pos (entry c s))]
    (let [[cx cz] (geo/square-center (sq s))]
      (format "offset [%.3f %.3f] height %.3f" (- (.getX p) (double cx)) (- (.getZ p) (double cz)) (.getY p)))))

(defn- on-move-count [{:keys [log]}] (count (filter #(str/starts-with? % "on-move") @log)))

(defn- mouse!
  "Fire a mouse event of `type` with `button` at square s through the board's real
  mouse handlers, while the primary button is (or is not) held down."
  [{:keys [c]} type button s primary-down?]
  (let [[x y] (at c s 0.0)
        ^Point2D p (.localToScene ^Node (board3d/node c) (double x) (double y))
        secondary? (= button MouseButton/SECONDARY)]
    (Event/fireEvent (:subscene c)
                     (MouseEvent. type (.getX p) (.getY p) (.getX p) (.getY p) button 1
                                  false false false false (boolean primary-down?) false secondary?
                                  false secondary? false nil))))

;; ---------------------------------------------------------------- scenarios

(defn- raised-head-point
  "A node-local pixel straight above square s's centre on screen, in the middle
  of the strip where the ray meets the slab of the (raised) piece on s as it is
  drawn but would miss it standing on the board, and the square under the ray
  is another one. Found from the projection; inspection only (private helpers)."
  [c s]
  (let [e (entry c s)
        y0 (double (.getY ^Translate (:pos e)))
        outline (:outline (#'board3d/piece-parts (:piece e)))
        [sx sy] (board3d/square->screen c (sq s))
        [x z] (geo/square-center (sq s))
        slab (fn [base] {:at [x z] :base base :yaw (yaw c) :thickness geo/slab-thickness :outline outline})
        strip (vec (for [k (range 0 4000) :let [py (- (double sy) (* 0.25 k))
                                                ray (#'board3d/ray-at c sx py)]
                         :when (and (geo/slab-hit ray (slab y0)) (nil? (geo/slab-hit ray (slab 0.0)))
                                    (not= (sq s) (#'board3d/square-at c sx py)))]
                     py))
        py (nth strip (quot (count strip) 2))
        ray (#'board3d/ray-at c sx py)]
    {:x sx :y py :at-rest (some? (geo/slab-hit ray (slab 0.0))) :raised (some? (geo/slab-hit ray (slab y0)))
     :square (sq-name (#'board3d/square-at c sx py))}))

(defn- orbit-from
  "Press on square s, drag 40 px to the right, release; log what happened."
  [s]
  (fn [{:keys [c] :as ctx}]
    (let [[x y] (at c s 0.0) y0 (yaw c)]
      (board3d/pointer-press! c x y)
      (log! ctx "pressed" s ": on-move calls" (on-move-count ctx))
      (doseq [i (range 1 11)] (board3d/pointer-drag! c (+ x (* 4.0 i)) y))
      (board3d/pointer-release! c (+ x 40.0) y)
      (log! ctx "dragged 40 px from" s "and released: on-move calls" (on-move-count ctx)
            "| camera yaw" (format "%.1f -> %.1f" y0 (yaw c))
            "| selected" (sq-name (:selected @(:state c)))))))

(def ^:private start-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
(def ^:private e4-d5 "rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
(def ^:private e4-e5 "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
(def ^:private queen-targets {"d1" #{"e2" "f3" "g4" "h5"}})
(def ^:private scholars-mate "r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4")

(defn- static [setup] {:static? true :steps [setup]})

(def scenarios
  "scenario -> {:size [w h] :fen :input :targets {sq #{sq}} or (fn [ctx from] -> #{sq})
  :respond (fn [ctx from to]) :on-touch (fn [ctx sq]) :steps [...]}; the steps run
  once the board is on screen. on-touch calls are logged only when :on-touch is given."
  {"board" (static (fn [_]))
   "board-flipped" (static (fn [{:keys [c]}] (board3d/set-flipped! c true)))
   "board-low" (static (fn [{:keys [c]}] (set-view! c :pitch geo/min-pitch)))
   "board-high" (static (fn [{:keys [c]}] (set-view! c :pitch geo/max-pitch)))
   "board-wide" (assoc (static (fn [_])) :size [1600 900])
   "board-orbit" (static (fn [{:keys [c]}] (set-view! c :yaw 35.0)))

   "drag" {:targets {"e2" #{"e3" "e4"}} :respond (accept {})
           :steps [(press "e2") (drag-to "e2" "e3") [:snap "lifted"]
                   (drag-to "e2" "e4") [:snap "held"]
                   (drop-on "e4") [:wait 500] [:snap "released"]]}

   "click" {:targets {"g1" #{"f3" "h3"}} :respond (accept {})
            :steps [(click "g1") [:snap "selected"]
                    (click "f3" 0.0) [:wait 100] [:snap "moving"] [:wait 400] [:snap "arrived"]]}

   "illegal" {:targets {"e2" #{"e3" "e4"}} :respond reject
              :steps [(press "e2") (drag-to "e2" "e5") [:snap "held"]
                      (drop-on "e5") [:wait 60] [:snap "gliding"] [:wait 400] [:snap "home"]]}

   "capture" {:fen e4-d5 :targets {"e4" #{"e5" "d5"}} :respond (accept {:captured-sq (sq "d5")})
              :steps [(press "e4") (drag-to "e4" "d5") [:snap "held"]
                      (drop-on "d5") [:wait 90] [:snap "capturing"] [:wait 400] [:snap "captured"]]}

   "castle" {:fen "r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4"
             :targets {"e1" #{"f1" "g1"}} :respond (accept {:rook {:from (sq "h1") :to (sq "f1")}})
             :steps [(click "e1") [:snap "selected"] (click "g1" 0.0)
                     [:wait 110] [:snap "moving"] [:wait 400] [:snap "castled"]]}

   "promote" {:fen "1k6/4P3/8/8/8/8/5PPP/6K1 w - - 0 1"
              :targets {"e7" #{"e8"}} :respond (accept {:promo :wN})
              :steps [(press "e7") (drag-to "e7" "e8") [:snap "held"]
                      (drop-on "e8") [:wait 120] [:snap "moving"] [:wait 400] [:snap "promoted"]]}

   "topple" {:fen scholars-mate :input #{}
             :steps [(fn [{:keys [c]}] (board3d/set-highlights! c {:last-move [(sq "h5") (sq "f7")] :check (sq "e8")}))
                     [:wait 50] [:snap "mate"]
                     (fn [{:keys [c]}] (board3d/topple-kings! c #{:black}))
                     [:wait 330] [:snap "falling"] [:wait 700] [:snap "fallen"]
                     (fn [{:keys [c]}] (board3d/topple-kings! c #{:white}))
                     [:wait 900] [:snap "both"]]}

   "highlights" {:fen scholars-mate :input #{:white}
                 :targets {"e4" #{"e5" "d5"}}
                 :steps [(fn [{:keys [c]}] (board3d/set-highlights! c {:last-move [(sq "h5") (sq "f7")] :check (sq "e8")
                                                                         :hint [(sq "b1") (sq "c3")]}))
                         [:wait 50] [:snap "light"]
                         (fn [{:keys [c]}]
                           (board3d/set-position! c (board "rnbqkb1r/ppp1pppp/5n2/3p4/4P3/2N5/PPPP1PPP/R1BQKBNR w KQkq - 2 3"))
                           (board3d/set-highlights! c {:last-move [(sq "g8") (sq "f6")] :check (sq "e1")
                                                       :hint [(sq "g1") (sq "f3")]}))
                         (click "e4") [:wait 50] [:snap "all-four"]]}

   "drag-accepted" {:targets {"e2" #{"e3" "e4"}}
                    :steps [(press "e2") (drag-to "e2" "e4") (drop-on "e4") [:snap "dropped"]
                            (fn [ctx] (animate ctx {:from (sq "e2") :to (sq "e4")}))
                            [:wait 90] [:snap "settling"] [:wait 400] [:snap "rest"]]}

   "capture-by-click" {:fen e4-d5 :targets {"e4" #{"e5" "d5"}} :respond (accept {:captured-sq (sq "d5")})
                       ;; the second click is on the d5 pawn's head, which on screen
                       ;; stands over d6: only picking the slab makes it d5
                       :steps [(click "e4") [:snap "selected"] (click "d5" -42.0)
                               [:wait 90] [:snap "capturing"] [:wait 400] [:snap "captured"]]}

   "en-passant" {:fen "rnbqkbnr/1pp1pppp/p7/3pP3/8/8/PPPP1PPP/RNBQKBNR w KQkq d6 0 3"
                 :targets {"e5" #{"e6" "d6"}} :respond (accept {:captured-sq (sq "d5")})
                 :steps [(press "e5") (drag-to "e5" "d6") [:snap "held"]
                         (drop-on "d6") [:wait 90] [:snap "capturing"] [:wait 400] [:snap "captured"]]}

   "interrupted" {:steps [(fn [ctx] (animate ctx {:from (sq "e2") :to (sq "e4")}))
                          [:wait 80]
                          ;; one step, so the move cannot finish between the two
                          (fn [{:keys [c] :as ctx}]
                            (board3d/snapshot! c (str (io/file (:out ctx) "interrupted-mid-move.png")))
                            (board3d/set-position! c (board "rnbqkbnr/pppppppp/8/8/3P4/8/PPP1PPPP/RNBQKBNR b KQkq - 0 1"))
                            (log! ctx "set-position! (1. d4) during the move"))
                          [:wait 600]
                          (fn [{:keys [finished] :as ctx}] (log! ctx "on-finished calls after 600 ms:" @finished))
                          [:snap "after"]]}

   "flip-and-back" {:steps [(fn [{:keys [c]}] (board3d/set-flipped! c true))
                            [:wait 300] (fn [{:keys [c] :as ctx}] (log! ctx "yaw half way out:" (format "%.1f" (yaw c))))
                            [:wait 500] (fn [{:keys [c] :as ctx}] (log! ctx "yaw flipped:" (yaw c)))
                            [:snap "flipped"]
                            (fn [{:keys [c]}] (board3d/set-flipped! c false))
                            [:wait 300] (fn [{:keys [c] :as ctx}] (log! ctx "yaw half way back:" (format "%.1f" (yaw c))))
                            [:wait 500] (fn [{:keys [c] :as ctx}] (log! ctx "yaw after flipping back:" (yaw c)))
                            [:snap "back"]]}

   "input-off" {:input #{} :targets {"e2" #{"e3" "e4"}} :respond (accept {})
                :steps [(click "e2") [:wait 50] [:snap "pressed"]
                        (fn [{:keys [c] :as ctx}] (log! ctx "yaw before dragging from e2:" (yaw c)))
                        (press "e2")
                        (fn [{:keys [c]}] (let [[x y] (at c "e2" piece-dy)] (board3d/pointer-drag! c (+ x 100.0) y)))
                        (fn [{:keys [c] :as ctx}] (log! ctx "yaw after dragging 100 px:" (yaw c)))
                        (release "e2") [:wait 50] [:snap "orbited"]]}

   "second-press" {:targets {"e2" #{"e3" "e4"} "e4" #{"e5"}} :respond (accept {})
                   :steps [(press "e2") (drag-to "e2" "e4")
                           (fn [{:keys [c] :as ctx}]
                             (let [[x y] (at c "a6" 0.0)] (board3d/pointer-press! c x y))
                             (log! ctx "after a second pointer-press! on a6: pressed" (sq-name (:sq (:press @(:state c))))
                                   "still dragging:" (boolean (:dragging? (:press @(:state c))))))
                           (fn [ctx]
                             (mouse! ctx MouseEvent/MOUSE_PRESSED MouseButton/SECONDARY "h6" true)
                             (mouse! ctx MouseEvent/MOUSE_RELEASED MouseButton/SECONDARY "h6" true)
                             (log! ctx "after a right-click on h6 through the mouse handlers: still dragging:"
                                   (boolean (:dragging? (:press @(:state (:c ctx)))))
                                   "on-move calls:" (on-move-count ctx)))
                           [:snap "during"]
                           (drop-on "e4") [:wait 500]
                           (fn [{:keys [c] :as ctx}]
                             (log! ctx "on-move calls:" (on-move-count ctx) "| e4 pawn height:" (height c "e4")
                                   "| off the board:" (off-the-board c)))
                           [:snap "after"]
                           (fn [{:keys [c] :as ctx}]
                             ;; with no press in progress, so only the button filter can stop it
                             ;; (e4 has a target, so a primary click there would select it)
                             (mouse! ctx MouseEvent/MOUSE_PRESSED MouseButton/SECONDARY "e4" false)
                             (mouse! ctx MouseEvent/MOUSE_RELEASED MouseButton/SECONDARY "e4" false)
                             (log! ctx "after a right-click on e4 with no drag: selected" (sq-name (:selected @(:state c))))
                             (mouse! ctx MouseEvent/MOUSE_PRESSED MouseButton/PRIMARY "e4" false)
                             (mouse! ctx MouseEvent/MOUSE_RELEASED MouseButton/PRIMARY "e4" false)
                             (log! ctx "after a left-click on e4 through the same path: selected" (sq-name (:selected @(:state c)))))]}

   "held-then-input-off" {:targets {"e2" #{"e3" "e4"}}
                          :steps [(press "e2") (drag-to "e2" "e4") (drop-on "e4")
                                  (fn [{:keys [c] :as ctx}]
                                    (log! ctx "dropped at" (where c "e2"))
                                    (board3d/set-input! c #{}))
                                  [:wait 300]
                                  (fn [{:keys [c] :as ctx}]
                                    (log! ctx "300 ms after set-input! #{}, just before animate-move!:" (where c "e2")))
                                  [:snap "waiting"]
                                  (fn [ctx] (animate ctx {:from (sq "e2") :to (sq "e4")}))
                                  [:wait 500]
                                  (fn [{:keys [c] :as ctx}]
                                    (log! ctx "after the move: e4 at" (where c "e4") "| off the board:" (off-the-board c)))
                                  [:snap "after"]]}

   "position-mid-drag" {:targets {"e2" #{"e3" "e4"}} :respond (accept {})
                        :steps [(press "e2") (drag-to "e2" "e4") [:snap "dragging"]
                                (fn [{:keys [c] :as ctx}]
                                  (board3d/set-position! c (:board position/start))
                                  (log! ctx "set-position! (start) during the drag"))
                                (drop-on "e4")
                                (fn [ctx] ((drag-to "e2" "e5") ctx))
                                [:wait 300]
                                (fn [{:keys [c] :as ctx}]
                                  (log! ctx "after release: on-move calls:" (on-move-count ctx)
                                        "| e2 at" (where c "e2") "| off the board:" (off-the-board c)))
                                [:snap "after"]]}

   "topple-twice" {:fen scholars-mate :input #{}
                   :steps [(fn [{:keys [c]}] (board3d/topple-kings! c #{:black}))
                           [:wait 250]
                           (fn [{:keys [c] :as ctx}]
                             (log! ctx "black king tip at 250 ms:" (format "%.1f" (tip-angle c "e8")))
                             (board3d/topple-kings! c #{:black :white}))
                           [:wait 900]
                           (fn [{:keys [c] :as ctx}]
                             (log! ctx "after both: black tip" (tip-angle c "e8") "white tip" (tip-angle c "e1"))
                             (board3d/topple-kings! c #{:black :white}))
                           [:wait 250]
                           (fn [{:keys [c] :as ctx}]
                             (log! ctx "250 ms after toppling them again: black tip" (tip-angle c "e8") "white tip" (tip-angle c "e1")))
                           [:snap "fallen"]
                           (fn [{:keys [c] :as ctx}]
                             (board3d/set-position! c (board scholars-mate))
                             (log! ctx "after set-position!: black tip" (tip-angle c "e8") "white tip" (tip-angle c "e1")))
                           [:wait 50] [:snap "stood-up"]]}

   "superseded" {:steps [(fn [ctx]
                           (board3d/animate-move!
                            (:c ctx) {:from (sq "e2") :to (sq "e4")}
                            (fn []
                              (log! ctx "on-finished e2-e4; starting g1-f3 from inside it")
                              (board3d/animate-move! (:c ctx) {:from (sq "g1") :to (sq "f3")}
                                                     #(log! ctx "on-finished g1-f3")))))
                         [:wait 60]
                         (fn [ctx]
                           (log! ctx "starting d2-d4 while e2-e4 runs")
                           (board3d/animate-move! (:c ctx) {:from (sq "d2") :to (sq "d4")}
                                                  #(log! ctx "on-finished d2-d4"))
                           (log! ctx "animate-move! d2-d4 returned"))
                         [:wait 800]
                         (fn [{:keys [c] :as ctx}]
                           (log! ctx "pieces on e4 d4 f3:" (mapv #(:piece (entry c %)) ["e4" "d4" "f3"])
                                 "| off the board:" (off-the-board c)
                                 "| move running:" (some? (:move @(:state c)))))
                         [:snap "after"]]}

   "highlights-off"
   {:targets {"g1" #{"f3" "h3"}}
    ;; a shell with highlights off: it plays the move and marks nothing
    :respond (fn [{:keys [c] :as ctx} from to]
               (log! ctx "the mover starts at height" (format "%.3f" (height c (sq-name from))))
               (board3d/animate-move! c {:from from :to to} #(log! ctx "on-finished called")))
    :steps [(fn [{:keys [c]}] (board3d/set-show-targets! c false))
            (click "g1") [:wait 200] [:snap "selected"]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "selected g1: height" (format "%.3f" (height c "g1")) "| marks shown:" (marks-shown c)
                    "| blob y" (.getY ^Translate (:blob-pos (entry c "g1"))))
              (board3d/set-show-targets! c true))
            [:wait 200]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "targets shown again: g1 height" (format "%.3f" (height c "g1")) "| marks shown:" (marks-shown c))
              (board3d/set-show-targets! c false))
            [:wait 200]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "hidden again: g1 height" (format "%.3f" (height c "g1")) "| marks shown:" (marks-shown c)))
            (click "f3" 0.0) [:wait 500] [:snap "moved"]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "after the move: f3 height" (format "%.3f" (height c "f3")) "| off the board:" (off-the-board c)
                    "| marks shown:" (marks-shown c)))
            (click "e2") [:wait 200]
            (fn [{:keys [c] :as ctx}] (log! ctx "pressed e2 (no targets): off the board:" (off-the-board c)))]}

   "highlights-off-repress"
   {:targets {"e2" #{"e3" "e4"}} :respond reject
    :steps [(fn [{:keys [c]}] (board3d/set-show-targets! c false))
            (press "e2") (drag-to "e2" "e5") (drop-on "e5")
            [:wait 40]
            (fn [{:keys [c] :as ctx}] (log! ctx "40 ms into the glide home: e2" (offset c "e2")))
            (click "e2")
            (fn [{:keys [c] :as ctx}] (log! ctx "re-pressed e2: selected" (sq-name (:selected @(:state c))) "|" (offset c "e2")))
            [:wait 400] [:snap "selected"]
            (fn [{:keys [c] :as ctx}] (log! ctx "re-press settled: e2" (offset c "e2")))
            (click "d5" 0.0) [:wait 400] [:snap "deselected"]
            (fn [{:keys [c] :as ctx}] (log! ctx "deselected: selected" (sq-name (:selected @(:state c))) "| e2" (offset c "e2")))]}

   "touch-move"
   ;; the scenario plays the shell with Touch-Move on: the first piece taken hold
   ;; of is locked, and from then on every other piece has no targets
   (let [legal {"e2" #{"e3" "e4"} "g1" #{"f3" "h3"}}
         selected (fn [c] (sq-name (:selected @(:state c))))
         locked (fn [c] (sq-name (get-in @(:state c) [:lock :sq])))]
     {:targets (fn [{:keys [touched]} from]
                 (if (and @touched (not= from @touched)) #{} (set (map sq (legal (sq-name from))))))
      :on-touch (fn [{:keys [c touched]} s]
                  (when-not @touched (reset! touched s) (board3d/lock-selection! c s)))
      :respond (fn [{:keys [c touched] :as ctx} from to]
                 (if to
                   (do (reset! touched nil)
                       (board3d/lock-selection! c nil)
                       (animate ctx {:from from :to to}))
                   (board3d/snap-back! c)))
      :steps [(click "e2") [:wait 200] [:snap "touched"]
              (fn [{:keys [c] :as ctx}]
                (log! ctx "clicked e2: on-touch calls" @(:touches ctx) "| selected" (selected c) "| locked" (locked c)
                      "| marks shown:" (marks-shown c)))
              (click "g1")
              (fn [{:keys [c] :as ctx}]
                (log! ctx "pressed g1: targets returned" (pr-str (mapv sq-name (sort @(:last-targets ctx))))
                      "for" (sq-name @(:last-asked ctx)) "| on-touch calls" @(:touches ctx)
                      "| selected" (selected c) "| marks shown:" (marks-shown c)))
              (fn [{:keys [c] :as ctx}]
                (let [[x y] (at c "d5" 0.0) y0 (yaw c)]
                  (board3d/pointer-press! c x y)
                  (board3d/pointer-drag! c (+ x 40.0) y)
                  (board3d/pointer-release! c (+ x 40.0) y)
                  (log! ctx "pressed and dragged on empty d5: camera yaw" (format "%.1f -> %.1f" y0 (yaw c))
                        "| selected" (selected c) "| locked" (locked c) "| marks shown:" (marks-shown c))
                  (set-view! c :yaw y0)))
              (press "e2") (drag-to "e2" "e5") (drop-on "e5")
              [:wait 400] [:snap "dropped"]
              (fn [{:keys [c] :as ctx}]
                (log! ctx "dropped on e5: on-touch calls" @(:touches ctx) "| selected" (selected c) "| locked" (locked c)
                      "| e2" (offset c "e2") "| marks shown:" (marks-shown c)))
              (click "e4" 0.0) [:wait 500] [:snap "moved"]
              (fn [{:keys [c] :as ctx}]
                (log! ctx "clicked e4: pieces on e2 e4" (mapv #(:piece (entry c %)) ["e2" "e4"])
                      "| selected" (selected c) "| locked" (locked c) "| marks shown:" (marks-shown c)
                      "| on-finished calls" @(:finished ctx)))]})

   "raised-head-press"
   ;; targets hidden: the clicked e2 pawn stands raised; a press on the top strip
   ;; of the drawn pawn, where the slab at rest would end and e3 shows behind it
   {:targets {"e2" #{"e3" "e4"}} :respond reject
    :steps [(fn [{:keys [c]}] (board3d/set-show-targets! c false))
            (click "e2") [:wait 250]
            (fn [{:keys [c] :as ctx}]
              (let [{:keys [x y at-rest raised square]} (raised-head-point c "e2")]
                (log! ctx "e2 raised: height" (format "%.3f" (height c "e2")) "| pressing" (format "%.1f" y)
                      "px, above where the slab at rest ends:" (str "slab at rest hit " at-rest ",")
                      "raised slab hit" raised "| square under it" square)
                (board3d/pointer-press! c x y)
                (board3d/pointer-release! c x y)
                (log! ctx "after press and release there: on-move calls" (on-move-count ctx)
                      "| selected" (sq-name (:selected @(:state c))))))
            [:wait 250]
            (fn [{:keys [c] :as ctx}] (log! ctx "settled: e2" (offset c "e2")))]}

   "orbit-from-target-hidden"
   {:fen e4-e5 :targets queen-targets :respond (accept {})
    :steps [(fn [{:keys [c]}] (board3d/set-show-targets! c false))
            (click "d1") [:wait 200]
            (orbit-from "f3")]}

   "click-target-hidden"
   {:fen e4-e5 :targets queen-targets :respond (accept {})
    :steps [(fn [{:keys [c]}] (board3d/set-show-targets! c false))
            (click "d1") [:wait 200]
            (press "f3" 0.0)
            (fn [{:keys [c] :as ctx}]
              (log! ctx "pressed f3: on-move calls" (on-move-count ctx) "| selected" (sq-name (:selected @(:state c)))))
            (release "f3" 0.0)
            (fn [ctx] (log! ctx "released f3 without dragging: on-move calls" (on-move-count ctx)))
            [:wait 500] [:snap "moved"]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "after the move: piece on f3" (:piece (entry c "f3")) "| off the board:" (off-the-board c)))]}

   "orbit-from-target-locked"
   {:fen e4-e5 :targets queen-targets :respond (accept {})
    :steps [(fn [{:keys [c]}] (board3d/lock-selection! c (sq "d1")))
            [:wait 50]
            (fn [{:keys [c] :as ctx}]
              (log! ctx "locked d1: selected" (sq-name (:selected @(:state c))) "| marks shown:" (marks-shown c)))
            (orbit-from "f3")
            (fn [{:keys [c] :as ctx}]
              (log! ctx "locked" (sq-name (get-in @(:state c) [:lock :sq])) "| marks shown:" (marks-shown c)))]}})

;; ---------------------------------------------------------------- driver

(defn- run-steps!
  "Run the steps one per pulse (waits in between), then (done)."
  [ctx steps out-file done]
  (let [queue (atom (seq steps))
        not-before (atom 0)]
    (.start (proxy [AnimationTimer] []
              (handle [now]
                (when (>= (long now) (long @not-before))
                  (if-let [step (first @queue)]
                    (try
                      (swap! queue rest)
                      (reset! not-before 0)
                      (cond
                        (fn? step) (step ctx)
                        (= :wait (first step)) (reset! not-before (+ (long now) (* 1000000 (long (second step)))))
                        (= :snap (first step)) (let [f (out-file (second step))]
                                                 (board3d/snapshot! (:c ctx) f)
                                                 (log! ctx "wrote" f)))
                      (catch Throwable t
                        (.printStackTrace t)
                        (Platform/exit)
                        (System/exit 1)))
                    (do (.stop ^AnimationTimer this)
                        (done)))))))))

(defn- after-frames!
  "Call f on the FX thread once `ready?` has held for n consecutive pulses."
  [n ready? f]
  (let [count (atom 0)]
    (.start (proxy [AnimationTimer] []
              (handle [_]
                (if (ready?) (swap! count inc) (reset! count 0))
                (when (>= @count n)
                  (.stop ^AnimationTimer this)
                  (f)))))))

(defn- run-scenario!
  "Show the scenario's board, run its steps, print its log, close it, then (done)."
  [scenario out done]
  (let [{:keys [size fen input targets respond on-touch steps static?] :or {size [1180 860] input #{:white}}} (scenarios scenario)
        [w h] size
        log (atom [])
        ctx-ref (atom nil)
        targets-asked (atom 0)
        c (board3d/create {:on-move (fn [from to]
                                      (let [ctx @ctx-ref]
                                        (log! ctx "on-move" (sq-name from) (sq-name to))
                                        (when respond (respond ctx from to))))
                           :on-touch (fn [s]
                                       (let [ctx @ctx-ref]
                                         (swap! (:touches ctx) inc)
                                         (when on-touch
                                           (log! ctx "on-touch" (sq-name s))
                                           (on-touch ctx s))))
                           :targets (fn [from]
                                      (swap! targets-asked inc)
                                      (let [ctx @ctx-ref
                                            ts (if (fn? targets)
                                                 (targets ctx from)
                                                 (set (map sq (get targets (sq-name from)))))]
                                        (reset! (:last-asked ctx) from)
                                        (reset! (:last-targets ctx) ts)
                                        ts))})
        ctx {:c c :log log :finished (atom 0) :out out
             :touches (atom 0) :touched (atom nil) :last-asked (atom nil) :last-targets (atom nil)}
        stage (Stage.)
        out-file (fn [moment]
                   (cond
                     (and static? (str/ends-with? out ".png")) out
                     moment (str (io/file out (str scenario "-" moment ".png")))
                     :else (str (io/file out (str scenario ".png")))))]
    (reset! ctx-ref ctx)
    (board3d/set-position! c (if fen (board fen) (:board position/start)))
    (board3d/set-input! c input)
    (.setScene stage (Scene. ^Parent (StackPane. (into-array javafx.scene.Node [(board3d/node c)])) (double w) (double h)))
    (.setTitle stage "Cléchecs demo")
    (.show stage)
    (after-frames! 20 (constantly true)
                   (fn []
                     (run-steps! ctx steps out-file
                                 (fn []
                                   ;; static views wait for any camera swing to settle first
                                   (let [finish (fn []
                                                  (when (and targets (not static?))
                                                    (when (zero? @targets-asked) (log! ctx "targets never asked"))
                                                    (when-not (some #(str/starts-with? % "on-move") @log) (log! ctx "on-move never called")))
                                                  (doseq [line @log] (println (str scenario ": " line)))
                                                  (.close stage)
                                                  (done))]
                                     (if static?
                                       (after-frames! 20 #(nil? @(:anim c))
                                                      (fn [] (board3d/snapshot! c (out-file nil)) (finish)))
                                       (finish)))))))))

(defn- quit! [status]
  (Platform/exit)
  (System/exit status))

;; ---------------------------------------------------------------- app scenarios
;; Steps: [:wait ms], [:until label pred timeout-ms], [:snap moment], (fn [ctx]).
;; ctx: {:app app-map :c board :log atom :out dir :scenario name}.

(defn- logic-state [{:keys [app]}] (:logic @(:state app)))
(defn- moves-played [ctx] (count (:moves (:game (logic-state ctx)))))
(defn- stage-of ^Stage [{:keys [app]}] @(:stage app))

(defn- idle?
  "Nothing moving: no search, no piece animation, no camera swing."
  [ctx]
  (let [s (logic-state ctx)]
    (and (not (:thinking? s)) (not (:animating? s)) (nil? @(:anim (:c ctx))))))

(defn- snap-window!
  "Write the whole window's content to file as a PNG at the screen's scale."
  [ctx file]
  (let [st (stage-of ctx)
        root (.getRoot (.getScene st))
        s (.getOutputScaleX st)
        ^WritableImage img (.snapshot root (doto (SnapshotParameters.)
                                             (.setTransform (Scale. s s))
                                             (.setFill Color/BLACK))
                                      nil)
        w (int (.getWidth img)) h (int (.getHeight img))
        px (int-array (* w h))
        _ (.getPixels (.getPixelReader img) 0 0 w h (PixelFormat/getIntArgbInstance) px 0 w)
        out (BufferedImage. w h BufferedImage/TYPE_INT_ARGB)]
    (.setRGB out 0 0 w h px 0 w)
    (io/make-parents (io/file file))
    (ImageIO/write out "png" (io/file file))))

(defn- dispatching [event] (fn [_] (app/dispatch! event)))

(defn- log-title-and-moves [ctx]
  (let [s (logic-state ctx)]
    (log! ctx "title:" (pr-str (.getTitle (stage-of ctx))))
    (log! ctx "move list:" (pr-str (mapv #(str/join " " %) (logic/move-rows s))))))

(defn- search-threads []
  (count (filter #(and (= "clechecs-search" (.getName ^Thread %)) (.isAlive ^Thread %))
                 (keys (Thread/getAllStackTraces)))))

(defn- fire-press!
  "A primary mouse press on node (at its top-left corner)."
  [^Node node]
  (let [^Point2D p (.localToScene node 2.0 2.0)]
    (Event/fireEvent node (MouseEvent. MouseEvent/MOUSE_PRESSED (.getX p) (.getY p) (.getX p) (.getY p)
                                       MouseButton/PRIMARY 1 false false false false true false false
                                       false false false nil))))

(defn- lookup ^Node [ctx selector] (.lookup (.getScene (stage-of ctx)) selector))

(defn- drag-pawn [from to]
  [(press from) (drag-to from to) (drop-on to)
   [:until "the promotion chooser" #(some? (:pending-promotion (logic-state %))) 2000]
   [:wait 150]])

(defn- piece-on [ctx s] (get-in (game/position (:game (logic-state ctx))) [:board (sq s)]))

(def ^:private legals-mate
  "[Event \"Légal's mate\"]\n\n1. e4 e5 2. Nf3 d6 3. Bc4 Bg4 4. Nc3 g6 5. Nxe5 Bxd1 6. Bxf7+ Ke7 7. Nd5# 1-0\n")

(def ^:private save-count (atom 0))

(defn- file-text [f] (if (.exists (io/file f)) (pr-str (slurp f)) "(no file yet)"))

(defn- trade-game
  "A Human vs. Human game played by a fixed-seed script that takes the most
  valuable piece it can at every move (else a random move), never ending the game,
  until both queens and at least 11 pieces of each side are gone (or 400 plies)."
  []
  (let [rng (java.util.Random. 7)
        value {\Q 9 \R 5 \B 3 \N 3 \P 1 \K 0}]
    (loop [g (game/new-game {}) ply 0]
      (let [taken (game/captured g)]
        (if (or (>= ply 400)
                (and (every? #(>= (count %) 11) (vals taken))
                     (some #{:wQ} (:white taken)) (some #{:bQ} (:black taken))))
          g
          (let [pos (game/position g)
                gains (fn [m] (if-let [v (get-in pos [:board (:to m)])] (value (second (name v))) -1))
                ms (->> (engine/legal-moves pos)
                        (filter #(nil? (game/result (game/play g %))))
                        (sort-by #(- (gains %))))
                best (first ms)]
            (if-not best
              g
              (recur (game/play g (if (pos? (gains best)) best (nth ms (.nextInt rng (count ms))))) (inc ply)))))))))

(defn- tray-report [ctx]
  (let [trays (vec (.lookupAll (.getRoot (.getScene (stage-of ctx))) ".tray"))
        moves (.lookup (.getRoot (.getScene (stage-of ctx))) ".move-list")]
    (doseq [^javafx.scene.layout.FlowPane t trays]
      (let [kids (.getChildren t)
            bottom (reduce max 0.0 (map #(.getMaxY (.getBoundsInParent ^Node %)) kids))]
        (log! ctx "tray:" (count kids) "pieces, height" (.getHeight t)
              "| lowest piece bottom" (format "%.1f" bottom) "| fits:" (<= bottom (.getHeight t)))))
    (log! ctx "move list y" (.getMinY (.getBoundsInParent ^Node moves)) "height" (.getHeight ^javafx.scene.layout.Region moves))))

(def ^:private think-call-ms (atom []))

(def app-scenarios
  {"app" {:steps [(dispatching {:type :board-move :from 12 :to 28})
                  [:until "the engine's reply" #(and (= 2 (moves-played %)) (idle? %)) 15000]
                  [:wait 150] [:snap nil]
                  log-title-and-moves
                  (fn [ctx] (log! ctx "levels/choose-async calls on the JavaFX thread took (ms):" (pr-str @think-call-ms)))
                  tray-report]}

   "app-highlights-off"
   {:steps [(dispatching {:type :set-highlights :on? false})
            (dispatching {:type :board-move :from 12 :to 28})
            [:until "the engine's reply" #(and (= 2 (moves-played %)) (idle? %)) 15000]
            [:wait 150] [:snap nil]
            log-title-and-moves
            (fn [ctx] (log! ctx "menu-state:" (pr-str (logic/menu-state (logic-state ctx)))
                            "| toggles:" (pr-str (logic/toggles (logic-state ctx)))))
            (fn [{:keys [c] :as ctx}] (log! ctx "board highlights:" (pr-str (:highlights @(:state c)))
                                            "| show-targets?" (:show-targets? @(:state c))
                                            "| marks shown:" (marks-shown c)))
            [:wait 1200]
            (fn [ctx] (log! ctx "prefs file:" (file-text (:prefs-file ctx))))]}

   "app-touch-move"
   (let [touched (fn [ctx] (sq-name (:touched (logic-state ctx))))
         report (fn [what] (fn [{:keys [c] :as ctx}]
                             (log! ctx what "-> touched" (touched ctx) "| board selected" (sq-name (:selected @(:state c)))
                                   "| locked" (sq-name (get-in @(:state c) [:lock :sq])) "| moves" (moves-played ctx))))]
     {:steps [(dispatching {:type :set-touch-move :on? true})
              (fn [ctx] (log! ctx "toggles:" (pr-str (logic/toggles (logic-state ctx)))))
              (report "Touch-Move on")
              (click "e2") [:wait 200] [:snap "touched"]
              (report "clicked e2")
              (fn [{:keys [c] :as ctx}] (log! ctx "marks shown:" (marks-shown c)))
              (click "g1")
              (report "clicked g1")
              (press "g1") (drag-to "g1" "f3") (drop-on "f3")
              (report "dragged g1 to f3")
              (click "e4" 0.0)
              [:until "the move" #(= 1 (moves-played %)) 2000]
              (report "clicked e4")
              [:until "the engine's reply" #(and (= 2 (moves-played %)) (idle? %)) 15000]
              (dispatching {:type :new-game})
              (dispatching {:type :set-highlights :on? false})
              [:until "the new game" idle? 3000]
              (report "new game, highlights off")
              (click "e2") [:wait 300] [:snap "raised"]
              (report "clicked e2")
              (fn [{:keys [c] :as ctx}] (log! ctx "e2" (offset c "e2") "| marks shown:" (marks-shown c)))
              (click "g1")
              (report "clicked g1")
              (fn [{:keys [c] :as ctx}] (log! ctx "e2" (offset c "e2") "| g1" (offset c "g1")))
              (press "e2") (drag-to "e2" "e4") (drop-on "e4")
              [:until "the move" #(= 1 (moves-played %)) 2000]
              (report "dragged e2 to e4")
              [:until "the engine's reply" #(and (= 2 (moves-played %)) (idle? %)) 15000]
              log-title-and-moves
              [:wait 1200]
              (fn [ctx] (log! ctx "prefs file:" (file-text (:prefs-file ctx))))]})

   "app-captures"
   {:steps [(fn [_] (app/dispatch! {:type :new-game :mode :human-vs-human}))
            (fn [_] (app/dispatch! {:type :open-pgn :text (notation/pgn (trade-game) "2026.11.30")}))
            [:until "the position" idle? 3000]
            [:wait 300] [:snap nil]
            (fn [ctx] (log! ctx "captured:" (pr-str (game/captured (:game (logic-state ctx))))
                            "| plies:" (moves-played ctx) "| title:" (pr-str (.getTitle (stage-of ctx)))))
            tray-report]}

   "app-resync"
   {:steps [(fn [ctx]
              ;; the next animate-move! throws, as a shell bug might
              (let [real board3d/animate-move! armed (atom true)]
                (alter-var-root #'board3d/animate-move!
                                (constantly (fn [c m f]
                                              (if (compare-and-set! armed true false)
                                                (throw (ex-info "demo: animate-move! fails once" {}))
                                                (real c m f)))))
                (log! ctx "animate-move! will throw once")))
            (press "e2") (drag-to "e2" "e4") (drop-on "e4")
            (fn [{:keys [c] :as ctx}]
              (let [s (logic-state ctx)]
                (log! ctx "right after the failed move: animating?" (:animating? s) "| thinking?" (:thinking? s)
                      "| e4 piece at" (where c "e4") "| off the board:" (off-the-board c))))
            [:until "the engine's reply" #(and (= 2 (moves-played %)) (idle? %)) 15000]
            log-title-and-moves
            (fn [{:keys [c] :as ctx}] (log! ctx "board input now:" (pr-str (:input @(:state c)))))]}

   "app-quit"
   {:before (fn [prefs-file]
              ;; a first run, in its own JVM, sets the level and quits through Platform/exit
              (let [bean (java.lang.management.ManagementFactory/getRuntimeMXBean)
                    cmd (concat [(str (System/getProperty "java.home") "/bin/java")]
                                (.getInputArguments bean)
                                ["-cp" (System/getProperty "java.class.path")
                                 "clojure.main" "-m" "clechecs.demo" "app-quit-child" (str prefs-file)])
                    proc (.start (.inheritIO (ProcessBuilder. ^java.util.List (vec cmd))))
                    done? (.waitFor proc 60 java.util.concurrent.TimeUnit/SECONDS)]
                (println "app-quit: first run exited:" done? "code" (when done? (.exitValue proc))
                         "| prefs file:" (file-text prefs-file))))
    :steps [(fn [ctx] (log! ctx "second run: level" (:level (:game (logic-state ctx)))
                            "| title" (pr-str (.getTitle (stage-of ctx)))))]}

   "app-huge-prefs"
   {:before (fn [prefs-file] (spit prefs-file (pr-str {:window {:width 9000 :height 9000}})))
    :steps [[:wait 300]
            (fn [ctx]
              (let [st (stage-of ctx)
                    vb (.getVisualBounds (javafx.stage.Screen/getPrimary))]
                (log! ctx "prefs asked for 9000 x 9000 | stage" (Math/round (.getWidth st)) "x" (Math/round (.getHeight st))
                      "| screen visual bounds" (Math/round (.getWidth vb)) "x" (Math/round (.getHeight vb)))))]}

   "app-quit-child"
   {:steps [(dispatching {:type :set-level :level :strong})
            (fn [ctx]
              (println "app-quit (first run): level set to" (:level (:game (logic-state ctx)))
                       "| prefs writes so far:" @save-count "| file:" (file-text (:prefs-file ctx))
                       "| Platform/exit now")
              (Platform/exit))]}

   "app-promotion"
   {:steps (concat
            [(dispatching {:type :paste-fen :text "1k6/4P3/8/8/8/8/5PPP/6K1 w - - 0 1"})
             [:until "the pasted position" idle? 3000]]
            (drag-pawn "e7" "e8")
            [[:snap nil]
             (fn [ctx]
               (fire-press! (lookup ctx ".promotion-cover"))
               (log! ctx "after a click outside the chooser: pending" (pr-str (:pending-promotion (logic-state ctx)))))
             [:wait 400]
             (fn [{:keys [c] :as ctx}] (log! ctx "the pawn is back at" (where c "e7") "| e7 holds" (piece-on ctx "e7")
                                             "| chooser shown:" (some? (lookup ctx ".promotion-chooser"))))]
            (drag-pawn "e7" "e8")
            [(fn [ctx]
               (Event/fireEvent (.getScene (stage-of ctx))
                                (KeyEvent. KeyEvent/KEY_PRESSED "" "" KeyCode/ESCAPE false false false false))
               (log! ctx "after Escape: pending" (pr-str (:pending-promotion (logic-state ctx)))))
             [:wait 400]]
            (drag-pawn "e7" "e8")
            [(fn [ctx]
               (let [buttons (vec (.lookupAll (.getRoot (.getScene (stage-of ctx))) ".promotion-chooser .button"))]
                 (log! ctx "chooser buttons:" (count buttons) "- firing the fourth (knight)")
                 (.fire ^Button (nth buttons 3))))
             [:until "the knight's arrival" #(not (:animating? (logic-state %))) 2000]
             [:wait 100] [:snap "knight"]
             (fn [ctx] (log! ctx "e8 holds" (piece-on ctx "e8")))
             log-title-and-moves])}

   "app-mate" {:steps [(dispatching {:type :open-pgn :text legals-mate})
                       [:until "the position" idle? 3000]
                       [:wait 900] [:snap nil]
                       log-title-and-moves
                       (fn [ctx] (log! ctx "captured:" (pr-str (game/captured (:game (logic-state ctx))))))]}

   "app-black" {:steps [(dispatching {:type :new-game :mode :computer-vs-black})
                        [:until "the computer's first move" #(and (= 1 (moves-played %)) (idle? %)) 15000]
                        [:wait 150] [:snap nil]
                        log-title-and-moves
                        (fn [ctx] (log! ctx "flipped:" (:flipped? (logic-state ctx))
                                        "| input:" (pr-str (:input @(:state (:c ctx))))))]}

   "app-cvc" {:steps [(dispatching {:type :set-level :level :terrible})
                      (dispatching {:type :new-game :mode :computer-vs-computer})
                      [:until "six plies" #(<= 6 (moves-played %)) 30000]
                      (fn [ctx] (log! ctx "plies played:" (moves-played ctx)
                                      "| title:" (pr-str (.getTitle (stage-of ctx)))))
                      [:snap nil]
                      (dispatching {:type :new-game :mode :human-vs-human})
                      (fn [ctx] (log! ctx "after New Game, plies:" (moves-played ctx)))
                      [:wait 2000]
                      (fn [ctx] (log! ctx "2 s later: plies:" (moves-played ctx)
                                      "| live clechecs-search threads:" (search-threads)))]}

   "app-undo-while-thinking"
   {:steps [(dispatching {:type :set-level :level :fierce})
            ;; out of the opening book, so the engine really searches
            (dispatching {:type :paste-fen :text "r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4"})
            [:until "the pasted position" idle? 3000]
            (dispatching {:type :board-move :from 11 :to 19})
            [:until "the engine thinking" #(:thinking? (logic-state %)) 3000]
            [:wait 500]
            (fn [ctx] (log! ctx "thinking:" (:thinking? (logic-state ctx)) "| moves:" (moves-played ctx)
                            "| live clechecs-search threads:" (search-threads)))
            (dispatching {:type :undo})
            (fn [ctx] (log! ctx "undo dispatched"))
            [:wait 5000]
            (fn [ctx] (log! ctx "5 s after undo: moves in the game:" (moves-played ctx)
                            "| thinking:" (:thinking? (logic-state ctx))
                            "| live clechecs-search threads:" (search-threads)
                            "| title:" (pr-str (.getTitle (stage-of ctx)))))]}

   "app-resize"
   {:steps [(fn [ctx] (log! ctx "prefs writes before resizing:" @save-count))
            (fn [ctx] (.setWidth (stage-of ctx) 1000.0))
            (fn [ctx] (.setHeight (stage-of ctx) 700.0))
            (fn [ctx] (.setWidth (stage-of ctx) 1050.0))
            (fn [ctx] (.setHeight (stage-of ctx) 720.0))
            (fn [ctx] (.setWidth (stage-of ctx) 1100.0))
            (fn [ctx] (.setHeight (stage-of ctx) 760.0))
            (fn [ctx] (.setWidth (stage-of ctx) 1120.4))
            (fn [ctx] (.setHeight (stage-of ctx) 780.6))
            (fn [ctx] (log! ctx "resized 8 times; prefs writes so far:" @save-count))
            [:wait 1000]
            (fn [ctx] (log! ctx "1 s later: prefs writes:" @save-count
                            "| file:" (file-text (:prefs-file ctx))))]}

   "app-relaunch"
   {:exit-on-close? false
    :steps [(dispatching {:type :set-level :level :decent})
            (dispatching {:type :new-game :mode :human-vs-human})
            (fn [ctx] (.setWidth (stage-of ctx) 1000.0) (.setHeight (stage-of ctx) 700.0))
            [:wait 200]
            (fn [ctx] (log! ctx "closing; prefs file holds:" (file-text (:prefs-file ctx)))
              (.close (stage-of ctx)))
            [:wait 100]
            (fn [ctx] (log! ctx "after close; prefs file holds:" (file-text (:prefs-file ctx))))
            (fn [{:keys [ctx-ref prefs-file]}]
              (let [a @(app/start! {:prefs-file prefs-file :exit-on-close? false})]
                (swap! ctx-ref assoc :app a :c (:board a))))
            [:until "the new window" #(some-> (stage-of %) .isShowing) 3000]
            [:wait 300]
            (fn [ctx] (log! ctx "prefs writes before the relaunch:" @save-count))
            [:wait 1000]
            (fn [ctx]
              (let [s (logic-state ctx) st (stage-of ctx)]
                (log! ctx "1 s after relaunch: prefs writes:" @save-count "(none expected: the size is the saved one)")
                (log! ctx "relaunched: level" (:level (:game s)) "| mode" (:mode s)
                      "| window" (Math/round (.getWidth st)) "x" (Math/round (.getHeight st))
                      "| title" (pr-str (.getTitle st)))))]}})

(defn- run-app-steps!
  "Run the steps one per pulse against the context in ctx-ref, then (done)."
  [ctx-ref steps done]
  (let [queue (atom (seq steps))
        not-before (atom 0)
        deadline (atom nil)
        fail (fn [t] (.printStackTrace ^Throwable t) (quit! 1))]
    (.start (proxy [AnimationTimer] []
              (handle [now]
                (let [ctx (assoc @ctx-ref :ctx-ref ctx-ref)]
                  (when (>= (long now) (long @not-before))
                    (if-let [step (first @queue)]
                      (try
                        (reset! not-before 0)
                        (cond
                          (fn? step) (do (swap! queue rest) (step ctx))
                          (= :wait (first step)) (do (swap! queue rest)
                                                     (reset! not-before (+ (long now) (* 1000000 (long (second step))))))
                          (= :until (first step)) (let [[_ label pred ms] step]
                                                    (when-not @deadline (reset! deadline (+ (long now) (* 1000000 (long ms)))))
                                                    (cond
                                                      (pred ctx) (do (reset! deadline nil) (swap! queue rest))
                                                      (> (long now) (long @deadline))
                                                      (do (log! ctx "TIMED OUT waiting for" label)
                                                          (reset! deadline nil) (reset! queue nil))))
                          (= :snap (first step)) (let [moment (second step)
                                                       f (str (io/file (:out ctx) (str (:scenario ctx) (when moment (str "-" moment)) ".png")))]
                                                   (swap! queue rest)
                                                   (snap-window! ctx f)
                                                   (log! ctx "wrote" f)))
                        (catch Throwable t (fail t)))
                      (do (.stop ^AnimationTimer this)
                          (done))))))))))

(defn- run-app-scenario! [scenario out]
  (let [{:keys [steps exit-on-close? before] :or {exit-on-close? false}} (app-scenarios scenario)
        prefs-file (if (= "app-quit-child" scenario)
                     (io/file out)
                     (doto (java.io.File/createTempFile "clechecs-demo-prefs" ".edn") (.delete) (.deleteOnExit)))
        log (atom [])
        ctx-ref (atom nil)
        real-save prefs/save-prefs!]
    ;; count the app's prefs writes (the app calls prefs/save-prefs! through its var)
    (alter-var-root #'prefs/save-prefs! (constantly (fn [f m] (swap! save-count inc) (real-save f m))))
    (let [choose levels/choose-async]
      (alter-var-root #'levels/choose-async
                      (constantly (fn [req lv cb]
                                    (let [t (System/nanoTime) r (choose req lv cb)]
                                      (when (Platform/isFxApplicationThread)
                                        (swap! think-call-ms conj (/ (Math/round (/ (- (System/nanoTime) t) 1e4)) 100.0)))
                                      r)))))
    (when before (before prefs-file))
    (let [a (or @(app/start! {:prefs-file prefs-file :exit-on-close? exit-on-close?})
                (throw (ex-info "The app did not start" {})))]
      (reset! ctx-ref {:app a :c (:board a) :log log :out out :scenario scenario :prefs-file prefs-file})
      (after-frames! 30 #(some-> ^Stage @(:stage a) .isShowing)
                     (fn []
                       (run-app-steps! ctx-ref steps
                                       (fn []
                                         (doseq [line @log] (println (str scenario ": " line)))
                                         (quit! 0))))))))

(defn -main [scenario out]
  (let [app? (contains? app-scenarios scenario)
        names (if (= "all" scenario) (sort (keys scenarios)) [scenario])]
    (when-let [unknown (seq (remove #(or (scenarios %) (app-scenarios %)) names))]
      (println "Unknown scenario" (first unknown) "- one of all,"
               (str/join ", " (sort (concat (keys scenarios) (keys app-scenarios)))))
      (System/exit 2))
    (Platform/setImplicitExit false)
    ;; loading cljfx (through clechecs.ui.app) has already started the toolkit
    (let [go (fn []
               (if app?
                 (try (run-app-scenario! scenario out)
                      (catch Throwable t (.printStackTrace t) (quit! 1)))
                 (letfn [(run [[n & more]]
                           (if n
                             (try (run-scenario! n out #(run more))
                                  (catch Throwable t (.printStackTrace t) (quit! 1)))
                             (quit! 0)))]
                   (run names))))]
      (try (Platform/startup go)
           (catch IllegalStateException _ (Platform/runLater go))))))
