(ns clechecs.prefs
  "Saved preferences: level, mode, window size, whether the board shows
  highlights and whether Touch-Move is on, as EDN on disk."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clechecs.engine.levels :as levels]))

(def defaults {:level :novice :mode :white-vs-computer :window {:width 1180 :height 860}
               :highlights? true :touch-move? false})

(def ^:private modes #{:white-vs-computer :computer-vs-black :human-vs-human :computer-vs-computer})

(defn default-file
  "~/Library/Application Support/Clechecs/prefs.edn"
  []
  (io/file (System/getProperty "user.home") "Library" "Application Support" "Clechecs" "prefs.edn"))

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
