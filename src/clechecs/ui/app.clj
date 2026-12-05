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
            [clechecs.position :as position]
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
           (javafx.stage FileChooser FileChooser$ExtensionFilter Screen Stage)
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
  "Screen pixels per drawing pixel for a captured piece: the tallest drawing (the
  bishop) about 47 px, the others 41-46 px; pawns get three-quarters of it, as on
  the board."
  0.058)
(def ^:private chooser-scale 0.085)

(def ^:private tray-pad 6)
(def ^:private tray-height
  "Room for two rows of the tallest captured pieces, so the move list never moves."
  (+ (* 2 48) 4 (* 2 tray-pad)))

(defn- box-filter
  "Area-average resampling of premultiplied channels: src holds h rows of w pixels
  of 4 doubles; returns th rows of tw pixels. Every target pixel is the mean of
  the source area it covers, which keeps fine linework even rather than grainy."
  ^doubles [^doubles src w h tw th]
  (let [w (long w) h (long h) tw (long tw) th (long th)
        sx (/ (double w) tw) sy (/ (double h) th)
        ;; horizontal pass: h rows of tw pixels
        mid (double-array (* h tw 4))
        out (double-array (* th tw 4))]
    (dotimes [tx tw]
      (let [x0 (* tx sx) x1 (+ x0 sx)]
        (loop [ix (long (Math/floor x0))]
          (when (and (< ix w) (< (double ix) x1))
            (let [wt (/ (- (min x1 (double (inc ix))) (max x0 (double ix))) sx)]
              (dotimes [y h]
                (let [si (* 4 (+ (* y w) ix)) di (* 4 (+ (* y tw) tx))]
                  (dotimes [c 4]
                    (aset mid (+ di c) (+ (aget mid (+ di c)) (* wt (aget src (+ si c)))))))))
            (recur (inc ix))))))
    (dotimes [ty th]
      (let [y0 (* ty sy) y1 (+ y0 sy)]
        (loop [iy (long (Math/floor y0))]
          (when (and (< iy h) (< (double iy) y1))
            (let [wt (/ (- (min y1 (double (inc iy))) (max y0 (double iy))) sy)]
              (dotimes [x tw]
                (let [si (* 4 (+ (* iy tw) x)) di (* 4 (+ (* ty tw) x))]
                  (dotimes [c 4]
                    (aset out (+ di c) (+ (aget out (+ di c)) (* wt (aget mid (+ si c)))))))))
            (recur (inc iy))))))
    out))

(def ^:private die-cut
  "(die-cut piece) -> the drawing cut to the same outline as its slab on the board,
  which leaves out stray marks outside the figure (the bishop's art has a line
  down its right edge)."
  (memoize
   (fn [piece]
     (let [^BufferedImage src (cutout/display-image piece)
           [[x0 y0] & more] (cutout/piece-outline piece)
           path (doto (Path2D$Double.) (.moveTo (double x0) (double y0)))
           out (BufferedImage. (.getWidth src) (.getHeight src) BufferedImage/TYPE_INT_ARGB)
           gr (.createGraphics out)]
       (doseq [[x y] more] (.lineTo path (double x) (double y)))
       (.closePath path)
       (.setClip gr path)
       (.drawImage gr src 0 0 nil)
       (.dispose gr)
       out))))

(def ^:private fx-image
  "(fx-image piece px-height) -> the drawing as a JavaFX image px-height device
  pixels tall, at its own aspect ratio, area-averaged from the full drawing."
  (memoize
   (fn [piece px-height]
     (let [^BufferedImage img (die-cut piece)
           w (.getWidth img) h (.getHeight img)
           th (int (max 1 px-height))
           tw (int (max 1 (Math/round (/ (* (double w) th) h))))
           argb (.getRGB img 0 0 w h nil 0 w)
           src (double-array (* 4 w h))
           _ (dotimes [i (* w h)]
               (let [p (aget argb i)
                     a (double (bit-and (unsigned-bit-shift-right p 24) 255))
                     k (/ a 255.0)]
                 (aset src (* 4 i) a)
                 (aset src (+ 1 (* 4 i)) (* k (bit-and (bit-shift-right p 16) 255)))
                 (aset src (+ 2 (* 4 i)) (* k (bit-and (bit-shift-right p 8) 255)))
                 (aset src (+ 3 (* 4 i)) (* k (bit-and p 255)))))
           ^doubles px (box-filter src w h tw th)
           pre (int-array (* tw th))
           ch (fn [i] (long (min 255 (Math/round (aget px i)))))
           out (WritableImage. tw th)]
       (dotimes [i (* tw th)]
         (aset pre i (unchecked-int (bit-or (bit-shift-left (long (ch (* 4 i))) 24)
                                            (bit-shift-left (long (ch (+ 1 (* 4 i)))) 16)
                                            (bit-shift-left (long (ch (+ 2 (* 4 i)))) 8)
                                            (long (ch (+ 3 (* 4 i))))))))
       (.setPixels (.getPixelWriter out) 0 0 tw th (PixelFormat/getIntArgbPreInstance) pre 0 tw)
       out))))

(defn- piece-height
  "Screen height of piece's flat drawing at `scale` screen pixels per drawing
  pixel, pawns at the board's own pawn proportion."
  ^double [piece scale]
  (let [^BufferedImage src (cutout/piece-image piece)]
    (* (double scale) (/ (geo/piece-scale piece) (geo/piece-scale :wQ)) (.getHeight src))))

(defn- piece-view
  "An image view of piece's drawing at `scale`, its pixels made for the display's
  output scale `os` so it is crisp on a Retina screen."
  [piece scale os]
  (let [h (piece-height piece scale)]
    {:fx/type :image-view
     :image (fx-image piece (Math/round (* (double os) h)))
     :fit-height h
     :preserve-ratio true
     :smooth true}))

(defn- warm-images!
  "Make every tray and chooser image ahead of need (off the JavaFX thread)."
  [os]
  (doseq [c "wb" k "KQRBNP" :let [piece (keyword (str c k))]]
    (fx-image piece (Math/round (* (double os) (piece-height piece tray-scale))))
    (when-not (#{\K \P} k)
      (fx-image piece (Math/round (* (double os) (piece-height piece chooser-scale)))))))

;; ---------------------------------------------------------------- views (pure)

(defn- label [text cls min-width]
  {:fx/type :label :text text :style-class ["label" cls] :min-width min-width :pref-width min-width})

(defn- move-row [[num w b]]
  {:fx/type :h-box
   :style-class "move-row"
   :spacing 4
   :children [(label num "move-number" 34) (label w "move" 64) (label b "move" 64)]})

(def ^:private follow-latest
  "Keep a scroll pane scrolled to the bottom whenever its content grows."
  (fn [^ScrollPane sp]
    (let [^Region content (.getContent sp)]
      (.addListener (.heightProperty content)
                    (reify ChangeListener (changed [_ _ _ _] (.setVvalue sp (.getVmax sp))))))))

(defn- move-list [s]
  {:fx/type fx/ext-on-instance-lifecycle
   :v-box/vgrow :always
   :on-created follow-latest
   :desc {:fx/type :scroll-pane
          :style-class ["scroll-pane" "move-list"]
          :fit-to-width true
          :hbar-policy :never
          :vbar-policy :as-needed
          :content {:fx/type :v-box
                    :spacing 3
                    :children (mapv move-row (logic/move-rows s))}}})

(def ^:private kind-order {\Q 0 \R 1 \B 2 \N 3 \P 4})

(defn- tray [pieces os alignment]
  {:fx/type :flow-pane
   :style-class "tray"
   :hgap 3 :vgap 4
   :row-valignment :bottom
   :alignment alignment
   :pref-wrap-length (- panel-width 24 (* 2 tray-pad))
   :min-height tray-height :pref-height tray-height :max-height tray-height
   :children (mapv #(piece-view % tray-scale os)
                   (sort-by #(kind-order (second (name %))) pieces))})

(defn- side-panel [{:keys [game flipped?] :as s} os]
  (let [taken (g/captured game)
        [top bottom] (if flipped? [:white :black] [:black :white])]
    {:fx/type :v-box
     :style-class "side-panel"
     :min-width panel-width :pref-width panel-width :max-width panel-width
     :children [(tray (taken top) os :top-left)
                (move-list s)
                (tray (taken bottom) os :bottom-left)]}))

(defn- promotion-chooser [{:keys [game]} os]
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
                                   :graphic (piece-view (keyword (str c (str/upper-case (name k)))) chooser-scale os)
                                   :on-action {:ui :dispatch :event {:type :promotion-chosen :piece k}}}))}]}))

(defn- item
  ([text accel event] (item text accel event false))
  ([text accel event disabled?]
   {:fx/type :menu-item :text text :accelerator accel :on-action event :disable (boolean disabled?)}))

(defn- dispatching [event] {:ui :dispatch :event event})

(def ^:private separator {:fx/type :separator-menu-item})

(defn- menu-bar [s]
  (let [{:keys [undo redo hint level]} (logic/menu-state s)
        {:keys [highlights? touch-move?]} (logic/toggles s)
        selected-level (:level (:game s))]
    {:fx/type :menu-bar
     :use-system-menu-bar true
     :menus
     [{:fx/type :menu
       :text "Game"
       :items [(item "White vs. Computer" "Shortcut+Shift+W" (dispatching {:type :new-game :mode :white-vs-computer}))
               (item "Computer vs. Black" "Shortcut+Shift+B" (dispatching {:type :new-game :mode :computer-vs-black}))
               (item "Human vs. Human" "Shortcut+Shift+H" (dispatching {:type :new-game :mode :human-vs-human}))
               (item "Computer vs. Computer" "Shortcut+Shift+M" (dispatching {:type :new-game :mode :computer-vs-computer}))
               separator
               (item "Undo" "Shortcut+Z" (dispatching {:type :undo}) (not undo))
               (item "Redo" "Shortcut+Shift+Z" (dispatching {:type :redo}) (not redo))
               separator
               (item "Hint" "Shortcut+T" (dispatching {:type :hint}) (not hint))
               {:fx/type :check-menu-item
                :text "Show Highlights"
                :selected highlights?
                :on-action (dispatching {:type :set-highlights :on? (not highlights?)})}
               {:fx/type :check-menu-item
                :text "Touch-Move"
                :selected touch-move?
                :on-action (dispatching {:type :set-touch-move :on? (not touch-move?)})}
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
                       :selected (= id selected-level)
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
  [{:keys [logic window output-scale]} {:keys [board-node on-stage]}]
  (let [s logic
        os (or output-scale 1.0)]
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
                                                       (:pending-promotion s) (conj (promotion-chooser s os)))}
                                  :right (side-panel s os)}}}}}))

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
  (cancel-search! app)
  (let [t0 (System/nanoTime)
        cancel (levels/choose-async
                request level
                (fn [{:keys [move]}]
                  (later! (fn []
                            (let [waited (quot (- (System/nanoTime) t0) 1000000)]
                              (after-ms! (- min-think-ms waited)
                                         (fn []
                                           (search-done! app search-id)
                                           (dispatch! (if move
                                                        {:type :engine-move :search-id search-id :move move}
                                                        {:type :engine-failed :search-id search-id})))))))))]
    (reset! (:search app) {:id search-id :cancel cancel})))

(defn- hint! [app {:keys [search-id pos history]}]
  (cancel-search! app)
  (let [cancel (engine/search-async pos {:time-ms hint-ms :history history}
                                    (fn [r]
                                      (later! (fn []
                                                (search-done! app search-id)
                                                (dispatch! (if (:move r)
                                                             {:type :hint-result :search-id search-id :move (:move r)}
                                                             {:type :engine-failed :search-id search-id}))))))]
    (reset! (:search app) {:id search-id :cancel cancel})))

(defn- run-effect! [{:keys [board] :as app} [kind arg]]
  (case kind
    :show-position (board3d/set-position! board arg)
    :animate (board3d/animate-move! board arg #(dispatch! {:type :animation-done}))
    :highlights (board3d/set-highlights! board arg)
    :show-targets (board3d/set-show-targets! board arg)
    :topple (board3d/topple-kings! board arg)
    :snap-back (board3d/snap-back! board)
    :lock-selection (board3d/lock-selection! board arg)
    :set-flipped (board3d/set-flipped! board arg)
    :reset-view (board3d/reset-view! board)
    :ask-promotion nil                  ; the chooser is drawn from :pending-promotion
    :think (think! app arg)
    :hint-search (hint! app arg)
    :cancel-search (cancel-search! app)
    :alert (alert! app arg)
    :save-prefs (save-prefs-soon! (:saver app) arg)))

;; ---------------------------------------------------------------- dispatch

(defn- apply-step!
  "Run (f logic-state) -> [state' effects]: keep the state, carry out the effects
  in order. Returns false if anything threw (each exception is printed)."
  [{:keys [state] :as app} f]
  (if-let [effects (try
                     (let [[s fx] (f (:logic @state))]
                       (swap! state assoc :logic s)
                       fx)
                     (catch Throwable t (.printStackTrace t) nil))]
    (reduce (fn [ok? e]
              (try (run-effect! app e) ok?
                   (catch Throwable t (.printStackTrace t) false)))
            true effects)
    false))

(defn dispatch!
  "Feed event to logic/step, keep the new state, carry out its effects in order,
  then give piece input to the side that may move. Runs on the JavaFX thread
  (from any other thread it is passed there). If anything throws, the exception
  is printed and the board is put back in step with the game (logic/resync), so
  the app stays usable."
  [event]
  (if-not (Platform/isFxApplicationThread)
    (later! #(dispatch! event))
    (when-let [{:keys [state board] :as app} @current]
      (when-not (apply-step! app #(logic/step % event))
        (binding [*out* *err*] (println "Cléchecs: resynchronising the board after" (pr-str (:type event))))
        (apply-step! app logic/resync))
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
    (try (.removeShutdownHook (Runtime/getRuntime) ^Thread (:shutdown-hook app))
         (catch IllegalStateException _))         ; already shutting down
    (cancel-search! app)
    (flush-prefs! (:saver app))
    (later! #(fx/unmount-renderer (:state app) (:renderer app)))))

(defn- shutdown-hook
  "For exits that never hide the window (Quit, Platform/exit, System/exit): stop
  any search and write preferences still waiting for their debounce."
  ^Thread [app]
  (Thread. ^Runnable (fn []
                       (try (cancel-search! app)
                            (write-pending! (:saver app))
                            (catch Throwable t (.printStackTrace t))))
           "clechecs-shutdown"))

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

(defn- fit-window
  "The saved window size, made no larger than the primary screen's visual
  bounds and no smaller than the window's minimum 900 x 640."
  [{:keys [width height]}]
  (let [vb (.getVisualBounds (Screen/getPrimary))]
    {:width (max 900 (min (long width) (long (.getWidth vb))))
     :height (max 640 (min (long height) (long (.getHeight vb))))}))

(defn- name-application!
  "On Linux, give the toolkit the application's name, which becomes the window class
  (WM_CLASS) of every window opened after this. A desktop finds a running window's launcher
  and icon by that class: package/clechecs.desktop names the same one in StartupWMClass.
  Without this the class is \"java\", because the toolkit is started here by
  Platform/startup, not by Application/launch, which would have named it. The class is
  JavaFX-internal, hence the reflection and the catch: failing costs only the dock icon."
  []
  (when (str/starts-with? (str/lower-case (System/getProperty "os.name")) "linux")
    (try
      (let [c (Class/forName "com.sun.glass.ui.Application")
            glass (.invoke (.getMethod c "GetApplication" (make-array Class 0)) nil (object-array 0))]
        (.invoke (.getMethod c "setName" (into-array Class [String])) glass (object-array ["Clechecs"])))
      (catch Throwable _ nil))))

(defn- build! [saved prefs-file exit-on-close?]
  (Platform/setImplicitExit (boolean exit-on-close?))
  (name-application!)
  (let [os (.getOutputScaleX (Screen/getPrimary))
        state (atom {:logic (logic/init saved) :window (fit-window (:window saved)) :output-scale os})
        stage (atom nil)
        board (board3d/create
               {:on-move (fn [from to] (dispatch! {:type :board-move :from from :to to}))
                :on-touch (fn [sq] (dispatch! {:type :piece-touched :sq sq}))
                :targets (fn [from] (logic/targets (:logic @state) from))})
        board-node (fn [] (board3d/node board))
        renderer (fx/create-renderer
                  :middleware (fx/wrap-map-desc root-view {:board-node board-node
                                                           :on-stage (fn [^Stage st]
                                                                       (reset! stage st)
                                                                       (.addListener (.outputScaleXProperty st)
                                                                                     (reify ChangeListener
                                                                                       (changed [_ _ _ v] (swap! state assoc :output-scale (double v))))))})
                  :opts {:fx.opt/map-event-handler handle-ui!})
        app {:state state :stage stage :board board :renderer renderer
             :search (atom nil) :saver (prefs-saver prefs-file)}
        app (assoc app :shutdown-hook (shutdown-hook app))]
    (when-let [old @current] (close! old))
    (reset! current app)
    (.addShutdownHook (Runtime/getRuntime) (:shutdown-hook app))
    ;; off the JavaFX thread: the captured-piece and chooser images, and the
    ;; opening book (read on the first look-up; a book hit needs no search)
    (in-background! "clechecs-warm-up"
                    (fn []
                      (try ((levels/choose-async {:pos position/start :history [] :moves-uci []} :novice (fn [_])))
                           (warm-images! os)
                           (catch Throwable t (.printStackTrace t)))))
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
