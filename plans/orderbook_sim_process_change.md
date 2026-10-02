# Orderbook Simulation Process Change — Fair-Value-Anchored Order Flow

Written 2026-10-01. Status: **plan only, no code changes yet.**

Goal: replace the current self-referential price evolution (every order placed relative to the current touch) with a **hidden fair-value process** that order flow is generated around. Price evolution then becomes *emergent* — the book tracks fair value the way a real book tracks the "true" price.

---

## 1. The existing issue

Today, every event's parameters are anchored to the **current book state**:

```
PASSIVE_BUY   price = bestAsk − distance × TICK_SIZE     (anchored to touch)
PASSIVE_SELL  price = bestBid + distance × TICK_SIZE     (anchored to touch)
AGGRESSIVE    direction = random; hits the current touch
CANCEL/MOD    random order at a touch-relative level
```

The book is **self-referential**: it has no external anchor, so the mid is a pure random walk — it sits wherever the last aggressive event left it, and passive orders *ratify* that. Consequences:

- **No reason for price to be anywhere** — no mean reversion, unbounded variance; over 100M events the price can wander to absurd levels
- **The uptrend/downtrend/neutral config files are band-aids** — they tilt the event mix, but there is still no anchor; drift is imposed as a static probability bias rather than emerging from a price process
- **No informed flow** — order direction is independent of any notion of "true" value, so spread capture is free money (no adverse selection)
- Supporting issues: `TICK_SIZE=1` on a ~100 price (1% ticks), MOD price stubbed out, uniform 1–100 order sizes

## 2. The new plan

Introduce a **hidden fair-value process** (the "true" price) and generate order flow **conditioned on the gap between fair value and the current mid**:

```
FairValueProcess (hidden):  fair += drift μ + σ × shock     ← you control price evolution HERE
        │
OrderFlowGenerator:  for each event, draw its price/direction/size
        │            conditioned on (fair − mid)
        ▼
Orderbook + Matchers (UNCHANGED)  →  mid/spread/depth EMERGE
```

| Event | Today | New |
|---|---|---|
| Passive buy/sell | priced off opposite touch | quoted around **fair**: `fair ± halfSpread ± placementNoise` |
| Aggressive | random direction | **informed** (fraction p): buy if mid < fair, sell if mid > fair; **noise** (1−p): random |
| Cancel | random order at random level | prefer cancelling **stale** quotes (price far from fair) |
| MOD price | stubbed out | reprice toward fair — gives the stubbed branch a purpose |

**Why this is better:**

- **Mean reversion emerges mechanically** — if mid overshoots fair, informed flow flips direction and passive quotes anchor below, pulling mid back
- **Drift is a parameter, not a hack** — an uptrend is just μ > 0; the three event-bias config files become unnecessary
- **Realistic microstructure** — the tracking error between mid and fair (spread, depth, informed-flow fraction) is exactly what microstructure is about
- **Everything downstream is untouched** — matching engine, `Orderbook`, the UI, determinism (fair value uses the same seeded `Random`)

## 3. Step-by-step changes

### New files

| File | Purpose |
|---|---|
| `src/main/java/Simulation/FairValueProcess.java` | Seeded random walk: `current()` / `step()` doing `fair += μ + σ × gaussian`. ~40 lines |
| `src/main/java/Simulation/OrderFlowGenerator.java` | The conditioning layer: `passiveOrderPrice(side)`, `aggressiveIsInformed()`, `aggressiveSide()`, `cancelPrefersStale()`, `modPrice()`. Reads fair value + book mid; owns the order-size distribution |
| `src/test/java/FairValueProcessTest.java` | Fixed-seed tests: expected path, drift/vol statistics |
| `src/test/java/OrderFlowGeneratorTest.java` | Fixed-seed tests: quotes centered on fair, informed direction correct, stale-cancel preference |

### Existing files to update

| File | Change |
|---|---|
| `src/main/java/Simulation/OrderbookSimulator.java` | `processPassiveBuy/Sell`, `processAggressiveBuy/Sell`, `processCancelBuy/Sell`, `processModBuy/Sell` delegate price/direction/volume to the generator instead of computing from the touch. The `pickEvent` switch, `addOrder`, and book updates are unchanged |
| `src/main/java/Simulation/SimulationConfig.java` | Parse + validate the new keys (below); drop `EVENT_PROBABILITIES_STYLE` |
| `src/main/resources/simulationConfig.properties` | New keys; `TICK_SIZE=0.01`; `BID_INIT`/`ASK_INIT` set around `FAIR_VALUE_INIT` |
| `src/main/java/Simulation/EventProbabilitiesLoader.java` | Simplify: drop the style switch, always load `eventProbabilitiesDefault.properties` (its role is now just the event-*type* mix) |
| `src/test/java/SimulationTest.java` | Update expected values — the event stream changes (same as the earlier `LinkedHashMap` determinism fix) |
| `src/main/java/Simulation/BookSnapshot.java` *(optional)* | Carry the current fair value so the UI can plot it |
| `src/main/java/UI/PriceChartPanel.java` *(optional)* | Draw fair value as a fourth line — you'd see mid chasing fair |
| `readme.md`, `HANDOFF.md` | Reference this doc / updated config keys |

### Files to delete

| File | Why |
|---|---|
| `src/main/resources/eventProbabilitiesUptrendBias.properties` | Replaced by μ > 0 |
| `src/main/resources/eventProbabilitiesDowntrendBias.properties` | Replaced by μ < 0 |
| `EVENT_PROBABILITIES_STYLE` key + switch branches | Style switch is vestigial |

(`eventProbabilitiesDefault.properties` stays — it becomes the event-*type* mix only.)

## 4. Parameters and what they control

| Parameter | Meaning | Effect of raising it |
|---|---|---|
| `FAIR_VALUE_INIT` | Starting fair value (≈100) | Anchor point |
| `FAIR_VALUE_DRIFT_PER_EVENT` (μ) | Expected fair-value change per event | + = uptrend, − = downtrend, 0 = no direction. Expected total move over N events ≈ **μ × N** |
| `FAIR_VALUE_VOL_PER_EVENT` (σ) | Std dev of the per-event shock | Bigger = choppier, wider range. Price wanders ~**σ × √N** from its expected path |
| `INFORMED_FLOW_FRACTION` (0–1) | Share of aggressive orders that trade toward fair | Tighter tracking of mid to fair. 0 = today's behavior (pure random walk); ~0.15 typical; 1 = unrealistically pinned |
| `MAKER_HALF_SPREAD` | Passive quotes at `fair ± halfSpread` | Wider = wider spread, more room for the mid to wobble inside the book |
| `MAKER_PLACEMENT_NOISE` | Jitter on passive quote placement | Texture; prevents a perfectly rigid book |
| `TICK_SIZE` | Price grid | **Set to 0.01** (~1bp at price 100) — current 1.0 is a 1% tick |
| Event type mix file | How often each of the 8 event types fires | Passive/aggressive/cancel/mod balance (unchanged from today's default file) |
| Seed (CLI arg) | Determinism | Same seed = same run, including the fair-value path |

> **Unit note:** μ and σ are *per event*. Pick them with your event count in mind — e.g. μ = 0.0001 × 100M events = expected move of 10,000 (nonsense for a price of 100). For the big batch run use μ ~ 1e-6; for interactive UI sessions (thousands of events) μ ~ 1e-4 is visible.

## 5. Presets (price ~100, tick 0.01, half-spread 0.02, placement noise 0.01)

| Scenario | μ (drift) | σ (vol) | Informed fraction | Result |
|---|---|---|---|---|
| **a) Regular random movement** | 0 | 0.02 | 0.15 | Mid wobbles around 100 with no direction; occasional overshoots get pulled back |
| **b) Uptrend bias** | +0.0005 | 0.02 | 0.15 | Steady climb; over 10k events fair rises ~5.00, book follows with wobbles |
| **c) Downtrend bias** | −0.0005 | 0.02 | 0.15 | Steady decline, mirror of (b) |
| **d) Sideways** | 0 | 0.005 | 0.25 | Tight band (roughly ±0.10) — low vol + strong mean reversion pins the mid |

## 6. Simple intuitive examples

**Example 1 — "News" bump.** Fair jumps from 100.00 to 100.50. The book (99.98 x 100.02) is now cheap relative to fair:

| Event | What happens |
|---|---|
| Informed aggressive buy | Trader sees mid < fair → buys, lifts the ask toward 100.50 |
| Passive sell | Maker quotes around fair: ask = 100.50 + 0.02 = 100.52 |
| Passive buy | Maker quotes: bid = 100.50 − 0.02 = 100.48 — new best bid |
| Cancel | Maker pulls the stale 99.98 bid (far from fair) |

After a handful of events the book sits ~100.48 x 100.52, mid ≈ 100.50 — it *climbed to meet fair* through ordinary events. No bias config needed.

**Example 2 — Overshoot and mean reversion.** Informed buying overshoots: mid 100.55 vs fair 100.50. Now the gap is negative — informed flow flips to **selling**, hits the bid, and passive quotes anchor below. Mid gets pulled back toward 100.50. This self-correction is why the mid hugs fair even without any rule that says "mean revert".

**Example 3 — Trend day.** Set μ = +0.0002. Fair climbs ~2.00 over 10,000 events. The ladder drifts upward level by level: makers keep quoting around a rising fair, informed buys do the lifting, stale lower bids get cancelled. On the price chart: mid tracks a rising fair line with small wobbles.

**Example 4 — Sideways day.** μ = 0, σ = 0.005, informed 25%. Fair barely moves; the mid stays in a ±0.10 band around 100. The chart looks like a flat ribbon — exactly what a quiet session looks like.

**In the GUI:** with the optional snapshot change, the price chart gains a fair-value line — you can literally watch the mid chase it, see tracking error widen when informed flow is low, and see the whole ladder drift on trend days.
