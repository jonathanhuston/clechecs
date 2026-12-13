# Cléchecs risk check (Task 1)

Date: 2026-11-30. Machine: macOS arm64, Homebrew OpenJDK 27.0.1.1, Clojure CLI 1.12.7.
The spike code lived in `spike/` and has been deleted; this file and
`docs/risk-check-knight.png` are what is left.

## Results

| Check | Result |
|---|---|
| 1. cljfx 1.10.366 + OpenJFX 27.0.1 on JDK 27 | **Pass** on the first try (no fallback versions needed). Without `javafx-web` and `javafx-media` it still loads and runs. |
| 2. One extruded knight | **Pass** (judged from the snapshot; see notes below). |
| 3. jpackage `.app` | **Pass.** `open spike/dist/Cléchecs.app` launched it and `pgrep` found it (see the note on the accented name). |

What was checked programmatically, not by eye: the window's stage reported
`isShowing = true`, and the `MenuBar` reported `isUseSystemMenuBar = true` with its
`Game` menu, both when run with `clojure -M` and inside the packaged `.app`. **That the
menu actually appears in the Mac menu bar is not visually verified.**

## Dependencies (copy into `deps.edn`)

The `:deps` map that worked, with web and media excluded:

```clojure
{org.clojure/clojure        {:mvn/version "1.12.3"}
 cljfx/cljfx                {:mvn/version "1.10.366"
                             :exclusions [org.openjfx/javafx-web org.openjfx/javafx-media]}
 org.openjfx/javafx-base     {:mvn/version "27.0.1"}
 org.openjfx/javafx-graphics {:mvn/version "27.0.1"}
 org.openjfx/javafx-controls {:mvn/version "27.0.1"}}
```

- The `mac-aarch64` native jars (`javafx-graphics$mac-aarch64` etc.) are pulled in
  automatically by tools.deps through the OpenJFX poms; no classifier needed in `deps.edn`.
- cljfx declares OpenJFX `22-ea+16`; the top-level entries above override it (`:use-top`).
- The variant with all five modules (`-base -graphics -controls -media -web` at 27.0.1,
  no exclusions) also worked. It additionally pulls `org.openjfx/jdk-jsobject 27.0.1`.
- **JavaFX modules needed:** base, graphics, controls. Not needed: media, web, swing.
  (The snapshot was written to PNG without `javafx-swing`: copy the `WritableImage`'s
  `getArgb` pixels into a `java.awt.image.BufferedImage` and use `ImageIO`.)
- tools.build for the uberjar: `io.github.clojure/tools.build {:mvn/version "0.10.10"}`.
- Watch out: a user-level `~/.clojure/deps.edn` can add top-level deps to every
  project, and did on the build machine. The spike used `clojure -Srepro` to keep them out.
  The tools.build `create-basis {:project "deps.edn"}` uberjar did not include them.

## JVM flags and warnings

- Without flags, JavaFX's native loader prints to stderr:
  `WARNING: A restricted method in java.lang.System has been called ...
  java.lang.System::load has been called by com.sun.glass.utils.NativeLibLoader in an
  unnamed module ... Use --enable-native-access=ALL-UNNAMED to avoid a warning`.
- With **`--enable-native-access=ALL-UNNAMED`** stderr was completely empty: no
  exceptions, no "unsupported JavaFX configuration" warning, no Unsafe warnings.
  Use it for `clojure -J...`, as an AOT-compile java-opt, and in jpackage `--java-options`.
- AOT compile with `-Dcljfx.skip-javafx-initialization=true` (worked as the brief says).
- JavaFX reported `javafx.runtime.version = 27.0.1+5`; the jar ships `libprism_mtl`
  (Metal) as well as es2/sw pipelines.

## jpackage

Build: tools.build `compile-clj` (`:ns-compile '[spike.app]`, java-opts
`-Dcljfx.skip-javafx-initialization=true --enable-native-access=ALL-UNNAMED`), then
`b/uber` with `:main 'spike.app'`. The main namespace has `(:gen-class)`; it does not
extend `javafx.application.Application`, so no "JavaFX runtime components are missing" issue.
Uberjar size: 15 MB.

Command that worked (from the spike project dir, uberjar copied alone into `jp-input/`):

```sh
jpackage --type app-image --name Cléchecs --app-version 1.0.0 \
  --mac-package-identifier com.jonathanhuston.clechecs \
  --input jp-input --main-jar app.jar --main-class spike.app \
  --java-options "--enable-native-access=ALL-UNNAMED" \
  --dest ../dist
```

Takes about 6 s. Running `Cléchecs.app/Contents/MacOS/Cléchecs` directly printed the
self-check line (`showing: true useSystemMenuBar: true java: 27.0.1.1 fx: 27.0.1+5`)
and nothing on stderr.

**Size on disk:** 144 MB (`Contents/runtime` 129 MB = full default JDK image,
`Contents/app` 14 MB).
Trimmed variant, also tested and working: adding
`--add-modules java.base,java.desktop,java.sql,jdk.jfr,jdk.unsupported`
(the list `jdeps --ignore-missing-deps --print-module-deps --multi-release 27 app.jar`
printed) gives **89 MB**. Recheck the list once the real app exists.

**Accented names inside the bundle (found 2026-12-01, after the first full build):** with
`jpackage --name Cléchecs` the launcher, icon and config files inside the bundle carry the accent
(`Contents/MacOS/Cléchecs`, `Resources/Cléchecs.icns`, `app/Cléchecs.cfg`). macOS then fails to
verify the code signature (`codesign --verify`: "a sealed resource is missing or invalid", although
every sealed file is present with a matching hash) and shows the generic application icon. Building
the same bundle with `--name Clechecs` verifies and shows the icon; renaming only the bundle
*folder* to `Cléchecs.app` afterwards keeps both working. So `build.clj` builds `Clechecs.app`,
renames it, and takes the visible name from `CFBundleName`/`CFBundleDisplayName` in
`package/resources/Info.plist`. The spike's "Pass" for check 3 above did not test the signature or
the icon. Finder can also show a freshly built bundle as "Zero bytes": it caches a folder's size
against the folder's modification date, which jpackage leaves at the moment the bundle was empty;
`build.clj` gives the finished bundle a fresh date.

**Accented name and `pgrep`:** the `.app` directory is stored as NFC (`é` = one code
point), but the process launched through `open` has an NFD path (`e` + combining
accent). So `pgrep -f Cléchecs` typed normally finds **nothing**; it is found with
`pgrep -f "$(printf 'Cle\xcc\x81checs')"` or `pgrep -f 'checs.app'`.

## Step 2: how the knight was built (for the real mesh task)

Snapshot: `docs/risk-check-knight.png`, 1000×750. Left: white knight stretched to
Diamond Chess's 64:80 box. Centre: white knight as drawn. Right: Black Knight on a dark
square.

Approach (quick, throwaway, but it worked well):

1. **Mask:** alpha ≥ 128. Keep the largest 8-connected component (the knight images
   have exactly one, 180 791 px; White and Black Knight masks are identical).
2. **Trace:** crack-following along pixel edges on the corner grid, inside kept on the
   right (y down), "turn left if ahead-left pixel is inside, else straight if
   ahead-right is inside, else turn right" (8-connected). Start at the top-left corner of
   the topmost-leftmost pixel; stop on returning to that corner (stopping on
   "same corner and same direction" loops forever because you arrive there heading up).
   952 corners for the knight.
3. **Simplify:** Douglas–Peucker on the closed ring (split at the point farthest from
   vertex 0), epsilon 1.5 px → 73 vertices. The outline still looked clean at this size.
4. **Triangulate:** plain O(n²) ear clipping → 71 triangles (n − 2, no failures).
5. **Mesh:** two `MeshView`s per piece in a `Group`:
   - faces: `TriangleMesh` with front points (z = −t/2, toward the camera) and back
     points (z = +t/2); texcoords u = px/w, v = py/h (**no v flip**: image y-down
     matches JavaFX y-down, the drawing came out upright and facing right).
     Placement: X = (px − w/2)·s, Y = (py − h)·s so the base sits on y = 0 and the
     piece rises into negative y.
   - wall: same points, one dummy texcoord, quads between consecutive ring vertices,
     all faces in smoothing group 1 (smooth shading around the outline; looked good).
   - **Winding** (default `CullFace.BACK`), with the ring oriented to positive signed
     area in image coords (y down): front triangle (a,b,c) emitted as **a, c, b**;
     back as a, b, c on the back points; wall quad for edge i→j as
     **(f_i, f_j, b_i), (f_j, b_j, b_i)**. The first wall winding tried was inside-out:
     the symptom was thin vertical slivers sticking up above the outline (the inner
     sides of the far walls).
6. **Texture:** the RGBA PNG was flattened to opaque before use (each pixel blended
   over the piece's edge colour by its alpha: white for White, black for Black). So
   no transparent texels reach the depth buffer, and no see-through or sorting
   glitches appeared.

Scene values that looked right:

- Square = 100 units; board = 3×3 `Box`es 100×4×100, top at y = 0; colours `#8c8c8c`
  and `#0d0d0d`.
- Knight height 110 units (a little over a square), thickness 12.5 (1/8 square),
  as-drawn width ≈ 48. Stretched knight: x scale = (64/80)/(310/706) ≈ 1.82.
- Face material: `PhongMaterial` white diffuse + diffuse map, specular gray 0.15.
  Wall: `#e6e2da` (white piece) / `#1c1c1c` (black piece), specular gray 0.2.
- `AmbientLight` gray 0.45; one `PointLight` gray 0.75 at (−250, −450, −350).
- `PerspectiveCamera(true)`, FOV 30, near 1, far 5000; transforms
  `Translate(0,−30,0)`, `Rotate(−57, X_AXIS)`, `Translate(0,0,−560)`
  (negative angle = pitched down, because y is down).
- `SubScene(root, 1000, 750, true, SceneAntialiasing/BALANCED)`, fill black.

Snapshotting: `(.snapshot subScene nil nil)` called ~1.5 s after the stage was shown
(from a `PauseTransition` on the FX thread) rendered through the SubScene's own
camera, with its depth buffer, antialiasing and fill. Not tried: snapshot of a
SubScene that was never shown.

Things to judge or revisit by eye:

- At 57° the slabs are foreshortened to roughly 0.55 of their height, as the design
  expects; the top wall strip reads as a thick, lit edge (about 1/6 of the face height).
- The black knight's near-black wall nearly disappears against the dark square and
  black background; only its lit top edge reads. The design's "adjust by eye" applies.
- The texture looks slightly soft at this size (310×706 source drawn at ~100×180 px).

## Rendering pipeline (found in Task 15): `-Dprism.order=es2` is mandatory

JavaFX 27's default pipeline on macOS is Metal. On Metal, the 3D board draws
textured meshes without depth-testing them against each other. At low pitch the
rank-2 pawns are painted over the rank-1 pieces standing in front of them.

What was tried (scenario `board-low`, 1180×860 at 2x):

- **Pipeline:** the verbose log (`-Dprism.verbose=true`) shows `Prism pipeline init order: mtl es2 sw` and `Prism pipeline name = com.sun.prism.mtl.MTLPipeline`.
- **On screen:** the screen (Robot capture) shows the same fault as the snapshot.
- **No change:** removing the shadow blobs, `SceneAntialiasing.DISABLED`, and a near clip of 10 instead of 0.5.
- **Opaque textures:** genuinely opaque piece textures did not help either. The flattened art was encoded as a `TYPE_INT_RGB` PNG and loaded as a `javafx.scene.image.Image`; JavaFX reports its pixel format as `BYTE_RGB`, not premultiplied.
- **Draw order:** reversing the pieces' draw order hides the fault, which shows depth is not being tested.
- **Untextured materials:** the same meshes with untextured materials occlude correctly. The textured shadow blobs then paint over the pieces, though.
- **ES2:** with `-Dprism.order=es2` the log shows `Prism pipeline name = com.sun.prism.es2.ES2Pipeline` and everything renders correctly, still at HiDPI.

Consequences:

- **Every JVM that shows the board must run with `-Dprism.order=es2`:** the `:dev` and `:test` aliases set it, and the packaged app's jpackage `--java-options` must too.
- **It has to be a JVM option:** `System/setProperty` from `-main` is too late, because loading `clechecs.ui.board3d` already initialises Prism's settings.
- **Shadow blobs:** the blobs are translucent, so they sit in the scene graph before the pieces. They can then never be painted over a piece on any pipeline.

## Linux on arm64: Fedora Asahi Remix, 13 December 2026

On a Mac mini under Fedora Asahi Remix 45 (aarch64, a kernel with 16 KiB pages, KDE Plasma 6.8
on Wayland, Mesa 26.2.8 on the Apple M1's graphics), in the working folder at `1d10cf4`, by a
Claude session there at Jonathan's word. The release had a Linux zip for x64 only.

The toolchain: OpenJDK 25.0.5 to run on, and the `jlink` and `jpackage` of OpenJDK 27.0.1
(`java-latest-openjdk-devel`), both from `dnf`; the Clojure CLI 1.12.8 from its Linux installer
with `--prefix ~/.local`, because Fedora's `clojure` package is the language jar without the
command line tools. JavaFX 27.0.1 has `linux-aarch64` jars on Maven Central, and the CLI picked
them by itself.

| What | Result |
|---|---|
| `clojure -Srepro -M:test -e :slow` | 160 tests, 1282 assertions, no failures. |
| `clojure -Srepro -M:run`, at first | **Failed**: `Error initializing QuantumRenderer: no suitable pipeline found`. The verbose log: `Failed Graphics Hardware Qualifier check. System GPU doesn't meet the es2 pipe requirement`. |
| Why | On Linux JavaFX starts ES2 only when the driver's vendor string is on its list (AMD, Intel, Nvidia, nouveau, X.Org). Here `glxinfo` gives vendor `Mesa`, renderer `Apple M1 (G13G B1)`, OpenGL 4.6. With `prism.order=es2` there is nothing to fall back to. |
| The fix | `-Dprism.forceGPU=true` skips the check. `clechecs.main` now sets it on Linux, before any JavaFX class is loaded, unless the command line already did. With it the log shows `Initialized prism pipeline: com.sun.prism.es2.ES2Pipeline` and the window opens. The Mac is not touched. The ThinkPad's Intel card passed the check before, so nothing changes for it, but the x64 package has not been rebuilt or run since. |
| The picture | `clojure -Srepro -J-Dprism.forceGPU=true -M:dev -m clechecs.demo app <dir>`: the board, the pieces in the right order of depth, the menus, the move list and the trays, as on the Mac. The scenarios do not go through `main`, hence the flag on the command line. |
| `clojure -Srepro -T:build release` | `target/dist/Clechecs/`, 106 MB, and `Clechecs-1.0.0-linux-arm64.zip`. The jar holds JavaFX's aarch64 libraries only; `link-runtime!` took the path for a JDK without `jmods`, as on the ThinkPad. |
| The packaged app | `target/dist/Clechecs/bin/Clechecs` ran for twenty seconds, until it was stopped, on its own Java, printing only one GDK warning (`XSetErrorHandler() called with a GDK error trap pushed`). |
| `clojure -Srepro -T:build install` | `~/.local/share/clechecs` and `~/.local/share/applications/clechecs.desktop`. The zip was made again from the folder that was installed, so the two are the same build. |

Not tried on arm64: the full test run with the slow tests, the other scenarios, the engine's
speed.

Seen by Jonathan the same day, after the package was published, of the three apps installed
then (Cléchecs, Cleckers and Desdemona): "all three work like a charm", and then, asked about
the points still open, "all manual checks pass": the window on the screen, its icon in KDE's
launcher and task bar, and a game.

### Published

At Jonathan's word the zip was added to release 1.0.0 as `Clechecs-1.0.0-linux-arm64.zip`
(46,411,415 bytes, SHA-256
`5b4c59f8209f14c74919f68f5f8e740128d807d084d352630feeda47af4d3eaa`), and the release notes
and the README now give both Linux zips. It is built from the source after the fix above,
which is later than the `v1.0.0` tag, as the x64 zip's source also was.
