# Cléchecs — design

Date: 2026-11-30
Status: approved by Jonathan, 2026-11-30

Throughout this document, **decided** means Jonathan chose it in conversation;
**my call** means Claude filled it in and Jonathan has not explicitly agreed to it.

## 1. Intent

Cléchecs is a Mac desktop chess app written in Clojure. It is a fresh take on
Jonathan's Swift app *Diamond Chess* (`../Diamond Chess`), keeping its spirit — a
quick game against the computer or another human, a no-nonsense interface, and the
hand-drawn pieces by Ella Huston — while adding two things Diamond Chess does not
have: a much stronger engine, and pieces that stand up in three dimensions.

It is one of a series of language experiments (Icon, Clojure, jank) in which
Jonathan revives or extends his game projects. So the code itself matters, not just
the result: it should be a good example of a Clojure desktop app built with cljfx
and shipped with jpackage.

## 2. Goals

1. A double-clickable `Cléchecs.app` for Apple-silicon macOS that needs no Java
   installed.
2. Ella's twelve drawings, unaltered, as thick die-cut "standing cutout" pieces on a
   3D board.
3. An engine that is far stronger than Diamond Chess's, with levels from easily
   beatable up to its full strength.
4. Everything Diamond Chess does, plus the additions in §6.
5. Rules-complete chess: castling, en passant, promotion to any piece, checkmate,
   stalemate, threefold repetition, the 50-move rule, insufficient material.

## 3. Non-goals

Clocks; online or network play; talking to external engines (UCI); an analysis or
position-editing mode; iOS or Intel/Windows/Linux builds; App Store submission,
Developer ID signing, notarization.

## 4. Anti-goals

Things that would make this a failure even if it technically works:

- **Losing the charm of the drawings.** No redrawing, smoothing, recolouring or
  "improving" the art. The slab is cut to the drawing; the drawing is the face.
- **A board that feels sluggish.** Dragging and move animation must be smooth, and
  the window must never freeze while the engine thinks.
- **Fuss.** No settings sprawl, no toolbars full of buttons. Menus plus the board.
- **An engine that can cheat or hang.** No illegal moves, ever; thinking can always
  be interrupted.

## 5. Constraints

- macOS on arm64. Tooling already on the machine: Clojure CLI 1.12.7, Homebrew
  OpenJDK 27.0.1.1 (includes `jpackage`), Leiningen, Babashka.
- cljfx's latest release is 1.10.366 and declares old OpenJFX versions; OpenJFX
  27.0.1.x exists on Maven Central. Whether cljfx + OpenJFX 27 run cleanly on JDK 27
  is **unverified** and is the first thing the risk check (§10) settles.
- JavaFX 3D is basic: Phong lighting, no cast shadows, no alpha-tested textures
  (transparent texels still write depth, which causes sorting glitches).
- The art: `Diamond Chess/Assets.xcassets/<Colour> <Kind>.imageset/*.png`, twelve
  RGBA images roughly 310–480 px wide by 700–820 px tall. Measured: each is a single
  solid opaque silhouette on a fully transparent background, with about 1–2 %
  semi-transparent edge pixels and no interior holes. Black pieces are black fill
  with white linework; white pieces are white fill with black linework.
- The project lives in `/Users/jonathanhuston/Claude/developer/clechecs` (empty
  today). It must be its own git repository (**my call**) — the enclosing git root is
  currently the home directory.

## 6. What the app does

### Kept from Diamond Chess (decided)

- Three ways to play: White vs. Computer, Computer vs. Black, Human vs. Human, with
  the same shortcuts (⇧⌘W, ⇧⌘B, ⇧⌘H). Choosing one starts a new game.
- Flip board (⇧⌘F).
- Captured-piece trays.
- Kings fall over at the end: the loser's king on checkmate, both kings on a draw.
- Status in the window title, in the same style: whose turn or the result
  (`1–0`, `0–1`, `½–½`), the level name when a computer is playing, and the last
  move.
- Credits: "Pieces designed by Ella Huston", © Jonathan Huston.

### Added (proposed by Claude, accepted without change)

- Legal-move highlights for the picked-up piece; last-move highlight; a check
  indicator on the king's square.
- Click-to-move (click piece, click square) as well as drag-and-drop.
- Animated moves, including the computer's, castling, and captures.
- A promotion chooser (queen, rook, bishop, knight) shown when a pawn reaches the
  last rank, replacing Diamond Chess's click-to-cycle with a five-second wait.
- Undo and redo (⌘Z, ⇧⌘Z). Against the computer, undo takes back the computer's
  reply and the human's move together, and interrupts the engine if it is thinking.
- A move list in standard algebraic notation.
- Save and open PGN; copy and paste a position as FEN.
- Hint: the engine suggests a move for the side to move, shown as a highlight.
- Draws by threefold repetition and the 50-move rule (declared automatically).
- More levels: Diamond Chess's Terrible / Novice / Decent keep their names and stay
  beatable; stronger levels are added above them.

### Layout

```
┌───────────────────────────────────┬────────────┐
│                                   │ captured   │
│   3D board, tilted toward the     │ (one side) │
│   player; cutouts standing;       ├────────────┤
│   drag empty space to orbit,      │ 1. e4  e5  │
│   scroll to zoom                  │ 2. Nf3 Nc6 │
│                                   │ …          │
│                                   ├────────────┤
│                                   │ captured   │
│                                   │ (other)    │
└───────────────────────────────────┴────────────┘
```

Native Mac menu bar. Menus (**my call** on exact arrangement):

- **Cléchecs** — About, Quit.
- **Game** — the three new-game commands; Undo; Redo; Hint; Open PGN…; Save PGN…;
  Copy FEN; Paste FEN.
- **Level** — one item per level, ⌘1…⌘n, disabled in Human vs. Human.
- **View** — Flip Board; Reset View.

## 7. The pieces and the board

**Decided:** standing cutouts. Each drawing becomes a thick slab cut to its outline,
like a wooden standee, upright on a 3D board seen at a tilt.

My calls, all open to correction once Jonathan sees them on screen:

- **Real geometry.** At startup the app traces each image's alpha outline,
  simplifies it to a polygon, and builds a closed mesh: front face and back face
  textured with the drawing (back mirrored), joined by a wall around the outline.
  This avoids JavaFX's transparency glitches and gives a true edge that catches
  light. Wall colour: a plain tone per side that matches the piece (pale for white,
  near-black for black).
- **Proportions (decided): as drawn.** Every slab keeps its drawing's own aspect
  ratio; nothing is stretched. Diamond Chess does stretch them (it forces every
  non-pawn into a 64×80 box and pawns into 40×64, widening each drawing 1.3–1.9×);
  Cléchecs does not reproduce that. The same holds for the flat images in the trays
  and the promotion chooser.
- **Sizes (my call).** One scale for all non-pawn pieces, chosen so the widest
  (the bishop) is about 0.6 of a square wide; that makes the pieces roughly
  0.45–0.6 square wide and a little over one square tall, close to a real set.
  Pawns use a smaller scale, about three-quarters of that, so they are visibly
  shorter. Each drawing's native pixel size is otherwise respected, so pieces
  differ slightly in height as drawn.
- **Thickness** about one-eighth of a square.
- **Pieces turn to face the camera** about their vertical axis as the view orbits,
  so the artwork is always readable and never seen edge-on.
- **Camera.** Perspective, tilted so that every square stays visible and clickable
  behind the tallest piece in front of it. With pieces over a square tall this
  means looking down fairly steeply (around 55–60° from the horizontal), which
  foreshortens the art; an accepted cost of the tall proportions. Orbit by dragging empty space; tilt is
  limited so the view can go neither flat to the horizon nor fully overhead (where
  slabs would shrink to lines). Scroll zooms within limits. Reset View restores the
  default. Flip Board swings the camera to the other side.
- **Shadows** are faked with a soft dark blob under each piece.
- **Board colours.** Start from what Diamond Chess shows on screen
  (`Diamond Chess/Screenshots/Board1.png`): near-black and mid-grey squares on a
  black surround, which lets both the white and the black drawings read on either
  square. Adjust by eye under 3D lighting only if a slab gets lost against its
  square. To be judged from the risk check's screenshot.
- **Moving a piece.** Picked-up pieces lift off the board and follow the pointer
  across a plane above it; legal targets light up; dropping on an illegal square
  glides the piece home. Captured pieces lift away and appear in the tray.
- **Falling kings.** The king slab tips over onto the board. The two "Dead King"
  images from Diamond Chess are not used.
- **Trays and promotion chooser** are ordinary 2D views using the flat drawings.

## 8. Approaches

### UI toolkit

- **cljfx + jpackage — chosen (decided).** JavaFX has a built-in 3D scene and the
  native Mac menu bar, jpackage is its usual packaging route, and the JVM suits a
  fast engine.
- HumbleUI — 2D only, alpha-stage, no native menus.
- ClojureScript + Tauri/Electron — better-looking 3D via three.js, but the engine
  would run in JavaScript, against the stronger-engine goal.

### What "3D" means

- **Standing cutouts — chosen (decided).** Keeps the linework intact.
- Embossed tokens on a flat top-down board — cheapest, but only 2.5D.
- Sculpted solids — closest to a real set, but reinterprets the drawings.

### Engine style

- **Fast core — chosen (decided).** Inside the engine, the position is primitive
  arrays and longs mutated in place with make/unmake, fully type-hinted. Reads more
  like C than Clojure; searches much deeper.
- Idiomatic immutable Clojure throughout — nicer to read, likely tens of times
  slower.

### How cljfx and the 3D board fit together

- **Hybrid — chosen (decided).** cljfx owns the window, menus, move list, trays and
  dialogs, all derived from one state atom. The 3D board is a self-contained
  JavaFX component driven imperatively.
- All-declarative — purest cljfx, but every drag and animation frame would go
  through cljfx's diffing.
- Plain JavaFX interop without cljfx — dropped; cljfx is the point.

## 9. Structure

Namespaces and their responsibilities (**my call**; names may change):

| Namespace | Responsibility | Style |
|---|---|---|
| `clechecs.engine.board` | Internal position, make/unmake, Zobrist hashing | fast core |
| `clechecs.engine.movegen` | Legal move generation, attack detection | fast core |
| `clechecs.engine.eval` | Static evaluation | fast core |
| `clechecs.engine.search` | Search, time control, cancellation | fast core |
| `clechecs.engine.book` | Opening book | data |
| `clechecs.engine` | The only door into the engine (below) | boundary |
| `clechecs.game` | Game state and rules of play as pure functions | idiomatic |
| `clechecs.notation` | SAN, PGN, FEN | idiomatic |
| `clechecs.ui.cutout` | Image outline → slab mesh | mostly pure |
| `clechecs.ui.board3d` | The 3D board component | imperative interop |
| `clechecs.ui.app` | cljfx state, events, views, menus | declarative |
| `clechecs.prefs` | Saved preferences | idiomatic |
| `clechecs.main` | `-main` | — |

**The engine boundary.** Outside the engine, a position is an ordinary immutable
Clojure value and a move is a small map or keyword-ish value. `clechecs.engine`
exposes roughly: legal moves for a position; the position after a move; position
status (check, mate, stalemate, insufficient material); and "search this position
with these limits", which runs on a background thread, reports its best move, and
can be cancelled. Nothing outside the engine touches its arrays.

**Game state** is a value holding the starting position, the list of moves played,
a redo list, who is human, the level, and the result. Undo is dropping the last
move(s). Repetition and 50-move detection belong here and inside search.

**The 3D board component** is handed: a position to show, which side is at the
bottom, what to highlight, and whether input is allowed. It can be told to animate
a move. It reports back one thing: "the user tried to move from here to there"
(plus a promotion choice). It knows no chess rules beyond the legal-target list it
is given.

**Preferences** (level, mode, window size) are saved to
`~/Library/Application Support/Clechecs/prefs.edn` (**my call**). Games are not
auto-saved.

**Build:** `deps.edn` with tools.build (**my call**; connect4 uses Leiningen, but
tools.build is the more direct route to a jpackage-ready jar). Bundle identifier
`com.jonathanhuston.clechecs`, following Diamond Chess's. Display name "Cléchecs";
ASCII `clechecs` everywhere a path or identifier is needed. Interface text in
English.

## 10. Order of work

1. **Risk check (throwaway).** Three small experiments whose code is discarded:
   cljfx with OpenJFX 27 opening a window on JDK 27; one extruded knight standing
   on a few lit squares; a jpackage'd hello-world `.app` that launches. Jonathan
   sees a screenshot of the knight (as drawn, with a Diamond-Chess-style stretched
   one beside it for comparison) before the real work starts. If any of the three
   fails, stop and come back to him with options.
2. **Engine, headless.** Fully tested from the REPL and test runner before any UI.
3. **Game and notation layers.**
4. **UI**: cutout meshes, 3D board, cljfx shell.
5. **Packaging** with jpackage; app icon.

## 11. Engine

Required (**my call** on the list; the fast-core style is decided):

- Iterative deepening alpha-beta with a transposition table, quiescence search,
  move ordering (hash move, captures by value, killers, history), null-move
  pruning, late-move reductions, and check extensions.
- Evaluation: material, tapered piece-square tables, pawn structure (doubled,
  isolated, passed), mobility, king safety, bishop pair, and endgame knowledge
  sufficient to mate with king and queen or king and rook.
- Repetition and 50-move awareness inside the search.
- An opening book that contains at least Diamond Chess's lines
  (`Shared/Openings.swift`) and is used the way Diamond Chess uses it: random
  choice among matching lines, and not at the lowest level.
- Levels. The three original names stay, and each should play about as strongly as
  its Diamond Chess namesake (**my call**). The yardstick is a test-only "Diamond
  mimic": a plain alpha-beta with Diamond Chess's evaluation terms at its real
  depths — Terrible, Novice and Decent search 2, 3 and 4 plies there (strength N is
  N+1 plies, one more in the endgame, plus a mate-in-one check; see
  `Shared/Game.swift`). Each low level is tuned until it scores roughly even
  against its mimic. Jonathan play-tests the low levels once the UI exists and has
  the final say on how they feel.
- The levels above them are set by thinking time, with the top level at a few
  seconds per move. Names for the new levels: Strong, Fierce (**my call**).
- Search runs off the UI thread and stops promptly when cancelled.

How "stronger" is checked:

- **Correctness:** perft node counts match published values for the standard test
  positions (start position to depth 5, "Kiwipete" to depth 4, and the usual
  en-passant/promotion/castling stress positions).
- **Tactics:** a set of mate-in-N and win-material positions solved within the top
  level's time.
- **Ladder:** in automated self-play, each level clearly outscores the level below
  it, and the top level wins essentially every game against the Diamond mimic at
  its strongest setting (Decent, four plies).
- **Speed:** positions per second and depth reached are measured and reported, not
  promised in advance.

## 12. Testing

- Engine: as §11, with clojure.test.
- Game and notation: unit tests, including SAN and PGN round-trips and each draw
  rule.
- Cutout tracing: unit tests that each of the twelve images yields a closed mesh.
- UI: launched and exercised by hand and by screenshot; not unit-tested.
- Packaged app: built, launched, and a game played.

## 13. Left to the builder

- Board representation inside the fast core (bitboards in longs with a mailbox
  array is the expected choice, since `long` is Clojure's native primitive).
- Exact evaluation terms and weights; how the weak levels are weakened (depth cap,
  evaluation noise, or both), tuned by the ladder test.
- Size and content of the opening book beyond Diamond Chess's lines.
- Outline-tracing and triangulation method; mesh detail level.
- Exact camera angles, lighting, colours, slab thickness and animation timing —
  starting from §7 and adjusted by eye, with Jonathan having the final say.
- Whether the app bundles JavaFX as classpath jars or a jlink'd runtime.
- How About and Quit hook into the Mac application menu.
- The app icon: proposed as the white knight drawing on a dark ground; easy to
  swap.
- Version pins.
