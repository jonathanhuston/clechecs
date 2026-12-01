(ns build
  "Packaging: `clojure -Srepro -T:build package` makes target/dist/Cléchecs.app.
  Other entry points: clean, uber, icon."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.build.api :as b]))

(def app-name "Cléchecs")
(def version "1.0.0")
(def bundle-id "com.jonathanhuston.clechecs")
(def class-dir "target/classes")
(def jar-file "target/clechecs.jar")
(def input-dir "target/jp-input")
(def dist-dir "target/dist")
(def icon-file "package/Clechecs.icns")
;; What `jdeps --ignore-missing-deps --print-module-deps --multi-release 27 target/clechecs.jar`
;; reports for the uberjar; jpackage's default runtime (the whole JDK) is 129 MB, this one 91 MB total app.
(def modules "java.base,java.desktop,java.sql,jdk.jfr,jdk.unsupported")

;; The project's own deps only: no user-level deps.edn, no aliases.
(defn- basis [] (b/create-basis {:project "deps.edn" :user nil}))

(defn clean [_]
  (b/delete {:path "target"}))

(defn uber [_]
  (let [basis (basis)]
    (b/copy-dir {:src-dirs ["src" "resources"] :target-dir class-dir})
    (b/compile-clj {:basis basis
                    :ns-compile ['clechecs.main]
                    :class-dir class-dir
                    :java-opts ["-Dcljfx.skip-javafx-initialization=true"
                                "--enable-native-access=ALL-UNNAMED"]})
    (b/uber {:basis basis :class-dir class-dir :uber-file jar-file :main 'clechecs.main})
    (println "built" jar-file)))

(defn icon [_]
  (let [p (-> (ProcessBuilder. ["clojure" "-Srepro" "-M" "package/make-icon.clj"])
              (.inheritIO) (.start))]
    (when-not (zero? (.waitFor p))
      (binding [*out* *err*] (println "icon generation failed"))
      (System/exit 1))))

(defn- run-jpackage! [cmd]
  (println (str/join " " (map #(if (re-find #"\s" %) (pr-str %) %) cmd)))
  (let [p (-> (ProcessBuilder. ^java.util.List cmd) (.inheritIO) (.start))
        code (.waitFor p)]
    (when-not (zero? code)
      (binding [*out* *err*] (println "jpackage failed with exit code" code))
      (System/exit code))))

(defn package [_]
  (clean nil)
  (uber nil)
  (when-not (.exists (io/file icon-file)) (icon nil))
  (b/delete {:path input-dir})
  (b/copy-file {:src jar-file :target (str input-dir "/clechecs.jar")})
  (b/delete {:path (str dist-dir "/" app-name ".app")})
  (run-jpackage!
   (cond-> ["jpackage" "--type" "app-image"
            "--name" app-name
            "--app-version" version
            "--mac-package-identifier" bundle-id
            "--copyright" "© 2026 Jonathan Huston"
            "--icon" icon-file
            "--input" input-dir
            "--main-jar" "clechecs.jar"
            "--main-class" "clechecs.main"
            "--java-options" "--enable-native-access=ALL-UNNAMED"
            "--java-options" "-Dprism.order=es2"
            "--dest" dist-dir]
     true (into ["--add-modules" modules])))
  (println "built" (str dist-dir "/" app-name ".app")))
