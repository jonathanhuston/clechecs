(ns build
  "Packaging: `clojure -Srepro -T:build package` makes target/dist/Cléchecs.app.
  Other entry points: clean, uber, icon, and release (a signed, notarised app and its zip;
  see `release`)."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.build.api :as b]))

(def app-name "Cléchecs")
;; Every file INSIDE the bundle is named in plain ASCII. With the accent in the launcher, icon and
;; config file names (what `jpackage --name Cléchecs` produces), macOS fails to verify the bundle's
;; code signature ("a sealed resource is missing or invalid") and shows the generic icon instead of
;; ours. An accent in the bundle folder's own name is harmless, so jpackage builds Clechecs.app and
;; `package` renames it. The name people see (menu bar, Dock, Finder) comes from CFBundleName and
;; CFBundleDisplayName in package/resources/Info.plist, which spell it "Cléchecs": keep those two
;; strings equal to `app-name`.
(def launcher-name "Clechecs")
(def version "1.0.0")
(def bundle-id "com.jonathanhuston.clechecs")
(def class-dir "target/classes")
(def jar-file "target/clechecs.jar")
(def input-dir "target/jp-input")
(def dist-dir "target/dist")
(def icon-file "package/Clechecs.icns")
;; Trimmed runtime (jpackage's default, the whole JDK, makes a 146 MB app; this one 91 MB).
;; Derived with `jdeps --ignore-missing-deps --print-module-deps --multi-release 27 target/clechecs.jar`;
;; jlink adds the transitive requirements (java.datatransfer, java.xml, java.prefs,
;; java.logging, java.transaction.xa). Verified by running every demo scenario (all, app-*) and
;; the PGN, prefs and clipboard paths on the full JDK with --limit-modules set to the bundle's
;; `release` MODULES list, plus launching the bundle. jdeps cannot see classes loaded by name, so
;; re-derive and re-verify this list whenever dependencies or imports change.
(def modules "java.base,java.desktop,java.sql,jdk.jfr,jdk.unsupported")

;; The project's own deps only: no user-level deps.edn, no aliases.
(defn- basis [] (b/create-basis {:project "deps.edn" :user nil}))

(defn- in-repo-root! []
  (when-not (and (.exists (io/file "build.clj")) (.exists (io/file "deps.edn")))
    (binding [*out* *err*]
      (println "Run this from the repository root (the folder holding build.clj and deps.edn)."))
    (System/exit 2)))

(defn clean [_]
  (in-repo-root!)
  (b/delete {:path "target"}))

(defn uber [_]
  (in-repo-root!)
  (let [basis (basis)]
    (b/delete {:path class-dir})
    ;; tools.build's own ignores (editor backups) plus every dot-file (.DS_Store and the like)
    (b/copy-dir {:src-dirs ["src" "resources"] :target-dir class-dir
                 :ignores [".*~$" "^#.*#$" "^\\..*"]})
    ;; clechecs.main loads the window dynamically (after choosing the rendering
    ;; pipeline), so the UI is named here to be compiled ahead of time too
    (b/compile-clj {:basis basis
                    :ns-compile ['clechecs.main 'clechecs.ui.app]
                    :class-dir class-dir
                    :java-opts ["-Dcljfx.skip-javafx-initialization=true"
                                "--enable-native-access=ALL-UNNAMED"]})
    (b/uber {:basis basis :class-dir class-dir :uber-file jar-file :main 'clechecs.main})
    (println "built" jar-file)))

(defn icon [_]
  (in-repo-root!)
  (let [p (-> (ProcessBuilder. ["clojure" "-Srepro" "-M" "package/make-icon.clj"])
              (.inheritIO) (.start))]
    (when-not (zero? (.waitFor p))
      (binding [*out* *err*] (println "icon generation failed"))
      (System/exit 1))))

(defn- run-tool!
  "Print and run an external command; a non-zero exit ends the build with that code."
  [cmd]
  (println (str/join " " (map #(if (re-find #"\s" %) (pr-str %) %) cmd)))
  (let [p (-> (ProcessBuilder. ^java.util.List cmd) (.inheritIO) (.start))
        code (.waitFor p)]
    (when-not (zero? code)
      (binding [*out* *err*] (println (first cmd) "failed with exit code" code))
      (System/exit code))))

(defn- sign-natives-in-jar!
  "Sign the native libraries inside the uberjar with `identity`. Apple's notary service looks
  inside jars, and rejects an app whose jar holds unsigned libraries (JavaFX ships eight)."
  [identity]
  (let [dir "target/natives"]
    (b/delete {:path dir})
    (run-tool! ["unzip" "-q" "-o" jar-file "*.dylib" "-d" dir])
    (let [libs (->> (file-seq (io/file dir)) (filter #(str/ends-with? (.getName ^java.io.File %) ".dylib")))]
      (doseq [^java.io.File lib libs]
        (run-tool! ["codesign" "--force" "--timestamp" "--options" "runtime" "--sign" identity (str lib)]))
      (run-tool! ["jar" "--update" "--file" jar-file "-C" dir "."])
      (println "signed" (count libs) "native libraries inside" jar-file))))

;; package/resources/Info.plist is jpackage's own app plist template with two changes: the
;; NSMicrophoneUsageDescription entry is removed (a chess app never records), and CFBundleName and
;; CFBundleDisplayName are spelled out as "Cléchecs" (see `launcher-name` above).
(defn package
  "Build target/dist/Cléchecs.app. With `:identity` (a \"Developer ID Application: Name (TEAM)\"
  certificate in the keychain) the app and the native libraries in its jar are signed with it,
  with the hardened runtime, ready for notarisation; without it the app is ad-hoc signed, which
  is enough to run it on the Mac that built it."
  [{:keys [identity]}]
  (clean nil)
  (uber nil)
  (when identity (sign-natives-in-jar! identity))
  (when-not (.exists (io/file icon-file)) (icon nil))
  (b/delete {:path input-dir})
  (b/copy-file {:src jar-file :target (str input-dir "/clechecs.jar")})
  (b/delete {:path (str dist-dir "/" app-name ".app")})
  (b/delete {:path (str dist-dir "/" launcher-name ".app")})
  (run-tool!
   (into ["jpackage" "--type" "app-image"
          "--name" launcher-name
          "--app-version" version
          "--mac-package-identifier" bundle-id
          "--copyright" "© 2026 Jonathan Huston"
          "--icon" icon-file
          "--input" input-dir
          "--main-jar" "clechecs.jar"
          "--main-class" "clechecs.main"
          "--mac-app-category" "board-games"
          "--java-options" "--enable-native-access=ALL-UNNAMED"
          "--java-options" "-Dprism.order=es2"
          "--resource-dir" "package/resources"
          "--add-modules" modules
          "--dest" dist-dir]
         (when identity ["--mac-sign" "--mac-app-image-sign-identity" identity
                         "--mac-entitlements" "package/entitlements.plist"])))
  (let [built (io/file dist-dir (str launcher-name ".app"))
        app (io/file dist-dir (str app-name ".app"))]
    (when-not (.renameTo built app)
      (binding [*out* *err*] (println "could not rename" (str built) "to" (str app)))
      (System/exit 1))
    ;; jpackage creates the bundle folder and then fills its subfolders, so the folder's own
    ;; modification date stays at the moment it was empty. Finder caches a folder's size against
    ;; that date and can go on showing "Zero bytes" for good; a fresh date makes it measure again.
    (.setLastModified app (System/currentTimeMillis))
    ;; The finished bundle's signature must verify, or macOS on another Mac may call the app damaged.
    (run-tool! ["codesign" "--verify" "--deep" "--strict" (str app)])
    (println "built" (str app))
    app))

(defn- tool-output
  "Run a command, echo what it prints, and return [exit-code output]."
  [cmd]
  (println (str/join " " (map #(if (re-find #"\s" %) (pr-str %) %) cmd)))
  (let [p (-> (ProcessBuilder. ^java.util.List cmd) (.redirectErrorStream true) (.start))
        out (slurp (.getInputStream p))
        code (.waitFor p)]
    (print out) (flush)
    [code out]))

(defn- zip-app! [app zip]
  (b/delete {:path (str zip)})
  ;; ditto keeps the bundle's symbolic links and signature intact; plain zip does not
  (run-tool! ["ditto" "-c" "-k" "--keepParent" (str app) (str zip)]))

(defn release
  "A signed, notarised app and the zip to publish:
     clojure -Srepro -T:build release :identity '\"Developer ID Application: Name (TEAM)\"' :notary-profile '\"profile\"'
  `:identity` is a Developer ID Application certificate in the keychain. `:notary-profile` names
  credentials stored once with `xcrun notarytool store-credentials <profile>`. The app is signed
  (see `package`), sent to Apple's notary service, and has the resulting ticket stapled to it, so
  that it opens on other Macs without a warning. Leaves target/dist/Cléchecs.app and
  target/dist/Clechecs-<version>-mac-arm64.zip."
  [{:keys [identity notary-profile] :as opts}]
  (when-not (and identity notary-profile)
    (binding [*out* *err*] (println "release needs :identity and :notary-profile (see its docstring)"))
    (System/exit 2))
  (let [app (package opts)
        zip (io/file dist-dir (str launcher-name "-" version "-mac-arm64.zip"))]
    (zip-app! app zip)
    (let [[code out] (tool-output ["xcrun" "notarytool" "submit" (str zip)
                                   "--keychain-profile" notary-profile "--wait"])
          id (second (re-find #"(?m)^\s*id: (\S+)" out))]
      (when-not (and (zero? code) (re-find #"(?m)^\s*status: Accepted" out))
        ;; the service's log names each file it objected to
        (when id (tool-output ["xcrun" "notarytool" "log" id "--keychain-profile" notary-profile]))
        (binding [*out* *err*] (println "notarisation was not accepted"))
        (System/exit 1)))
    (run-tool! ["xcrun" "stapler" "staple" (str app)])
    ;; the zip must hold the stapled app, so make it again
    (zip-app! app zip)
    ;; Gatekeeper's own verdict on the finished app: exits non-zero unless it would be allowed to run
    (run-tool! ["spctl" "--assess" "--type" "execute" "-vv" (str app)])
    (println "release ready:" (str zip))))
