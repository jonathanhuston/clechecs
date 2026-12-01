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
