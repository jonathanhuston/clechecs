(ns clechecs.prefs-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.java.io :as io]
            [clechecs.prefs :as prefs]))

(deftest prefs-survive-bad-files               ; Review Focus 5
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (is (= prefs/defaults (prefs/load-prefs (java.io.File. "/nonexistent/prefs.edn"))))
    (doseq [junk ["" "{:level" "42" "{:level :galactic :mode :sideways}"]]
      (spit f junk) (is (= prefs/defaults (prefs/load-prefs f))))
    (prefs/save-prefs! f (assoc prefs/defaults :level :fierce))
    (is (= :fierce (:level (prefs/load-prefs f))))))

(deftest per-key-fallback
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (doseq [[text expected]
            [["{:level :fierce :window {:width -1 :height 5} :extra 1}" (assoc prefs/defaults :level :fierce)]
             ["{:mode :human-vs-human :window [1 2]}" (assoc prefs/defaults :mode :human-vs-human)]
             ["{:window {:width 800 :height 600.5}}" prefs/defaults]
             ["{:window {:width 800 :height 600 :x 3}}" (assoc prefs/defaults :window {:width 800 :height 600})]
             ["#unknown/tag {:level :fierce}" prefs/defaults]
             ["(read-string \"x\")" prefs/defaults]]]
      (spit f text) (is (= expected (prefs/load-prefs f)) text))))

(deftest save-creates-directories
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory "prefs" (make-array java.nio.file.attribute.FileAttribute 0)))
        f (io/file dir "a" "b" "prefs.edn")
        m (assoc prefs/defaults :mode :computer-vs-black :window {:width 900 :height 700})]
    (prefs/save-prefs! f m)
    (is (= m (prefs/load-prefs f)))))

(deftest default-location
  (is (= (io/file "/Users/a" "Library" "Application Support" "Clechecs" "prefs.edn")
         (prefs/file-for "Mac OS X" "/Users/a" nil)))
  (is (= (io/file "/Users/a" "Library" "Application Support" "Clechecs" "prefs.edn")
         (prefs/file-for "Mac OS X" "/Users/a" "/Users/a/.config"))
      "the Mac keeps its own place even when XDG_CONFIG_HOME is set")
  (is (= (io/file "/home/a/.config/clechecs/prefs.edn") (prefs/file-for "Linux" "/home/a" nil)))
  (is (= (io/file "/home/a/.config/clechecs/prefs.edn") (prefs/file-for "Linux" "/home/a" "")))
  (is (= (io/file "/home/a/.config/clechecs/prefs.edn") (prefs/file-for "Linux" "/home/a" "relative/cfg"))
      "a relative XDG_CONFIG_HOME is ignored")
  (is (= (io/file "/cfg/clechecs/prefs.edn") (prefs/file-for "Linux" "/home/a" "/cfg")))
  (is (= (prefs/file-for (System/getProperty "os.name") (System/getProperty "user.home")
                         (System/getenv "XDG_CONFIG_HOME"))
         (prefs/default-file))))

(deftest computer-vs-computer-mode-is-saved
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (prefs/save-prefs! f (assoc prefs/defaults :mode :computer-vs-computer))
    (is (= :computer-vs-computer (:mode (prefs/load-prefs f))))))

(deftest highlights-preference
  (is (true? (:highlights? prefs/defaults)))
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (spit f "{:level :decent :mode :human-vs-human :window {:width 1000 :height 700}}")
    (is (true? (:highlights? (prefs/load-prefs f))) "a first-build file gets the default")
    (spit f "{:highlights? \"no\"}")
    (is (true? (:highlights? (prefs/load-prefs f))))
    (spit f "{:highlights? false}")
    (is (false? (:highlights? (prefs/load-prefs f))))))

(deftest touch-move-preference
  (is (false? (:touch-move? prefs/defaults)))
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (spit f "{:touch-move? 1}") (is (false? (:touch-move? (prefs/load-prefs f))))
    (spit f "{:touch-move? true}") (is (true? (:touch-move? (prefs/load-prefs f))))))

(deftest new-settings-together
  (let [f (java.io.File/createTempFile "prefs" ".edn")
        m (assoc prefs/defaults :mode :computer-vs-computer :highlights? false :touch-move? true)]
    (prefs/save-prefs! f m)
    (is (= m (prefs/load-prefs f)))))
