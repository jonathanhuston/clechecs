# Cléchecs refinements — short design

Date: 2026-12-01
Status: approved by Jonathan ("Build all four"), after playing the first build.
Extends: `2026-11-30-clechecs-design.md`. Where the two differ, this one wins.

**Decided** means Jonathan asked for it or accepted it as proposed; **my call** means Claude filled it in.

## Why

Jonathan played the app and asked for four things before merging. Two serve experienced players who want the board to behave like a physical one (no markings, touch-move); one makes the white pieces as quick to recognise as the black ones; one lets the computer play itself.

## 1. Stronger markings on the white pieces

- **Decided:** the white pieces' markings are strengthened. This overrides the first design's rule that the art is never recoloured — for the white pieces' linework only.
- **Finding:** the black drawings are not inversions of the white ones; their lines are about twice as thick, and the white drawings' lines are thin and partly grey, so they blur when small. The silhouettes of each white/black pair are identical.
- **Approach (my call, offered as the pick and not objected to):** each white piece is shown using its black counterpart's drawing with black and white swapped, so both colours carry the same line weight. The alternative considered was darkening and widening the white drawings' own lines by a pixel or two; it stays available if Jonathan prefers it once he sees the result.
- The source PNGs are untouched. The swap happens when the app builds its images, and applies everywhere a white piece is shown: slabs, trays, promotion chooser, and the app icon.
- Slab outlines are unchanged.
- Jonathan sees before-and-after board pictures at hand-over and has the final say.

## 2. Computer vs. Computer

- **Decided:** a fourth way to play, both sides at the selected level.
- **Accepted as proposed:** choosing any New Game stops it; Undo, Redo and Hint are unavailable while it is the mode; no pause control.
- My calls: menu item "Computer vs. Computer" after the other three, shortcut ⇧⌘M; the board is shown from White's side; the title reads as it does whenever a computer plays; the level can be changed during the game and applies from the next move; the mode is saved like the others, so the app can open straight into a computer game.

## 3. Show Highlights

- **Decided:** a toggle in the Game menu, on by default, saved in preferences. Off means no legal-move markers, no last-move marking, no check marking, and Hint unavailable.
- My calls: the menu item is a checked item named "Show Highlights"; turning it off cancels a hint in progress and clears a hint on show; with highlights off, a piece selected by clicking is raised slightly so the player can see what is in hand (with highlights on, nothing about the current look changes).

## 4. Touch-Move

- **Decided:** a toggle in the Game menu, off by default, saved in preferences.
- **Accepted as proposed:** once a player picks up or clicks one of their own pieces that has a legal move, that piece must be moved; it may be set down again, but no other piece can be picked up; touching an opponent's piece carries no obligation; Undo stays available.
- My calls: the touched piece stays visibly in hand (selected) until it is moved; the obligation ends when the move is made and on anything that replaces the position (Undo, Redo, New Game, Paste FEN, Open PGN) or when Touch-Move is switched off; cancelling a promotion choice leaves the pawn touched; it applies to both players in Human vs. Human.

## Non-goals

A pause or step control for computer games; the capture obligation for touching an opponent's piece; separate levels for the two computers; any other change to look or behaviour.

## Anti-goals

Changing how the app looks or behaves for someone who leaves both new toggles at their defaults (apart from the white pieces' markings); losing the hand-drawn character of the white pieces.
