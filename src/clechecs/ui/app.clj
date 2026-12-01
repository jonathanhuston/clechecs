(ns clechecs.ui.app
  "The window: a cljfx view of the app state around the 3D board, the native menu
  bar, the side panel and the promotion chooser, and the thin shell that feeds
  every happening into `clechecs.ui.logic/step` and carries out the effects it
  returns. All decisions belong to logic; this namespace only wires them up.

  Threading: dispatch! and every effect run on the JavaFX thread; searches and
  file reading and writing run on their own daemon threads and come back through
  Platform/runLater. Loading this namespace opens no window."
  (:require [cljfx.api :as fx]
            [clechecs.engine :as engine]
            [clechecs.engine.levels :as levels]
            [clechecs.game :as g]
            [clechecs.notation :as n]
            [clechecs.prefs :as prefs]
            [clechecs.ui.board3d :as board3d]
            [clechecs.ui.cutout :as cutout]
            [clechecs.ui.geometry :as geo]
            [clechecs.ui.logic :as logic]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.awt RenderingHints)
           (java.awt.geom Path2D$Double)
           (java.awt.image BufferedImage)
           (java.time LocalDate)
           (java.time.format DateTimeFormatter)
           (java.util.concurrent Executors ScheduledExecutorService ScheduledFuture ThreadFactory TimeUnit)
           (javafx.animation PauseTransition)
           (javafx.application Platform)
           (javafx.beans.value ChangeListener)
           (javafx.event Event EventHandler)
           (javafx.scene.control Alert Alert$AlertType ScrollPane)
           (javafx.scene.image PixelFormat WritableImage)
           (javafx.scene.input Clipboard ClipboardContent KeyCode KeyEvent)
           (javafx.scene.layout Region)
           (javafx.stage FileChooser FileChooser$ExtensionFilter Stage)
           (javafx.util Duration)))

(set! *warn-on-reflection* true)

(def version "1.0.0")

(def ^:private panel-width 220)
(def ^:private min-think-ms
  "The computer's reply is shown no sooner than this after it was asked for."
  400)
(def ^:private hint-ms 1000)
(def ^:private prefs-quiet-ms
  "Preferences are written once they have stopped changing for this long."
  500)

(defonce ^:private current
  ;; the running app: {:state atom :board :stage atom :search atom :saver map ...}
  (atom nil))

;; ---------------------------------------------------------------- drawings

(def ^:private tray-scale
  "Screen pixels per drawing pixel for a captured piece: about a third of a board
  piece at the default window size (pawns get three-quarters of it, as on the board)."
  0.036)
(def ^:private chooser-scale 0.085)

(defn- downscale
  "img reduced to tw x th by repeated halving with bilinear filtering, which keeps
  the linework clean, on premultiplied pixels so the transparent surround does not
  bleed into the edges."
  ^BufferedImage [^BufferedImage img tw th]
  (loop [^BufferedImage cur img]
    (let [w (.getWidth cur) h (.getHeight cur)]
      (if (and (= w tw) (= h th))
        cur
        (let [nw (int (max tw (quot w 2))) nh (int (max th (quot h 2)))
              out (BufferedImage. nw nh BufferedImage/TYPE_INT_ARGB_PRE)
              gr (.createGraphics out)]
          (.setRenderingHint gr RenderingHints/KEY_INTERPOLATION RenderingHints/VALUE_INTERPOLATION_BILINEAR)
          (.drawImage gr cur 0 0 nw nh nil)
          (.dispose gr)
          (recur out))))))

(def ^:private die-cut
  "(die-cut piece) -> the drawing cut to the same outline as its slab on the board,
  which leaves out stray marks outside the figure (the bishop's art has a line
  down its right edge)."
  (memoize
   (fn [piece]
     (let [^BufferedImage src (cutout/piece-image piece)
           [[x0 y0] & more] (cutout/outline src)
           path (doto (Path2D$Double.) (.moveTo (double x0) (double y0)))
           out (BufferedImage. (.getWidth src) (.getHeight src) BufferedImage/TYPE_INT_ARGB_PRE)
           gr (.createGraphics out)]
       (doseq [[x y] more] (.lineTo path (double x) (double y)))
       (.closePath path)
       (.setClip gr path)
       (.drawImage gr src 0 0 nil)
       (.dispose gr)
       out))))

(def ^:private fx-image
  "(fx-image piece px-height) -> the drawing as a JavaFX image px-height pixels
  tall, at its own aspect ratio."
  (memoize
   (fn [piece px-height]
     (let [^BufferedImage src (die-cut piece)
           th (int px-height)
           tw (int (max 1 (Math/round (/ (* (double (.getWidth src)) th) (.getHeight src)))))
           ^BufferedImage img (downscale src tw th)
           px (int-array (* tw th))
           out (WritableImage. tw th)]
       (.getRGB img 0 0 tw th px 0 tw)
       (.setPixels (.getPixelWriter out) 0 0 tw th (PixelFormat/getIntArgbPreInstance) px 0 tw)
       out))))

(defn- piece-view
  "An image view of piece's drawing at `scale` screen pixels per drawing pixel
  (relative to the board's own piece scale, so pawns come out smaller)."
  [piece scale]
  (let [^BufferedImage src (cutout/piece-image piece)
        h (* (double scale) (/ (geo/piece-scale piece) (geo/piece-scale :wQ)) (.getHeight src))]
    {:fx/type :image-view
     ;; drawn at twice the size, for Retina screens
     :image (fx-image piece (Math/round (* 2.0 h)))
     :fit-height h
     :preserve-ratio true
     :smooth true}))

;; ---------------------------------------------------------------- views (pure)

(defn move-rows
  "The move list as rows [number white black]; a game begun with Black to move
  starts with \"…\" in White's column."
  [game]
  (let [sans (n/san-list game)
        start (first (:positions game))
        sans (if (= :black (:turn start)) (into ["…"] sans) sans)]
    (map-indexed (fn [i [w b]] [(str (+ (:fullmove start) i) ".") w (or b "")])
                 (partition-all 2 sans))))

(defn- label [text cls min-width]
  {:fx/type :label :text text :style-class ["label" cls] :min-width min-width :pref-width min-width})

(defn- move-row [[num w b]]
  {:fx/type :h-box
   :style-class "move-row"
   :spacing 4
   :children [(label num "move-number" 32) (label w "move" 62) (label b "move" 62)]})

(def ^:private follow-latest
  "Keep a scroll pane scrolled to the bottom whenever its content grows."
  (fn [^ScrollPane sp]
    (let [^Region content (.getContent sp)]
      (.addListener (.heightProperty content)
                    (reify ChangeListener (changed [_ _ _ _] (.setVvalue sp (.getVmax sp))))))))

(defn- move-list [game]
  {:fx/type fx/ext-on-instance-lifecycle
   :v-box/vgrow :always
   :on-created follow-latest
   :desc {:fx/type :scroll-pane
          :style-class ["scroll-pane" "move-list"]
          :fit-to-width true
          :hbar-policy :never
          :vbar-policy :as-needed
          :content {:fx/type :v-box
                    :spacing 2
                    :children (mapv move-row (move-rows game))}}})

(defn- tray [pieces alignment]
  {:fx/type :flow-pane
   :hgap 2 :vgap 6
   :alignment alignment
   :pref-wrap-length (- panel-width 22)
   :min-height 58
   :children (mapv #(piece-view % tray-scale) pieces)})

(defn- side-panel [{:keys [game flipped?]}]
  (let [taken (g/captured game)
        [top bottom] (if flipped? [:white :black] [:black :white])]
    {:fx/type :v-box
     :style-class "side-panel"
     :min-width panel-width :pref-width panel-width :max-width panel-width
     :children [(tray (taken top) :top-left)
                (move-list game)
                (tray (taken bottom) :bottom-left)]}))

(defn- promotion-chooser [{:keys [game]}]
  (let [c (if (= :white (g/turn game)) "w" "b")]
    {:fx/type :stack-pane
     :style-class "promotion-cover"
     :pick-on-bounds true
     :on-mouse-pressed {:ui :dispatch :event {:type :promotion-cancelled}}
     :children [{:fx/type :h-box
                 :style-class "promotion-chooser"
                 :max-width :use-pref-size :max-height :use-pref-size
                 :on-mouse-pressed {:ui :consume}
                 :children (vec (for [k [:q :r :b :n]]
                                  {:fx/type :button
                                   :graphic (piece-view (keyword (str c (str/upper-case (name k)))) chooser-scale)
                                   :on-action {:ui :dispatch :event {:type :promotion-chosen :piece k}}}))}]}))

(defn- item
  ([text accel event] (item text accel event false))
  ([text accel event disabled?]
   {:fx/type :menu-item :text text :accelerator accel :on-action event :disable (boolean disabled?)}))

(defn- dispatching [event] {:ui :dispatch :event event})

(def ^:private separator {:fx/type :separator-menu-item})

(defn- menu-bar [s]
  (let [{:keys [undo redo hint level]} (logic/menu-state s)
        current (:level (:game s))]
    {:fx/type :menu-bar
     :use-system-menu-bar true
     :menus
     [{:fx/type :menu
       :text "Game"
       :items [(item "White vs. Computer" "Shortcut+Shift+W" (dispatching {:type :new-game :mode :white-vs-computer}))
               (item "Computer vs. Black" "Shortcut+Shift+B" (dispatching {:type :new-game :mode :computer-vs-black}))
               (item "Human vs. Human" "Shortcut+Shift+H" (dispatching {:type :new-game :mode :human-vs-human}))
               separator
               (item "Undo" "Shortcut+Z" (dispatching {:type :undo}) (not undo))
               (item "Redo" "Shortcut+Shift+Z" (dispatching {:type :redo}) (not redo))
               separator
               (item "Hint" "Shortcut+T" (dispatching {:type :hint}) (not hint))
               separator
               (item "Open PGN…" "Shortcut+O" {:ui :open-pgn})
               (item "Save PGN…" "Shortcut+S" {:ui :save-pgn})
               separator
               (item "Copy FEN" "Shortcut+Shift+C" {:ui :copy-fen})
               (item "Paste FEN" "Shortcut+Shift+V" {:ui :paste-fen})]}
      {:fx/type :menu
       :text "Level"
       :items (vec (map-indexed
                    (fn [i {:keys [id name]}]
                      {:fx/type :radio-menu-item
                       :text name
                       :accelerator (str "Shortcut+" (inc i))
                       :toggle-group {:fx/type fx/ext-get-ref :ref ::levels}
                       :selected (= id current)
                       :disable (not level)
                       :on-action (dispatching {:type :set-level :level id})})
                    levels/levels))}
      {:fx/type :menu
       :text "View"
       :items [(item "Flip Board" "Shortcut+Shift+F" (dispatching {:type :flip}))
               (item "Reset View" "Shortcut+0" (dispatching {:type :reset-view}))]}
      {:fx/type :menu
       :text "Help"
       :items [{:fx/type :menu-item :text "About Cléchecs" :on-action {:ui :about}}]}]}))

(def ^:private stylesheet (delay (str (io/resource "clechecs/app.css"))))

(defn- root-view
  "The whole window, from the app's state and the shell's fixed hooks
  (:board-node, a stable create fn for the board's node; :on-stage)."
  [{:keys [logic window]} {:keys [board-node on-stage]}]
  (let [s logic]
    {:fx/type fx/ext-let-refs
     :refs {::levels {:fx/type :toggle-group}}
     :desc {:fx/type fx/ext-on-instance-lifecycle
            :on-created on-stage
            :desc {:fx/type :stage
                   :showing true
                   :title (logic/title s)
                   :min-width 900 :min-height 640
                   :width (:width window) :height (:height window)
                   :on-width-changed {:ui :resized}
                   :on-height-changed {:ui :resized}
                   :on-hidden {:ui :closed}
                   :scene {:fx/type :scene
                           :fill :black
                           :stylesheets [@stylesheet]
                           :on-key-pressed {:ui :key}
                           :root {:fx/type :border-pane
                                  :top (menu-bar s)
                                  :center {:fx/type :stack-pane
                                           :children (cond-> [{:fx/type fx/ext-instance-factory :create board-node}]
                                                       (:pending-promotion s) (conj (promotion-chooser s)))}
                                  :right (side-panel s)}}}}}))

;; ---------------------------------------------------------------- background work

(defn- daemon-factory ^ThreadFactory [name]
  (reify ThreadFactory
    (newThread [_ r] (doto (Thread. ^Runnable r ^String name) (.setDaemon true)))))

(defn- in-background! [name f]
  (.start (.newThread (daemon-factory name) ^Runnable f)))

(defn- later! [f] (Platform/runLater f))

(defn- after-ms!
  "Call f on the JavaFX thread ms milliseconds from now (now if ms <= 0)."
  [ms f]
  (if (pos? ms)
    (doto (PauseTransition. (Duration/millis (double ms)))
      (.setOnFinished (reify EventHandler (handle [_ _] (f))))
      (.play))
    (f)))

;; ---------------------------------------------------------------- prefs, debounced

(defn- prefs-saver [file]
  {:file file
   :pending (atom nil)
   :task (atom nil)
   :executor (Executors/newSingleThreadScheduledExecutor (daemon-factory "clechecs-prefs"))})

(defn- write-pending! [{:keys [file pending] :as saver}]
  (locking saver
    (when-let [p (first (swap-vals! pending (constantly nil)))]
      (try (prefs/save-prefs! file p)
           (catch Exception e (.printStackTrace e))))))

(defn- save-prefs-soon! [{:keys [pending task ^ScheduledExecutorService executor] :as saver} p]
  (reset! pending p)
  (some-> ^ScheduledFuture @task (.cancel false))
  (when-not (.isShutdown executor)
    (reset! task (.schedule executor ^Runnable #(write-pending! saver) (long prefs-quiet-ms) TimeUnit/MILLISECONDS))))

(defn- flush-prefs! [{:keys [task ^ScheduledExecutorService executor] :as saver}]
  (some-> ^ScheduledFuture @task (.cancel false))
  (.shutdown executor)
  (write-pending! saver))

;; ---------------------------------------------------------------- effects

(declare dispatch!)

(defn- stage-of ^Stage [app] @(:stage app))

(defn- alert!
  ([app text] (alert! app nil text))
  ([app header text]
   (let [a (doto (Alert. Alert$AlertType/INFORMATION)
             (.setTitle "Cléchecs")
             (.setHeaderText header)
             (.setGraphic nil)
             (.setContentText text))]
     (-> a .getDialogPane .getStylesheets (.add @stylesheet))
     (when-let [st (stage-of app)] (.initOwner a st))
     ;; show, not showAndWait: no nested event loop inside a dispatch
     (.show a))))

(defn- search-done! [app id] (swap! (:search app) #(if (= id (:id %)) nil %)))

(defn- cancel-search! [app]
  (when-let [{:keys [cancel]} @(:search app)] (cancel))
  (reset! (:search app) nil))

(defn- think! [app {:keys [search-id level request]}]
  (let [t0 (System/nanoTime)
        cancel (levels/choose-async
                request level
                (fn [{:keys [move]}]
                  (later! (fn []
                            (let [waited (quot (- (System/nanoTime) t0) 1000000)]
                              (after-ms! (- min-think-ms waited)
                                         (fn []
                                           (search-done! app search-id)
                                           (dispatch! {:type :engine-move :search-id search-id :move move}))))))))]
    (reset! (:search app) {:id search-id :cancel cancel})))

(defn- hint! [app {:keys [search-id pos history]}]
  (let [cancel (engine/search-async pos {:time-ms hint-ms :history history}
                                    (fn [r]
                                      (later! (fn []
                                                (search-done! app search-id)
                                                (dispatch! {:type :hint-result :search-id search-id :move (:move r)})))))]
    (reset! (:search app) {:id search-id :cancel cancel})))

(defn- run-effect! [{:keys [board] :as app} [kind arg]]
  (case kind
    :show-position (board3d/set-position! board arg)
    :animate (board3d/animate-move! board arg #(dispatch! {:type :animation-done}))
    :highlights (board3d/set-highlights! board arg)
    :topple (board3d/topple-kings! board arg)
    :snap-back (board3d/snap-back! board)
    :set-flipped (board3d/set-flipped! board arg)
    :reset-view (board3d/reset-view! board)
    :ask-promotion nil                  ; the chooser is drawn from :pending-promotion
    :think (think! app arg)
    :hint-search (hint! app arg)
    :cancel-search (cancel-search! app)
    :alert (alert! app arg)
    :save-prefs (save-prefs-soon! (:saver app) arg)))

;; ---------------------------------------------------------------- dispatch

(defn dispatch!
  "Feed event to logic/step, keep the new state, carry out its effects in order,
  then give piece input to the side that may move. Runs on the JavaFX thread
  (from any other thread it is passed there). An exception is printed and the
  app carries on."
  [event]
  (if-not (Platform/isFxApplicationThread)
    (later! #(dispatch! event))
    (when-let [{:keys [state board] :as app} @current]
      (when-let [effects (try
                           (let [[s fx] (logic/step (:logic @state) event)]
                             (swap! state assoc :logic s)
                             fx)
                           (catch Throwable t (.printStackTrace t) nil))]
        (doseq [e effects]
          (try (run-effect! app e)
               (catch Throwable t (.printStackTrace t)))))
      (try (board3d/set-input! board (logic/input-sides (:logic @state)))
           (catch Throwable t (.printStackTrace t))))))

;; ---------------------------------------------------------------- menu commands

(defn- pgn-chooser ^FileChooser [title]
  (doto (FileChooser.)
    (.setTitle title)
    (-> .getExtensionFilters (.add (FileChooser$ExtensionFilter. "PGN files" ^"[Ljava.lang.String;" (into-array String ["*.pgn"]))))))

(defn- save-pgn! [app]
  (let [today (LocalDate/now)
        chooser (doto (pgn-chooser "Save PGN")
                  (.setInitialFileName (str "clechecs-" today ".pgn")))]
    (when-let [file (.showSaveDialog chooser (stage-of app))]
      (let [text (logic/pgn-text (:logic @(:state app)) (.format today (DateTimeFormatter/ofPattern "yyyy.MM.dd")))]
        (in-background! "clechecs-file"
                        (fn []
                          (try (spit file text :encoding "UTF-8")
                               (catch Exception e
                                 (.printStackTrace e)
                                 (later! #(alert! app "Couldn't save the PGN file."))))))))))

(defn- open-pgn! [app]
  (when-let [file (.showOpenDialog (pgn-chooser "Open PGN") (stage-of app))]
    (in-background! "clechecs-file"
                    (fn []
                      ;; an unreadable file reaches logic as empty text, which it reports
                      (let [text (try (slurp file :encoding "UTF-8")
                                      (catch Exception e (.printStackTrace e) ""))]
                        (dispatch! {:type :open-pgn :text text}))))))

(defn- about! [app]
  (alert! app "Cléchecs"
          (str "Version " version "\n\nPieces designed by Ella Huston\n© 2026 Jonathan Huston")))

(defn- close! [app]
  (when (compare-and-set! current app nil)
    (cancel-search! app)
    (flush-prefs! (:saver app))
    (later! #(fx/unmount-renderer (:state app) (:renderer app)))))

(defn- handle-ui!
  "The map event handler: every event the views name goes through here."
  [{:keys [ui event] :as e}]
  (when-let [app @current]
    (case ui
      :dispatch (dispatch! event)
      :consume (.consume ^Event (:fx/event e))
      :key (when (= KeyCode/ESCAPE (.getCode ^KeyEvent (:fx/event e)))
             (dispatch! {:type :promotion-cancelled}))
      :resized (when-let [st (stage-of app)]
                 (dispatch! {:type :window-resized
                             :width (Math/round (.getWidth st))
                             :height (Math/round (.getHeight st))}))
      :closed (close! app)
      :open-pgn (open-pgn! app)
      :save-pgn (save-pgn! app)
      :copy-fen (.setContent (Clipboard/getSystemClipboard)
                             (doto (ClipboardContent.) (.putString (logic/fen-text (:logic @(:state app))))))
      :paste-fen (dispatch! {:type :paste-fen :text (.getString (Clipboard/getSystemClipboard))})
      :about (about! app))))

;; ---------------------------------------------------------------- start

(defn- on-fx-thread!
  "Run f on the JavaFX thread, starting the toolkit if nothing has yet."
  [f]
  (cond
    (Platform/isFxApplicationThread) (f)
    :else (try (Platform/startup f)
               (catch IllegalStateException _ (later! f)))))

(defn- build! [saved prefs-file exit-on-close?]
  (Platform/setImplicitExit (boolean exit-on-close?))
  (let [state (atom {:logic (logic/init saved) :window (:window saved)})
        stage (atom nil)
        board (board3d/create
               {:on-move (fn [from to] (dispatch! {:type :board-move :from from :to to}))
                :targets (fn [from] (logic/targets (:logic @state) from))})
        board-node (fn [] (board3d/node board))
        renderer (fx/create-renderer
                  :middleware (fx/wrap-map-desc root-view {:board-node board-node
                                                           :on-stage #(reset! stage %)})
                  :opts {:fx.opt/map-event-handler handle-ui!})
        app {:state state :stage stage :board board :renderer renderer
             :search (atom nil) :saver (prefs-saver prefs-file)}]
    (when-let [old @current] (close! old))
    (reset! current app)
    (fx/mount-renderer state renderer)
    (dispatch! {:type :new-game :mode (:mode saved)})
    app))

(defn start!
  "Open the window: load the preferences, create the state, the board and the
  renderer, and start a new game in the saved mode. Callable from any thread;
  returns a promise of the app map ({:state :stage :board …}, for the demo).
  Options: :prefs-file (default prefs/default-file); :exit-on-close? (default
  true: the JVM ends when the window closes)."
  ([] (start! {}))
  ([{:keys [prefs-file exit-on-close?] :or {exit-on-close? true}}]
   (let [file (or prefs-file (prefs/default-file))
         saved (prefs/load-prefs file)
         p (promise)]
     (on-fx-thread! #(deliver p (try (build! saved file exit-on-close?)
                                     (catch Throwable t (.printStackTrace t) nil))))
     p)))
