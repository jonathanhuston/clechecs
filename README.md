# Cléchecs

Cléchecs is a chess program for the Mac with a 3D board, where the pieces are hand-drawn drawings that stand on the squares like cardboard cutouts. Play the computer at one of three strengths, or another person at the same machine.

Pieces designed by Ella Huston. © 2026 Jonathan Huston.

## Requirements

An Apple-silicon Mac. To build it you also need JDK 27 (with `jpackage`) and the Clojure CLI. The finished app needs no Java.

## Run

    clojure -Srepro -M:run

## Test

    clojure -Srepro -M:test -e :slow     # fast tests
    clojure -Srepro -M:test              # everything

## Measure

    clojure -Srepro -M:dev -m clechecs.bench    # search speed
    clojure -Srepro -M:dev -m clechecs.ladder   # self-play ladder for the levels

## Demo scenarios

Render the board, or the whole app, through a scripted scenario into PNGs:

    clojure -Srepro -M:dev -m clechecs.demo all /tmp/shots
    clojure -Srepro -M:dev -m clechecs.demo app /tmp/shots

The scenario names are listed at the top of `dev/clechecs/demo.clj`.

## Package

    clojure -Srepro -T:build package

This makes `target/dist/Cléchecs.app`, about 91 MB with a trimmed Java runtime inside (146 MB with jpackage's default full runtime). `clean`, `uber` and `icon` can be run on their own. The icon is drawn by `package/make-icon.clj`.

The app is unsigned. On another Mac, open it the first time with right-click, then Open.

## Source

- `src/clechecs/engine/`: move generation, search, evaluation, opening book, the three levels
- `src/clechecs/engine.clj`, `position.clj`, `game.clj`, `notation.clj`: the public engine interface, positions, game state and move lists
- `src/clechecs/prefs.clj`: saved settings
- `src/clechecs/ui/`: the cljfx window (`app.clj`), the 3D board (`board3d.clj`), the cutout meshes (`cutout.clj`)
- `resources/clechecs/`: piece drawings, opening book, stylesheet
- `dev/`: bench, ladder and demo scenarios; `test/`: tests
- `build.clj`, `package/`: packaging and the icon

## Two JVM flags

Any JVM showing the board needs `--enable-native-access=ALL-UNNAMED` (JavaFX loads native libraries) and `-Dprism.order=es2` (JavaFX 27's default Metal pipeline paints far pieces over near ones). The run alias and the app bundle already pass both.
