# Cléchecs Refinements Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add four refinements Jonathan asked for after playing the first build: stronger markings on the white pieces, a Computer vs. Computer mode, a Show Highlights toggle, and a Touch-Move toggle.

**Architecture:** Nothing structural changes. Every rule goes into the pure state machine `clechecs.ui.logic` with tests; the board component `clechecs.ui.board3d` gains two small capabilities (hide target markers, lock a selection); the shell `clechecs.ui.app` gains menu items and maps the new effects; `clechecs.ui.cutout` gains the image that is actually displayed for each piece.

**Tech Stack:** as the main plan (Clojure, cljfx 1.10.366, OpenJFX 27, tools.build, jpackage).

**Spec:** `docs/superpowers/specs/2026-12-01-clechecs-refinements-design.md` (extends `2026-11-30-clechecs-design.md`).

## Global Constraints

- Everything in the main plan's Global Constraints still holds, with its amendments: always `clojure -Srepro …`; fast tests `clojure -Srepro -M:test -e :slow`, full `clojure -Srepro -M:test`; JavaFX JVMs run with `--enable-native-access=ALL-UNNAMED` and `-Dprism.order=es2` (the `:run`, `:dev`, `:test` aliases and `clechecs.main` see to it); nothing outside `clechecs.engine.*` touches engine internals; all rules of behaviour live in `clechecs.ui.logic`, never in `clechecs.ui.app`.
- Work on branch `build` in `/Users/jonathanhuston/Claude/developer/clechecs`.
- The source PNGs in `resources/clechecs/pieces/` are not modified.
- With both new toggles at their defaults (Show Highlights on, Touch-Move off) and outside Computer vs. Computer, the app behaves exactly as before; every existing test stays unaltered and green.
- Preferences written by the first build (without the new keys) load with the new keys at their defaults.
- New menu copy, exact: `Computer vs. Computer`, `Show Highlights`, `Touch-Move`.
- A task's commit step means: run the fast suite, then commit.

## Review Focus

1. **Old preferences file.** A prefs file from the first build, or one with a non-boolean in a new key: the app starts with the defaults for the new keys. → Task 2 (mode), Tasks 3 and 4 (toggles).
2. **Switching a toggle mid-action.** Show Highlights turned off while a hint is being computed or shown; Touch-Move turned off while a piece is touched; either toggled while the computer is thinking or a move is animating: nothing is left stuck, markings match the setting at once. → Tasks 3, 4.
3. **Touch-Move dead ends.** The touched piece must always still be movable: a piece with no legal move never becomes touched; after Undo, New Game, Paste or Open the obligation is gone; a cancelled promotion leaves the pawn touched and still able to promote. → Task 4.
4. **Computer vs. Computer never stalls or runs away.** It starts by itself, continues after every move, stops at game end, and stops at once when another New Game is chosen (the outstanding search is cancelled and its reply ignored); Undo, Redo, Hint and board input do nothing. → Task 2.
5. **Both toggles together.** Highlights off and Touch-Move on: the touched piece is still visibly in hand and can be moved by click or drag. → Task 4.

---

### Task 1: Stronger markings on the white pieces

**Files:**
- Modify: `src/clechecs/ui/cutout.clj`, `test/clechecs/ui/cutout_test.clj`, `src/clechecs/ui/board3d.clj`, `src/clechecs/ui/app.clj`, `package/make-icon.clj`, `dev/clechecs/demo.clj`
- Regenerate: `package/Clechecs.icns`, `docs/screenshots/icon.png`, the board and app screenshots in `docs/screenshots/`
- Create: `docs/screenshots/white-markings-before.png`, `docs/screenshots/white-markings-after.png`

**Produces:**
- `(cutout/display-image piece) → java.awt.image.BufferedImage` — the picture shown for a piece. For a black piece it is `(piece-image piece)`. For a white piece it is the black piece of the same kind with each pixel's red, green and blue replaced by 255 minus its value and alpha unchanged, memoised. Same width and height as `(piece-image piece)`.
- Every place that shows a piece's drawing uses `display-image`: the slab face textures in `board3d`, the tray and promotion-chooser images in `app`, and the icon script. `piece-image` and `piece-outline` are unchanged and still drive the outlines.

- [ ] **Step 1: Capture "before".** Run the demo's `board` scenario and save its picture as `docs/screenshots/white-markings-before.png`.
- [ ] **Step 2: Write the failing tests**

```clojure
(deftest display-images
  (doseq [k ["K" "Q" "R" "B" "N" "P"]
          :let [w (keyword (str "w" k)) b (keyword (str "b" k))
                dw (c/display-image w) raw (c/piece-image w) bl (c/piece-image b)]]
    (is (identical? bl (c/display-image b)) "black pieces are shown as drawn")
    (is (= [(.getWidth raw) (.getHeight raw)] [(.getWidth dw) (.getHeight dw)]))
    (is (identical? dw (c/display-image w)) "built once")
    (testing "every pixel is the black drawing with colours swapped and alpha kept"
      (is (every? true?
                  (for [y (range 0 (.getHeight bl) 7) x (range 0 (.getWidth bl) 7)
                        :let [p (.getRGB bl x y) q (.getRGB dw x y)]]
                    (and (= (unsigned-bit-shift-right p 24) (unsigned-bit-shift-right q 24))
                         (= (bit-and 0xffffff q) (bit-and 0xffffff (bit-not p))))))))
    (testing "more dark ink than the thin original"
      (let [dark (fn [img] (count (for [y (range 0 (.getHeight img) 3) x (range 0 (.getWidth img) 3)
                                         :let [p (.getRGB img x y)]
                                         :when (and (> (unsigned-bit-shift-right p 24) 200)
                                                    (< (bit-and 0xff p) 80))] 1)))]
        (is (> (dark dw) (dark raw)))))))
```

- [ ] **Step 3: Run tests** — expect failure: `display-image` not defined.
- [ ] **Step 4: Implement `display-image`; switch `board3d`, `app` and `make-icon.clj` to it.**
- [ ] **Step 5: Run the fast suite** — expect pass, existing tests unaltered.
- [ ] **Step 6: Regenerate and look.** Run the demo's `all` and app scenarios; save the new `board` picture as `docs/screenshots/white-markings-after.png`; replace the committed screenshots with the new ones; regenerate the icon (`clojure -Srepro -T:build icon` after deleting the old `.icns`) and its preview. Look at before and after side by side: the white pieces' linework must be clearly stronger, the drawings recognisably the same, the white slabs still white with no dark fringe at their edges, trays and chooser consistent with the board.
- [ ] **Step 7: Commit.**

### Task 2: Computer vs. Computer

**Files:**
- Modify: `src/clechecs/prefs.clj`, `test/clechecs/prefs_test.clj`, `src/clechecs/ui/logic.clj`, `test/clechecs/ui/logic_test.clj`, `src/clechecs/ui/app.clj`, `dev/clechecs/demo.clj`, `README.md`

**Produces:**
- Mode `:computer-vs-computer`: players `{:white :computer :black :computer}`, not flipped, accepted by `prefs/load-prefs`.
- `logic`: in this mode `:undo`, `:redo`, `:hint` and `:board-move` change nothing (`:board-move` still answers `[[:snap-back]]`); `input-sides` is `#{}`; `menu-state` reports Undo, Redo and Hint unavailable and Level available; the computer is asked to think at the start and after every `:animation-done` until the game ends.
- `app`: Game menu item `Computer vs. Computer`, accelerator ⇧⌘M, after `Human vs. Human`.
- Demo scenario `app-cvc`: starts a game in the mode at the Terrible level, waits until at least six plies have been played, prints the ply count and the title, snapshots, then dispatches `{:type :new-game :mode :human-vs-human}` and prints the ply count (0) and whether any `clechecs-search` thread is alive two seconds later (none).

- [ ] **Step 1: Write the failing tests**

```clojure
;; prefs_test
(deftest computer-vs-computer-mode-is-saved
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (prefs/save-prefs! f (assoc prefs/defaults :mode :computer-vs-computer))
    (is (= :computer-vs-computer (:mode (prefs/load-prefs f))))))

;; logic_test (helpers run, fx-of, s0 as in the existing file)
(deftest computer-vs-computer
  (let [[s fx] (run s0 {:type :new-game :mode :computer-vs-computer})
        [_ {:keys [search-id]}] (first (fx-of fx :think))]
    (is (not (:flipped? s))) (is (:thinking? s)) (is (= 1 (count (fx-of fx :think))))
    (is (= #{} (l/input-sides s)))
    (is (= "White's turn  –  Novice" (l/title s)))
    (is (not-any? (l/menu-state s) [:undo :redo :hint])) (is (:level (l/menu-state s)))
    (testing "it keeps going by itself"
      (let [[s1 fx1] (run s {:type :engine-move :search-id search-id :move {:from 12 :to 28}})
            [s2 fx2] (run s1 {:type :animation-done})]
        (is (= 1 (count (fx-of fx1 :animate)))) (is (empty? (fx-of fx1 :think)))
        (is (= 1 (count (fx-of fx2 :think)))) (is (:thinking? s2))
        (testing "undo, redo, hint and the board do nothing"
          (doseq [e [{:type :undo} {:type :redo} {:type :hint}]]
            (is (= [s2 []] (l/step s2 e))))
          (is (= [s2 [[:snap-back]]] (l/step s2 {:type :board-move :from 52 :to 36}))))
        (testing "another New Game stops it"
          (let [[s3 fx3] (run s2 {:type :new-game :mode :human-vs-human})
                [_ {id2 :search-id}] (first (fx-of fx2 :think))]
            (is (= 1 (count (fx-of fx3 :cancel-search)))) (is (not (:thinking? s3)))
            (is (= [s3 []] (l/step s3 {:type :engine-move :search-id id2 :move {:from 52 :to 36}})))))))
    (testing "it stops at the end of the game"
      (let [mate (assoc s :thinking? false
                        :game (reduce #(g/play %1 (p/parse-uci %2)) (:game s) ["f2f3" "e7e5" "g2g4" "d8h4"]))
            [s' fx'] (run (assoc mate :animating? true) {:type :animation-done})]
        (is (empty? (fx-of fx' :think))) (is (= [[:topple #{:white}]] (fx-of fx' :topple)))
        (is (not (:thinking? s')))))))
```

`menu-state`'s exact shape is whatever the existing function returns; the assertions above assume keys `:undo`, `:redo`, `:hint`, `:level` with truthy meaning "available" — adapt the two `menu-state` lines to the existing shape without weakening them.

- [ ] **Step 2: Run tests** — expect failure.
- [ ] **Step 3: Implement** in `prefs`, `logic`, `app` (menu item only) and the demo scenario; add the mode to the README's description of the ways to play.
- [ ] **Step 4: Run the fast suite and the `app-cvc` scenario** — expect pass; the scenario prints at least 6 plies, then 0 plies and no live search thread.
- [ ] **Step 5: Commit.**

### Task 3: Show Highlights

**Files:**
- Modify: `src/clechecs/prefs.clj`, `test/clechecs/prefs_test.clj`, `src/clechecs/ui/logic.clj`, `test/clechecs/ui/logic_test.clj`, `src/clechecs/ui/board3d.clj`, `src/clechecs/ui/app.clj`, `dev/clechecs/demo.clj`, `README.md`

**Produces:**
- `prefs/defaults` gains `:highlights? true`; `load-prefs` accepts only a boolean for it.
- `logic` event `{:type :set-highlights :on? boolean}`. It stores the value in `[:prefs :highlights?]`, and returns, in order: `[:cancel-search]` if a hint search was outstanding; `[:show-targets on?]`; `[:highlights m]`; `[:save-prefs prefs]`. An event that does not change the value returns the state unchanged and no effects.
- With highlights off: every `[:highlights m]` effect carries `{:last-move nil :check nil :hint nil}`; `:hint` does nothing; `:hint` in the state is nil; `menu-state` reports Hint unavailable; `menu-state` also reports the toggle's value so the menu can show its check mark.
- `logic/init` reflects the saved value, and the start-up `:new-game` step emits `[:show-targets on?]` once so the board matches the preference from the first frame.
- `(board3d/set-show-targets! c on?)` — when off, the legal-target markers are never drawn (targets are still asked for and still decide where a piece may be dropped), and a piece selected by a click is raised 0.12 above the board while selected and lowered when deselected or moved. When on, behaviour and look are exactly as before.
- `app`: maps `[:show-targets b]` to `board3d/set-show-targets!`; Game menu gains a check item `Show Highlights` (after `Hint`), checked from `menu-state`, dispatching `:set-highlights` with the opposite value.
- Demo scenario `highlights-off`: with targets hidden, clicks the g1 knight and snapshots (knight raised, no markers), clicks f3 and snapshots after the move (no last-move marking); prints what `on-move` was called with. App scenario `app-highlights-off`: dispatches `:set-highlights false`, plays e2–e4, waits for the reply, snapshots, prints the `menu-state`.

- [ ] **Step 1: Write the failing tests**

```clojure
;; prefs_test
(deftest highlights-preference
  (is (true? (:highlights? prefs/defaults)))
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (spit f "{:level :decent :mode :human-vs-human :window {:width 1000 :height 700}}")
    (is (true? (:highlights? (prefs/load-prefs f))) "a first-build file gets the default")
    (spit f "{:highlights? \"no\"}")
    (is (true? (:highlights? (prefs/load-prefs f))))
    (spit f "{:highlights? false}")
    (is (false? (:highlights? (prefs/load-prefs f))))))

;; logic_test
(def blank {:last-move nil :check nil :hint nil})
(deftest highlights-toggle
  (is (= [s0 []] (l/step s0 {:type :set-highlights :on? true})) "no change, no effects")
  (let [[off fx] (run s0 {:type :set-highlights :on? false})]
    (is (false? (get-in off [:prefs :highlights?])))
    (is (= [[:show-targets false] [:highlights blank] [:save-prefs (:prefs off)]] fx))
    (is (= [off []] (l/step off {:type :hint})))
    (is (not (:hint (l/menu-state off))))
    (testing "moves are made without markings"
      (let [[s fx] (run off {:type :board-move :from 12 :to 28})]
        (is (= 1 (count (fx-of fx :animate))))
        (is (every? #(= blank (second %)) (fx-of fx :highlights)))))
    (testing "check is not marked either (Ra1-a8+ would mark e8 with highlights on)"
      (let [rook-check (g/new-game {:players {:white :human :black :human}
                                    :start (p/parse-fen "4k3/8/8/8/8/8/8/R3K3 w - - 0 1")})
            [_ fx-off] (run (assoc off :game rook-check) {:type :board-move :from 0 :to 56})
            [_ fx-on]  (run (assoc s0 :game rook-check) {:type :board-move :from 0 :to 56})]
        (is (= 1 (count (fx-of fx-off :animate))))
        (is (every? #(= blank (second %)) (fx-of fx-off :highlights)))
        (is (= 60 (:check (second (last (fx-of fx-on :highlights))))))))
    (testing "turning it back on restores the markings"
      (let [[moved] (run off {:type :new-game :mode :human-vs-human} {:type :board-move :from 12 :to 28})
            [on fx] (run moved {:type :set-highlights :on? true})]
        (is (true? (get-in on [:prefs :highlights?])))
        (is (= [:show-targets true] (first fx)))
        (is (= [12 28] (:last-move (second (first (fx-of fx :highlights)))))))))
  (testing "turning it off cancels a hint in progress and clears a shown hint"
    (let [[hinting fx] (run s0 {:type :hint})
          [_ {:keys [search-id]}] (first (fx-of fx :hint-search))
          [off fx2] (run hinting {:type :set-highlights :on? false})]
      (is (= [:cancel-search] (first fx2))) (is (not (:hinting? off)))
      (is (= [off []] (l/step off {:type :hint-result :search-id search-id :move {:from 12 :to 28}})))
      (let [[shown] (run hinting {:type :hint-result :search-id search-id :move {:from 12 :to 28}})
            [off2 fx3] (run shown {:type :set-highlights :on? false})]
        (is (nil? (:hint off2))) (is (= blank (second (first (fx-of fx3 :highlights)))))))))
(deftest start-up-tells-the-board
  (let [[_ fx] (run (l/init (assoc prefs/defaults :highlights? false)) {:type :new-game :mode :white-vs-computer})]
    (is (= [[:show-targets false]] (fx-of fx :show-targets)))))
```

- [ ] **Step 2: Run tests** — expect failure.
- [ ] **Step 3: Implement** in `prefs`, `logic`, `board3d`, `app`, the two demo scenarios, and one README line.
- [ ] **Step 4: Run the fast suite and both scenarios; look at the pictures** — raised knight with no markers; no last-move marking after the move; with the toggle on, `highlights.png` regenerated by the existing scenario is unchanged in character.
- [ ] **Step 5: Commit.**

### Task 4: Touch-Move

**Files:**
- Modify: `src/clechecs/prefs.clj`, `test/clechecs/prefs_test.clj`, `src/clechecs/ui/logic.clj`, `test/clechecs/ui/logic_test.clj`, `src/clechecs/ui/board3d.clj`, `src/clechecs/ui/app.clj`, `dev/clechecs/demo.clj`, `README.md`

**Consumes:** Task 3's `set-show-targets!` and raised selection.

**Produces:**
- `prefs/defaults` gains `:touch-move? false`; `load-prefs` accepts only a boolean for it.
- `logic` state key `:touched` (a square or nil) and events:
  - `{:type :set-touch-move :on? boolean}` — stores `[:prefs :touch-move?]`; effects `[:lock-selection nil]` when switching off while a piece is touched (and `:touched` becomes nil), then `[:save-prefs prefs]`. No change → unchanged state, no effects.
  - `{:type :piece-touched :sq sq}` — sent by the shell whenever the board reports that the player took hold of a piece. With Touch-Move on, nothing touched yet, a human to move, and that piece having at least one legal move: `:touched` becomes `sq` and the effect is `[[:lock-selection sq]]`. Otherwise unchanged state, no effects.
- With a piece touched: `(logic/targets s from)` is `#{}` for every other square, so no other piece can be taken up; a `:board-move` from the touched square to a legal target is accepted as usual and clears `:touched` (effects include `[:lock-selection nil]` before `:animate`); a `:board-move` from the touched square to anything else answers `[[:snap-back]]` and the piece stays touched; a `:board-move` from any other square answers `[[:snap-back]]`.
- `:touched` is cleared, with `[:lock-selection nil]`, by everything that replaces the position: `:undo`, `:redo`, `:new-game`, valid `:paste-fen`, valid `:open-pgn` (in practice: wherever the existing code shows a whole game).
- A pawn move to the last rank from the touched square asks for the promotion piece as usual; `:promotion-cancelled` leaves the pawn touched.
- `menu-state` reports the toggle's value.
- `board3d`: `create` accepts `:on-touch (fn [sq])`, called once each time a press takes hold of a piece (a press on an own piece whose targets are non-empty, whether it becomes a click-selection or a drag), not called again for a press on the piece that is already selected. `(board3d/lock-selection! c sq-or-nil)`: while locked to a square, that piece is and stays the selection — presses elsewhere do not deselect it, a drop on a non-target returns it home still selected, `snap-back!` leaves it selected, and it is shown in hand (raised 0.12 when target markers are hidden; with markers shown, its markers stay lit). `lock-selection! c nil`, `set-position!` and a completed `animate-move!` of that piece release it. Camera orbit and zoom still work while locked.
- `app`: passes `:on-touch` dispatching `:piece-touched`; maps `[:lock-selection sq]` to `board3d/lock-selection!`; Game menu gains a check item `Touch-Move` (after `Show Highlights`).
- Demo scenarios: `touch-move` (lock e2 after pressing it; press g1 — print that `targets` returned `#{}` and nothing else became selected; press empty board — still selected; drop the pawn on e5 — print `on-move e2 nil`, still selected; click e4 — moved; snapshots along the way) and `app-touch-move` (through the real app: turn Touch-Move on, press the e2 pawn through the board's pointer entry points, try the g1 knight, then play e2–e4; print the state's `:touched` after each step; repeat with Show Highlights off and snapshot the raised pawn).

- [ ] **Step 1: Write the failing tests**

```clojure
;; prefs_test
(deftest touch-move-preference
  (is (false? (:touch-move? prefs/defaults)))
  (let [f (java.io.File/createTempFile "prefs" ".edn")]
    (spit f "{:touch-move? 1}") (is (false? (:touch-move? (prefs/load-prefs f))))
    (spit f "{:touch-move? true}") (is (true? (:touch-move? (prefs/load-prefs f))))))

;; logic_test
(def hvh (first (run s0 {:type :new-game :mode :human-vs-human})))
(deftest touch-move
  (testing "off by default: touching obliges nothing"
    (is (= [hvh []] (l/step hvh {:type :piece-touched :sq 12})))
    (is (= [hvh []] (l/step hvh {:type :set-touch-move :on? false}))))
  (let [[tm fx] (run hvh {:type :set-touch-move :on? true})]
    (is (= [[:save-prefs (:prefs tm)]] fx)) (is (:touch-move (l/menu-state tm)))
    (testing "a piece that cannot move does not become touched"
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 0}))))          ; the a1 rook
    (testing "an opponent's piece does not become touched"
      (is (= [tm []] (l/step tm {:type :piece-touched :sq 52}))))
    (let [[t fx] (run tm {:type :piece-touched :sq 12})]
      (is (= 12 (:touched t))) (is (= [[:lock-selection 12]] fx))
      (is (= [t []] (l/step t {:type :piece-touched :sq 6})) "already holding one")
      (is (= #{20 28} (l/targets t 12))) (is (= #{} (l/targets t 6)))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 12 :to nil})))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 12 :to 36})))
      (is (= [t [[:snap-back]]] (l/step t {:type :board-move :from 6 :to 21})))
      (testing "moving it ends the obligation"
        (let [[m fx] (run t {:type :board-move :from 12 :to 28})]
          (is (nil? (:touched m))) (is (= 1 (count (:moves (:game m)))))
          (is (= [:lock-selection nil] (first fx))) (is (= 1 (count (fx-of fx :animate))))))
      (testing "whatever replaces the position ends it"
        (doseq [e [{:type :new-game :mode :human-vs-human}
                   {:type :paste-fen :text "4k3/8/8/8/8/8/8/R3K3 w Q - 0 1"}
                   {:type :open-pgn :text "1. d4 d5 *"}]]
          (let [[r fx] (run t e)]
            (is (nil? (:touched r)) (str e)) (is (= [[:lock-selection nil]] (fx-of fx :lock-selection))))))
      (testing "switching it off ends it"
        (let [[r fx] (run t {:type :set-touch-move :on? false})]
          (is (nil? (:touched r))) (is (= [:lock-selection nil] (first fx)))))))
  (testing "undo ends it"
    (let [[tm] (run hvh {:type :set-touch-move :on? true} {:type :board-move :from 12 :to 28} {:type :animation-done}
                    {:type :piece-touched :sq 52})
          [r fx] (run tm {:type :undo})]
      (is (= 52 (:touched tm))) (is (nil? (:touched r)))
      (is (= [[:lock-selection nil]] (fx-of fx :lock-selection)))))
  (testing "a cancelled promotion leaves the pawn touched and able to promote"
    (let [promo (-> hvh (assoc :game (g/new-game {:players {:white :human :black :human}
                                                  :start (p/parse-fen "4k3/P7/8/8/8/8/8/4K3 w - - 0 1")})))
          [t] (run promo {:type :set-touch-move :on? true} {:type :piece-touched :sq 48}
                   {:type :board-move :from 48 :to 56} {:type :promotion-cancelled})]
      (is (= 48 (:touched t))) (is (nil? (:pending-promotion t)))
      (let [[d] (run t {:type :board-move :from 48 :to 56} {:type :promotion-chosen :piece :q})]
        (is (nil? (:touched d))) (is (= :wQ (get-in (g/position (:game d)) [:board 56]))))))
  (testing "against the computer it binds only the human"
    (let [[t] (run s0 {:type :set-touch-move :on? true} {:type :piece-touched :sq 12})
          [m] (run t {:type :board-move :from 12 :to 28} {:type :animation-done})]
      (is (= 12 (:touched t))) (is (nil? (:touched m))) (is (:thinking? m))
      (is (= [m []] (l/step m {:type :piece-touched :sq 6})) "not while the computer is to move")))
  (testing "with highlights off as well, the piece can still be moved"
    (let [[t] (run hvh {:type :set-highlights :on? false} {:type :set-touch-move :on? true} {:type :piece-touched :sq 12})
          [m fx] (run t {:type :board-move :from 12 :to 28})]
      (is (= #{20 28} (l/targets t 12))) (is (= 1 (count (fx-of fx :animate)))))))
```

Where an existing effect order makes `(first fx)` the wrong probe (for example an existing `:cancel-search` comes first), assert the same fact with `fx-of` instead; do not drop the assertion.

- [ ] **Step 2: Run tests** — expect failure.
- [ ] **Step 3: Implement** in `prefs`, `logic`, `board3d`, `app`, the two demo scenarios, and one README line.
- [ ] **Step 4: Run the fast suite and both scenarios; look at the pictures and read the printed lines** — each line of the `touch-move` scenario as described above; the raised pawn visible with highlights off.
- [ ] **Step 5: Commit.**

### Finishing (controller)

After the four tasks and the final review: run the full suite; re-run every demo scenario; rebuild with `clojure -Srepro -T:build package`; repeat the packaged-launcher check; show Jonathan the before-and-after pictures of the white pieces and the new menu.
