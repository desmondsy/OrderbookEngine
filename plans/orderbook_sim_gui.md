# Orderbook Simulation GUI

Live visualization of the orderbook simulation: a **depth ladder** and a **full-history price chart**, built with plain Swing (zero new dependencies). Written 2026-10-01.

## 1. What it shows

Two panels, both rendered from immutable `BookSnapshot`s:

**Depth ladder (left)** — DOM-style view of the book:
- Ask levels above the spread line (red bars), best ask just above the line
- Bid levels below (green bars), best bid just below
- Bar width ∝ volume at the level, scaled to the largest visible level
- Header: BBO (`bestBid x size / bestAsk x size`), totals, event count
- Spread/mid/fair row between the two sides (fair = hidden fair-value process)

**Price chart (right)** — the **entire price evolution** from event 0 to the latest event:
- **Best bid** — green line
- **Best ask** — red line
- **Last trade price** — amber stepped line (held flat between trades, with dots at prints)
- **Fair value** — light blue dashed line (the hidden process driving order flow; quotes should track it)
- X-axis = event index (full history), y-axis auto-scales to the full run
- Auto-downsampling: each series holds at most ~4000 points — when it fills up it is halved (keep every 2nd point) and new snapshots are sampled at half the rate, so the chart stays fast indefinitely while the full trajectory remains visible

## 2. How to run

Requires a build first: `./gradlew build`

```
java -cp build/libs/OrderbookEngine-1.0-SNAPSHOT-all.jar UI.OrderbookUI [configFile] [seed]
```

- Args optional; defaults: `simulationConfig.properties`, seed `123`
- From IntelliJ: run the `UI.OrderbookUI` main class directly
- The GUI **starts in step mode**: the book is seeded and the initial state is shown, then nothing happens until **Step** (one explained event per click) or **Resume** (continuous running)
- The sim runs **indefinitely** once resumed (the `ITERATIONS` config value is ignored in live mode); **Stop** ends it while keeping the window and final plot on screen, closing the window exits
- On startup the UI sets the log4j root level to WARN — per-event debug logging would otherwise dominate runtime
- Any config file works (`simulationConfigProRata.properties`, etc.); `MATCHING_ENGINE` determines the matching algorithm

### Controls

| Control | Effect |
|---|---|
| **Pause / Resume** | Halts or continues event processing |
| **Step** | One click = one explained event: pauses the sim, turns tracing on, processes exactly one event and appends its explanation to the trace panel |
| **Stop** | Ends the simulation; the window, ladder, and full-history plot **stay on screen** |
| **Save PNG** | Exports the price chart to `price_chart_seed_<seed>.png` in the working directory |
| **Events/snapshot slider** (1–10000) | Speed control — how many events are simulated between snapshots |
| **Delay slider** (0–1000 ms) | Extra sleep after each snapshot — slows the sim right down so events are easy to follow |
| **Trace checkbox** | Emits a per-event explanation into the bottom panel and forces one snapshot per event (restores the slider rate when unchecked) — useful to watch traces stream while running |

### Trace mode (step through and understand)

Click **Step** — it pauses the sim, enables tracing, and processes one event per click, appending a block to the bottom panel explaining:

- **Picked** — which of the 8 event types was chosen, and **why** (`random 0.4312 fell in bucket AGGRESSIVE_SELL (weight 0.0890, cumulative 0.4310)`)
- **Fair / Mid** — the hidden fair value used for this event and the mid before it
- **Decision** — the flow generator's reasoning (e.g. `informed flow (fair 100.0210 > mid 100.0150) -> SELL`, or `fair 100.0000 - halfSpread 0.0200 - noise 0.0035 -> 99.98`)
- **Action** — the resulting order/orderbook action (`add limit BUY 12 @ 99.98`, `cancel BUY #123: qty 10 @ 99.50`, ...)
- **Fills** — any trades (the price changes) caused by the event
- **BBO / Totals** — best bid/ask and total sizes before → after

The ladder and chart also update on every step. Trace mode is deterministic: it consumes the identical random sequence as plain mode (covered by `EventTraceTest`).

### Speed model

The sim thread pushes snapshots into a bounded queue (capacity 2) and blocks when it's full; a 30 FPS Swing timer drains it, and the delay slider adds an extra sleep after each snapshot. Effective rate ≈ `events/snapshot × 1000 / (33 + delay)` events/sec:

- Fastest (10000 events/snapshot, 0 delay) → ~300k ev/s
- Default (100, 0) → ~3k ev/s
- Slowest (1 event/snapshot, 1000 ms delay) → ~1 ev/s — watch each event hit the book

## 3. Design

```
sim worker thread (owns the Orderbook + Random)
        │  runLive(): pick event → processEvent → build BookSnapshot (top-12 levels + new trades)
        ▼
bounded queue (capacity 2)  ── backpressure = the throttle
        ▼
Swing Timer (30 FPS, EDT): drain latest snapshot → ladderPanel.updateSnapshot() / chartPanel.updateSnapshot() → repaint
```

Key decisions:

- **Snapshots are built on the sim thread** — the only thread that touches the book — and are immutable. The EDT never reads the Orderbook, so there are no thread-safety issues on the mutable book.
- **No core engine changes**: `AbstractOrderMatcher` already exposes `getTrades()` (class-level `@Getter`). The snapshot builder tracks trades by list index — it copies new trades without clearing, so existing tests are unaffected.
- **Determinism preserved**: the UI never touches `Random` or the book; the same seed produces the identical event stream in batch and live modes. `run()` behavior is unchanged (its loop body was extracted into `processEvent()` and shared with `runLive()`); `SimulationTest` still passes.
- **Batch runs untouched**: snapshot emission is optional and off by default — `RunSimulation` is unchanged.
- **Trade timestamps**: `Trade` has no timestamp, so trades are stamped with the snapshot's event index for the chart's x-axis.

## 4. Files changed

| File | Change |
|---|---|
| `src/main/java/Simulation/BookSnapshot.java` | **New** — immutable snapshot: event index, last event, top-N bid/ask levels, BBO, totals, fair value, new trades |
| `src/main/java/Simulation/BookSnapshotListener.java` | **New** — one-method callback interface |
| `src/main/java/UI/OrderbookUI.java` | **New** — main window, controls, worker thread, bounded queue, 30 FPS timer, log4j WARN |
| `src/main/java/UI/DepthLadderPanel.java` | **New** — custom-painted depth ladder |
| `src/main/java/UI/PriceChartPanel.java` | **New** — custom-painted full-history price chart with auto-downsampling |
| `src/main/java/Simulation/OrderbookSimulator.java` | **Modified** — extracted `processEvent()`, added `runLive()` / `pause()` / `resume()` / `step(n)` / `stop()` / `setSnapshotListener()` / `setSnapshotEveryN()` / `setSnapshotDelayMs()` / `setSnapshotDepth()` |

No changes to: matchers, config files, `build.gradle.kts`, tests. Swing ships with the JDK, and the UI classes land in the fat jar automatically.

## 5. Known limitations / future ideas

- `bestBid`/`bestAsk` use `MIN_VALUE`/`MAX_VALUE` sentinels when a side is empty; the UI renders `--` and gaps the line rather than plotting garbage
- No trade tape panel yet — the trade data is already in the snapshots, a scrolling tape is an easy add
- Price chart x-axis is event-count based (deterministic); a wall-clock option would be trivial
- Per-level "flash" highlighting on ladder updates (see which level just changed)
- CRB extension: when the CRB desk exists, its position/P&L/hedges could be extra panels fed by the same snapshot pipeline
