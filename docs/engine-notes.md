# Engine notes

## Search techniques

`clechecs.engine.search` is a single-threaded negamax alpha-beta search over the
array board, with all per-search state in primitive arrays allocated once per
search. It implements:

- Iterative deepening, with aspiration windows (±25 cp, widened on failure) from
  depth 5.
- Principal variation search (null-window searches after the first move,
  re-searched on improvement) and a triangular PV table.
- A transposition table (2^20 entries by default, `:tt-bits`), always-replace,
  storing move, depth, bound and score; mate scores are made node-relative on
  store and root-relative on probe. No cutoffs at PV nodes, so the PV stays whole.
- Quiescence search over captures and queen promotions with stand-pat; when in
  check it searches every evasion and detects checkmate.
- Move ordering: hash move, MVV-LVA captures and queen promotions, two killers
  per ply, history heuristic; under-promotions last.
- Null-move pruning (R = 3 + depth/6), never in check, never with only king and
  pawns, never twice in a row.
- Reverse futility pruning (depth ≤ 6) and futility pruning of quiet,
  non-checking moves (depth ≤ 3) at non-PV nodes. When any move was pruned the
  node's result is at least alpha, since a pruned move is only known to be
  ≤ alpha.
- Late-move reductions (logarithmic table) for late quiet, non-checking,
  non-killer moves, with re-search on fail-high.
- Check extensions and mate-distance pruning.
- Draws, scored 0 below the root only (the root always returns a real move):
  - Repetition (`board/repetition-draw?`, given the root's key index): a
    position that repeats one reached at or after the search root is a draw at
    once; a position that repeats only positions from before the root (the game
    history) is a draw only if it occurred there at least twice already, so this
    would be its third occurrence. Lookback stops at the last capture, pawn move
    or null move.
  - The 50-move rule (halfmove clock ≥ 100), except that a side to move that is
    checkmated scores as mated.
- Time and cancellation (`:cancel`, a single AtomicBoolean) checked every 2048
  nodes and between iterations; an unfinished iteration is
  discarded; with `:time-ms` a new iteration is not started once half the time
  is used.
- `:noise`: every root move gets an exact score (full-window root search), and
  the move with the highest score plus seeded uniform noise is played, unless
  the best score is a forced mate.

## Speed

Measured 2026-11-30 on an Apple silicon Mac, `clojure -Srepro -M:dev -m clechecs.bench`
(one warm-up pass, then a 1 s search of each position; the search does not
start an iteration after half its time, so it stops early). Middle of three runs:

| Position | Depth in 1 s | Nodes | Time | Nodes per second |
|---|---|---|---|---|
| Start position | 11 | 732,948 | 629 ms | 1,165,259 |
| Kiwipete | 11 | 1,238,547 | 900 ms | 1,376,163 |

Kiwipete's depth 10 finishes close to the 500 ms cutoff, so on a slower run it
reports depth 10 (one of the three runs did, at 510 ms).

## Ladder

`clojure -Srepro -M:dev -m clechecs.ladder` (`dev/clechecs/ladder.clj`) plays
self-play matches: colours alternate, each pair of games starts from the next
opening-book line (cycling), a game still running after 200 moves each is a
draw, six games run at once. Levels play synchronously without the book, with
their `:max-depth` and `:noise` as set and `:time-ms` scaled by 0.1 (Strong
50 ms, Fierce 400 ms per move), which keeps the ratio between them. Single
matches can be run by name, optionally with a game count
(`… -m clechecs.ladder novice-v-mimic2:200`).

The Diamond Chess mimic (`test/clechecs/engine/mimic.clj`) ports the old
engine's plain alpha-beta (strength + 1 plies, one more with eight or fewer
pieces, mate in one taken first) and its evaluation with the original weights
and sign conventions. It approximates the history-based "castled" and "failed to
castle" terms from the king's square and the castling rights, counts captures as
pieces missing from the board, and uses doubles where Swift used Float.

Final run, 2026-11-30, level settings:

| Level | Settings |
|---|---|
| Terrible | `:max-depth 1 :noise 225` |
| Novice | `:max-depth 2 :noise 225` |
| Decent | `:max-depth 3 :noise 140` |
| Strong | `:time-ms 500` (50 ms in the ladder) |
| Fierce | `:time-ms 4000` (400 ms in the ladder) |

| Match | Games | Wins | Draws | Losses | Score | Required | Pass |
|---|---|---|---|---|---|---|---|
| terrible-v-mimic1 | 200 | 68 | 39 | 93 | 43.8 % | 40.0 % – 60.0 % | yes |
| novice-v-mimic2 | 200 | 77 | 42 | 81 | 49.0 % | 40.0 % – 60.0 % | yes |
| decent-v-mimic3 | 200 | 70 | 60 | 70 | 50.0 % | 40.0 % – 60.0 % | yes |
| novice-v-terrible | 40 | 36 | 0 | 4 | 90.0 % | ≥ 65.0 % | yes |
| decent-v-novice | 40 | 38 | 1 | 1 | 96.3 % | ≥ 65.0 % | yes |
| strong-v-decent | 40 | 40 | 0 | 0 | 100.0 % | ≥ 65.0 % | yes |
| fierce-v-strong | 40 | 38 | 2 | 0 | 97.5 % | ≥ 60.0 % | yes |
| fierce-v-mimic3 | 20 | 20 | 0 | 0 | 100.0 % | ≥ 95.0 % | yes |

Wins, draws and losses are the first-named player's. The three mimic matches
were played with 200 games instead of 40 for the confirmation: at 40 games the
standard error (about 8 points) is as wide as the target band, and tuning runs
of the same settings scattered from 36 % to 66 %. The noise values were chosen
from 200-game tuning runs (Terrible 200/225/250 → 50.7/49.5/42.0 %, Novice
200/250 → 59.5/44.5 %, Decent 135/145 → 54.0/45.8 %). The mimics themselves
form a ladder: mimic 2 scored 82.5 % against mimic 1 and mimic 3 77.5 % against
mimic 2 (40 games each). The whole run took 7 minutes.
