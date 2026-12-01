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
  non-checking moves (depth ≤ 3) at non-PV nodes.
- Late-move reductions (logarithmic table) for late quiet, non-checking,
  non-killer moves, with re-search on fail-high.
- Check extensions and mate-distance pruning.
- Repetition (any earlier occurrence since the last irreversible move, game
  history included) and the 50-move rule scored 0 below the root. The 50-move
  test runs before mate detection, so a mate given on the hundredth half-move is
  scored as a draw.
- Time and cancellation checked every 2048 nodes; an unfinished iteration is
  discarded; with `:time-ms` a new iteration is not started once half the time
  is used.
- `:noise`: every root move gets an exact score (full-window root search), and
  the move with the highest score plus seeded uniform noise is played, unless
  the best score is a forced mate.

## Speed

Measured 2026-11-30 on an Apple silicon Mac, `clojure -Srepro -M:dev -m clechecs.bench`
(one warm-up pass, then a 1 s search of each position; the search stops early
rather than start an iteration after half its time):

| Position | Depth in 1 s | Nodes | Time | Nodes per second |
|---|---|---|---|---|
| Start position | 11 | 771,347 | 713 ms | 1,081,833 |
| Kiwipete | 11 | 1,177,092 | 868 ms | 1,356,096 |
