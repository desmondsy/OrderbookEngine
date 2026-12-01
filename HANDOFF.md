# HANDOFF — OrderbookEngine

Context save for a fresh clone / new session. Written 2026-09-21. Branch: `dev`.

If you are an AI session or developer picking this repo up: read this first, then `plans/crb.md`.

## 1. What this project is

Java 17 Gradle project: a limit order book (LOB) + matching engine + orderbook simulator.
- Core: `Orderbook` (TreeSet of limits per side, doubly-linked orders per limit, O(1) BBO access)
- Matching: price-time, pro-rata, pro-rata-with-top (`MatchingEngine` package)
- Simulator: weighted random events (PASSIVE/AGGRESSIVE/MOD/CANCEL x BUY/SELL) hitting the book
- The active goal (see `plans/crb.md`): extend it into a **Central Risk Book (CRB) simulation** — a market-making desk that quotes stocks and hedges inventory with index futures (Asia equities flavor).

## 2. Build & run

- `./gradlew build` (compiles + tests + fat jar `build/libs/OrderbookEngine-1.0-SNAPSHOT-all.jar`)
- `./gradlew test`
- Run: `java -jar build/libs/OrderbookEngine-1.0-SNAPSHOT-all.jar <configFile> <seed>`; defaults `simulationConfig.properties` / 123. Config is loaded from the classpath (files live in `src/main/resources`).
- Logs go to `logs/`. Log4j2, mostly debug level.
- Smoke-run trick: put a config dir on `-cp` to override the packaged config. On git-bash use `cygpath -w` for the path.

Build gotchas (from migration history, still relevant):
- Kotlin DSL toolchain `languageVersion` must use `.set(...)`, not `=` (broken on Gradle < 8.2 syntax).
- Gradle 9 requires `junit-platform-launcher` explicitly in `testRuntimeOnly`.
- Java 17 toolchain; local JDK at `~/.jdks/openjdk-17`.
- `target/` is legacy Maven output, ignored. IntelliJ should be synced as a Gradle project.

## 3. Architecture map

| Package | Contents | Notes |
|---|---|---|
| `Orderbook` | `Orderbook`, `ListMap` | One exchange LOB. Holds `matchingEngine` (getter exists). Assigns order IDs on `addOrder`. |
| `Orders` | `Order`, `Limit`, `Trade`, `Side`, `ORDER_TYPE` | `Trade` has `side/price/volume/makerId/takerId` — usable for desk fill attribution. |
| `MatchingEngine` | `IOrderMatcher`, `AbstractOrderMatcher`, 3 matchers, factory | `AbstractOrderMatcher` accumulates `final List<Trade> trades` (currently no getter — plan adds one). |
| `Simulation` | `RunSimulation` (main), `OrderbookSimulator`, `Event`, `EventProbabilitiesLoader`, `SimulationConfig` | Event loop = the hook point for the CRB desk. |
| `UI` | `OrderbookUI`, `DepthLadderPanel`, `PriceChartPanel` | Swing visualization of live sims (added 2026-10-01). See `plans/orderbook_sim_gui.md`. |
| `Simulation` (new classes) | `BookSnapshot`, `BookSnapshotListener` | Immutable book snapshots emitted by `OrderbookSimulator.runLive()` for UI consumption. |

Key facts:
- Event probabilities come from a `LinkedHashMap` (determinism fix, 2026-09-08) — same seed = same run.
- `RunSimulation` **does** use the seed arg on disk (`new Random(seed)`) as of 2026-09-21. (An older note claiming it ignores the seed is stale.)
- `AbstractOrderMatcher` has a class-level `@Getter`, so `getTrades()` already exists (older notes saying a getter is missing are stale).
- Market orders deplete multiple levels; aggressive limit orders only hit the far touch.
- `OrderbookSimulator.initializeOrderbook()` builds the book with passive orders (no matching); then `simulateEvents()` runs the weighted event loop.

## 4. Verified current git state (2026-09-21)

- Modified, uncommitted: `.idea/workspace.xml`, `src/main/resources/simulationConfig.properties` (2 lines)
- Untracked: `logs/`, `recording.jfr`
- Memory note: past sessions ran large sims (`ITERATIONS=100000000` uncommitted at times) — check `simulationConfig.properties` diff before relying on committed values.

## 5. The CRB thread (what we've discussed and decided)

**What CRB is:** sell-side banks centralize all client-flow risk from all desks (cash equities, ETFs, derivatives, FX) into one book. The CRB desk is the firm's internal market maker: it captures bid-ask spread on client flow, manages inventory (skew quotes, hedge), nets offsetting risk across desks internally (that's the "central" part), and hedges only the residual externally. P&L identity:

```
P&L = spread captured on flow - hedging costs - losses from adverse price moves while holding inventory
```

**Decided strategy (the one to build):** *client-flow market making, hedged with index futures* — the core daily business of an Asia equities CRB desk (HK/Tokyo/Seoul). Quote stocks around fair value, skew quotes by inventory sign, hedge residual basket exposure with index futures, report P&L attribution.

**Asia flavor kept:** futures-based hedging (basis risk), borrow cost on shorts.
**Deliberately deferred:** multi-desk flow + internalization, FX/multi-currency, ETF create/redeem, cash-futures basis arb, multi-venue, informed flow (listed as future improvements in `plans/crb.md`).

**Design decisions made:**
- One exchange LOB is enough (Asia: one stock = one monopoly exchange).
- Futures = a price process, NOT a second matching engine (hedging is a market-order-sized decision).
- Central book = a small position/P&L ledger (~80 lines), not a data structure.
- v1: desk is the only passive liquidity; clients are aggressive market orders; no competing makers.

## 6. Where we left off / next steps

1. `HANDOFF.md` (this file) and `plans/crb.md` (full plan: business case, end-to-end P&L example, step-by-step implementation, future work) were just created.
2. Next: implement Phase 1 of `plans/crb.md` — CRB package (FairValueProcess, FuturesMarket, CentralRiskBook, MarketMakerDesk), hook into `OrderbookSimulator` behind a `CRB_ENABLED` config flag, then run the NONE vs STOCK vs FUTURES hedge experiment.

## 7. Conventions

- Lombok for getters/setters; Log4j2 logging (debug for flow, info sparingly).
- Config via `src/main/resources/*.properties`, parsed by `SimulationConfig` (lombok `@Getter`).
- JUnit 5 tests in `src/test/java` — keep a test per new class; use fixed `Random` seeds for determinism.
- Read `readme.md` for simulator details; `pdfs/` has the Watts/Delft paper for future Poisson event timing work.
