(ns build
  "Packaging: `clojure -Srepro -T:build package` makes target/dist/Cléchecs.app on a Mac and
  the folder target/dist/Clechecs (launcher: bin/Clechecs) on Linux.
  Other entry points: clean, uber, icon, install (Linux: put the packaged app in the home folder
  with a desktop entry; see `install`) and release (the zip to publish: on a Mac of a signed,
  notarised app, on Linux of the packaged folder; see `release`)."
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
(def runtime-dir "target/runtime")
(def icon-file "package/Clechecs.icns")
(def linux-icon-file "package/Clechecs.png")
(def desktop-template "package/clechecs.desktop")

(def ^:private os (str/lower-case (System/getProperty "os.name")))
(def ^:private mac? (str/starts-with? os "mac"))
(def ^:private linux? (str/starts-with? os "linux"))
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
(defn- package-mac
  "Build target/dist/Cléchecs.app. With `:identity` (a \"Developer ID Application: Name (TEAM)\"
  certificate in the keychain) the app and the native libraries in its jar are signed with it,
  with the hardened runtime, ready for notarisation; without it the app is ad-hoc signed, which
  is enough to run it on the Mac that built it."
  [{:keys [identity]}]
  (when identity (sign-natives-in-jar! identity))
  (when-not (.exists (io/file icon-file)) (icon nil))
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

(defn- jdk-home
  "The JDK that `tool` on the PATH belongs to (symbolic links followed), or nil."
  [tool]
  (some (fn [dir]
          (let [f (io/file dir tool)]
            (when (.canExecute f)
              (-> f .toPath (.toRealPath (make-array java.nio.file.LinkOption 0))
                  .getParent .getParent .toFile))))
        (str/split (System/getenv "PATH") (re-pattern java.io.File/pathSeparator))))

(defn- link-runtime!
  "Make the trimmed Java runtime in `dir`, with the jlink options jpackage itself uses.
  jpackage is not left to do this because it fails on a distribution's JDK: Fedora's, for one,
  ships without the jmods folder, so jlink links from the running JDK's own files, and it
  refuses to when the distribution has edited one of them (conf/security/java.security, for
  the system-wide crypto policy) unless told to accept that. The edited file then names others
  that jlink leaves behind, and a runtime holding it fails to start JavaFX; Fedora keeps the
  original beside it as java.security.upstream, which is put in its place here."
  [dir]
  (b/delete {:path dir})
  (let [home (jdk-home "jlink")
        jmods? (and home (.isDirectory (io/file home "jmods")))]
    (run-tool!
     (into ["jlink" "--output" dir "--add-modules" modules
            "--strip-native-commands" "--strip-debug" "--no-man-pages" "--no-header-files"]
           (when-not jmods? ["--ignore-modified-runtime"])))
    (let [upstream (io/file home "conf" "security" "java.security.upstream")]
      (when (and home (not jmods?) (.exists upstream))
        (b/copy-file {:src (str upstream) :target (str dir "/conf/security/java.security")})))))

;; No --resource-dir here: package/resources holds only the Mac's Info.plist. -Dprism.order=es2
;; is passed all the same; ES2 is the only hardware pipeline JavaFX has on Linux.
(defn- package-linux
  "Build the folder target/dist/Clechecs: the launcher bin/Clechecs, and under lib/ the jar, the
  icon and a trimmed Java runtime. It runs from wherever it is put; `install` puts it in the
  home folder."
  []
  (when-not (.exists (io/file linux-icon-file)) (icon nil))
  (let [app (io/file dist-dir launcher-name)]
    (b/delete {:path (str app)})
    (link-runtime! runtime-dir)
    (run-tool!
     ["jpackage" "--type" "app-image"
      "--name" launcher-name
      "--app-version" version
      "--copyright" "© 2026 Jonathan Huston"
      "--icon" linux-icon-file
      "--input" input-dir
      "--main-jar" "clechecs.jar"
      "--main-class" "clechecs.main"
      "--java-options" "--enable-native-access=ALL-UNNAMED"
      "--java-options" "-Dprism.order=es2"
      "--runtime-image" runtime-dir
      "--dest" dist-dir])
    (println "built" (str app))
    app))

(defn package
  "Build the app for the machine this runs on, with its own trimmed Java runtime: on a Mac
  target/dist/Cléchecs.app (see `package-mac` for `:identity`), on Linux the folder
  target/dist/Clechecs (see `package-linux`)."
  [opts]
  (when-not (or mac? linux?)
    (binding [*out* *err*] (println "package knows macOS and Linux, not" (System/getProperty "os.name")))
    (System/exit 2))
  (clean nil)
  (uber nil)
  (b/delete {:path input-dir})
  (b/copy-file {:src jar-file :target (str input-dir "/clechecs.jar")})
  (if mac? (package-mac opts) (package-linux)))

(defn- xdg-dir
  "The folder an XDG variable names, or its default under the home folder."
  ^java.io.File [variable & default]
  (let [v (System/getenv variable)]
    (if (and v (.isAbsolute (io/file v)))
      (io/file v)
      (apply io/file (System/getProperty "user.home") default))))

(defn install
  "Linux: package the app and put it in the home folder, so that it starts from the applications
  menu and can be pinned to the dock:
     ~/.local/share/clechecs/                       the app (replaced if already there)
     ~/.local/share/applications/clechecs.desktop   its desktop entry, from package/clechecs.desktop
  (under $XDG_DATA_HOME instead, when that is set). Preferences are not touched."
  [opts]
  (when-not linux?
    (binding [*out* *err*] (println "install is for Linux; on a Mac, drag the app to Applications"))
    (System/exit 2))
  (let [app      (package opts)
        data     (xdg-dir "XDG_DATA_HOME" ".local" "share")
        home     (io/file data "clechecs")
        desktop  (io/file data "applications" "clechecs.desktop")]
    (b/delete {:path (str home)})
    (io/make-parents home)
    ;; cp -a keeps the launcher and the runtime executable
    (run-tool! ["cp" "-a" (str app) (str home)])
    (io/make-parents desktop)
    (spit desktop (-> (slurp desktop-template)
                      (str/replace "@EXEC@" (str (io/file home "bin" launcher-name)))
                      (str/replace "@ICON@" (str (io/file home "lib" (str launcher-name ".png"))))))
    (println "installed" (str home))
    (println "wrote" (str desktop))))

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

(defn- release-linux
  "Package the app and zip its folder as target/dist/Clechecs-<version>-linux-<arch>.zip.
  Unzipped anywhere, Clechecs/bin/Clechecs starts it; nothing is signed."
  []
  (let [app  (package nil)
        arch (get {"amd64" "x64" "x86_64" "x64" "aarch64" "arm64"}
                  (System/getProperty "os.arch") (System/getProperty "os.arch"))
        zip  (.getAbsoluteFile (io/file dist-dir (str launcher-name "-" version "-linux-" arch ".zip")))]
    (b/delete {:path (str zip)})
    ;; run inside target/dist so that the archive holds Clechecs/..., not target/dist/Clechecs/...;
    ;; zip records the launcher's and the runtime's executable bits, and -y keeps symbolic links
    (run-tool! ["sh" "-c" (str "cd " (pr-str (str (.getParentFile zip)))
                               " && zip -q -r -y " (pr-str (str zip)) " " launcher-name)])
    (println "release ready:" (str zip))))

(defn- release-mac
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

(defn release
  "The archive to publish, for the machine this runs on. On a Mac, a signed and notarised app
  and its zip, which needs `:identity` and `:notary-profile` (see `release-mac`). On Linux,
  `clojure -Srepro -T:build release` zips the packaged folder (see `release-linux`)."
  [opts]
  (cond
    mac? (release-mac opts)
    linux? (release-linux)
    :else (do (binding [*out* *err*]
                (println "release knows macOS and Linux, not" (System/getProperty "os.name")))
              (System/exit 2))))
