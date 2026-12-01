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
  second-press, held-then-input-off, position-mid-drag, topple-twice, superseded."
  (:require [clechecs.position :as position]
            [clechecs.ui.board3d :as board3d]
            [clechecs.ui.geometry :as geo]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (javafx.animation AnimationTimer)
           (javafx.application Platform)
           (javafx.beans.property DoubleProperty)
           (javafx.event Event)
           (javafx.geometry Point2D)
           (javafx.scene Node Parent Scene)
           (javafx.scene.input MouseButton MouseEvent)
           (javafx.scene.transform Rotate Translate)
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

(def ^:private start-fen "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
(def ^:private e4-d5 "rnbqkbnr/ppp1pppp/8/3p4/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2")
(def ^:private scholars-mate "r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4")

(defn- static [setup] {:static? true :steps [setup]})

(def scenarios
  "scenario -> {:size [w h] :fen :input :targets {sq #{sq}} :respond (fn [ctx from to])
  :steps [...]}; the steps run once the board is on screen."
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
                         [:snap "after"]]}})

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
  (let [{:keys [size fen input targets respond steps static?] :or {size [1180 860] input #{:white}}} (scenarios scenario)
        [w h] size
        log (atom [])
        ctx-ref (atom nil)
        targets-asked (atom 0)
        c (board3d/create {:on-move (fn [from to]
                                      (let [ctx @ctx-ref]
                                        (log! ctx "on-move" (sq-name from) (sq-name to))
                                        (when respond (respond ctx from to))))
                           :targets (fn [from]
                                      (swap! targets-asked inc)
                                      (set (map sq (get targets (sq-name from)))))})
        ctx {:c c :log log :finished (atom 0) :out out}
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

(defn -main [scenario out]
  (let [names (if (= "all" scenario) (sort (keys scenarios)) [scenario])]
    (when-let [unknown (seq (remove scenarios names))]
      (println "Unknown scenario" (first unknown) "- one of all," (str/join ", " (sort (keys scenarios))))
      (System/exit 2))
    (Platform/setImplicitExit false)
    (Platform/startup
     (fn []
       (letfn [(run [[n & more]]
                 (if n
                   (try (run-scenario! n out #(run more))
                        (catch Throwable t (.printStackTrace t) (quit! 1)))
                   (quit! 0)))]
         (run names))))))
