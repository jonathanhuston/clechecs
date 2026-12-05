(ns clechecs.prefs
  "Saved preferences: level, mode, window size, whether the board shows
  highlights and whether Touch-Move is on, as EDN on disk."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clechecs.engine.levels :as levels]))

(def defaults {:level :novice :mode :white-vs-computer :window {:width 1180 :height 860}
               :highlights? true :touch-move? false})

(def ^:private modes #{:white-vs-computer :computer-vs-black :human-vs-human :computer-vs-computer})

(defn file-for
  "Where the preferences live, given the os.name, the home folder and XDG_CONFIG_HOME (nil or
  blank when unset). On the Mac: ~/Library/Application Support/Clechecs/prefs.edn. Elsewhere
  the XDG config folder: $XDG_CONFIG_HOME/clechecs/prefs.edn, by default
  ~/.config/clechecs/prefs.edn."
  [os-name home xdg-config-home]
  (cond
    (str/starts-with? (str/lower-case (str os-name)) "mac")
    (io/file home "Library" "Application Support" "Clechecs" "prefs.edn")

    ;; the XDG specification says a relative path here is to be ignored
    (and xdg-config-home (.isAbsolute (io/file xdg-config-home)))
    (io/file xdg-config-home "clechecs" "prefs.edn")

    :else (io/file home ".config" "clechecs" "prefs.edn")))

(defn default-file
  "The preferences file for this machine (see `file-for`)."
  []
  (file-for (System/getProperty "os.name") (System/getProperty "user.home")
            (System/getenv "XDG_CONFIG_HOME")))

(defn- valid-window [w]
  (when (and (map? w) (pos-int? (:width w)) (pos-int? (:height w)))
    (select-keys w [:width :height])))

(def ^:private validators
  {:level #(when (levels/level %) %)
   :mode #(when (modes %) %)
   :window valid-window
   :highlights? #(when (boolean? %) %)
   :touch-move? #(when (boolean? %) %)})

(defn load-prefs
  "Defaults merged with every valid key the EDN file holds. Never throws:
  a missing, unreadable or malformed file, or a bad value, falls back to the
  default for that key."
  [file]
  (let [m (try (edn/read-string (slurp file))
               (catch Exception _ nil)
               (catch StackOverflowError _ nil))]
    (if (map? m)
      (reduce-kv (fn [acc k valid]
                   (if-some [v (valid (get m k))] (assoc acc k v) acc))
                 defaults validators)
      defaults)))

(defn save-prefs!
  "Write prefs map m to file as EDN, creating its directories."
  [file m]
  (io/make-parents file)
  (spit file (binding [*print-length* nil *print-level* nil *print-meta* false]
               (pr-str m))))
