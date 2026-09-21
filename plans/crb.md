# Plan: Central Risk Book (CRB) Simulation — Asia Equities

Goal: extend `OrderbookEngine` into a simulation of a sell-side **Central Risk Book** desk running its core strategy — *client-flow market making, hedged with index futures* — so we can understand how CRB desks make money and what their systems actually do.

---

## 1. Why a CRB exists / what problem it solves

A sell-side bank has many client-facing desks: cash equities, ETFs, derivatives, FX, rates. Each desk trades with clients and ends up holding inventory (a client buys → the bank is short; a client sells → the bank is long). Historically each desk managed its own inventory and hedged its own risk. Problems with that:

1. **Duplicated hedging costs** — the equities desk and the derivatives desk may hold offsetting risk (one long a basket, the other short index futures) yet *both* pay spread/commissions hedging externally.
2. **Wasted capital** — offsetting positions that could cancel internally still consume capital and risk limits.
3. **Fragmented inventory management** — each desk skews quotes and manages risk independently, so the firm's aggregate position is nobody's job.
4. **No single view of client flow** — nobody sees that client A's buy and client B's sell could be crossed *inside the firm* (internalization), keeping the spread instead of paying it to the market.

**The Central Risk Book solves this:** all client-flow risk lands in one book. The CRB desk:
- **Monetizes flow** — earns the bid-ask spread on client trades.
- **Nets offsetting risk centrally** — longs and shorts across desks/products cancel internally before anything is hedged externally (this is the "central" in CRB).
- **Hedges only the residual** — cheaper, less market impact, less capital.
- **Manages inventory actively** — skews quotes to shed unwanted positions, monitors risk limits, prices clients based on toxicity.

Note: the "book" in CRB is a **risk/position ledger**, not an order book. The desk reads/writes many exchange LOBs; the central ledger aggregates them into one net position + P&L view.

## 2. How the desk makes money

```
P&L = spread captured on client flow
    - hedging costs (futures commissions/spread, market impact)
    - losses from adverse price moves while holding inventory (mitigated by hedging, which leaves basis risk)
    - borrow costs on short inventory (Asia-specific: shorts cost money, longs are free)
```

- **Spread capture** is the repeatable edge. Client flow is mostly uninformed → on average each round trip earns the half-spread.
- **Inventory P&L** (mark-to-market) is the risk. It swings with the market; hedging converts full market risk into much smaller **basis risk** (basket vs index futures).
- **Skewing** is the active management: if long, shift quotes down (encourage buyers, discourage sellers); if short, shift quotes up. You deliberately give up a bit of spread to shed risk.
- **Adverse selection** is the threat: some flow knows where price is going. The defense is a better fair-value estimate (signals), skewing, and client toxicity awareness.

## 3. Where flow comes from and what we do with it

**Flow sources** (Asia equities context): institutional clients (long-onlys, hedge funds) via the bank's sales desks; retail brokers (huge in TW/KR); the bank's own PB clients; ETF create/redeem; index rebalancing. All of it arrives at the desk as **client orders**, usually via RFQ or the bank's electronic platform.

**What the desk does with each piece of flow:**
1. **Quote** — the desk posts two-way prices (bid/ask) around its fair value for the stock.
2. **Trade** — when a client crosses the quote, the desk takes the other side; the trade updates the central position ledger.
3. **Skew** — inventory moves quotes: long → shift down, short → shift up (plus maybe widen when risk is high).
4. **Internalize (future work)** — try to cross incoming flow against other client flow inside the firm before touching the market.
5. **Hedge the residual** — when |position| breaches a threshold, hedge the basket with index futures (HSI for HK, Nikkei/Topix for JP, KOSPI for KR). Short stock → buy futures; long stock → sell futures.
6. **Report** — end of day: spread capture, hedge P&L, MTM, borrow cost, total P&L explain.

## 4. End-to-end example: one day on the desk

Setup: Hong Kong equities CRB desk. Stock X, fair value starts at **HKD 100.00**. Desk quotes **99.95 / 100.05** (0.05 half-spread), 10k shares each side. Hedge threshold: |position| > 20k shares. Hedge instrument: HSI futures, hedge ratio (beta) **0.9**. X is hard-to-borrow (~1.5% annualized borrow fee).

| Time | Event | Position | Trade P&L vs fair |
|---|---|---|---|
| 09:35 | Client BUYS 20,000 @ 100.05 | short 20k | +1,000 (sold 0.05 over fair) |
| 09:52 | Client SELLS 12,000 @ 99.95 | short 8k | +600 (bought 0.05 under fair) |
| 10:10 | Client BUYS 30,000 @ 100.05 | short 38k | +1,500 |
| 10:11 | **Hedge**: |short 38k| > 20k → **BUY** HSI futures covering 0.9 × 38k = 34.2k share-equivalent | | |
| 11:30–13:00 | Lunch; market moves: X falls **2.0%** to 98.00, HSI futures fall only **1.6%** | | stock MTM: +2.00 × 38k = **+76,000**; futures: −1.6% × 34.2k-equiv = **−54,720** |
| 14:20 | Desk short → **skew quotes UP** to 98.10/98.20. Client SELLS 25,000 @ 98.10 | short 13k | −2,500 (paid 0.10 over fair to shed risk) |
| 14:21 | Hedge rebalanced down (partial unwind) | | |
| 15:40 | Client BUYS 13,000 @ 98.20 | **flat** | +2,600 |
| 15:41 | Unwind remaining futures | | |

**Day P&L:**

| Line | HKD |
|---|---|
| Spread capture (1,000 + 600 + 1,500 − 2,500 + 2,600) | +3,200 |
| Market move net of hedge (stock +76,000 − futures 54,720) | +21,280 |
| Futures transaction costs | −500 |
| Borrow cost (short 38k, ~5h, HTB name) | −200 |
| **Total** | **≈ +23,780** |

**How to read it — this is the whole business:**

- **+3,200 spread capture** is the repeatable franchise edge. It accrues steadily regardless of market direction.
- **+21,280** looks like profit but is **noise** — it's the unhedged residual (0.56% of the position; beta 0.9 × 1.6% only covered 1.44% of a 2.0% move). If the market had moved the other way, this line is **−21,280**. The hedge's job was to shrink the swing from ±76,000 (naked) to ±21,280 (basis risk only) — that's why desks hedge.
- **−2,500 skew cost** was the price of attracting the exact flow that flattened the short. Long-run it's cheap insurance against holding risk overnight.
- **−500 / −200** are the frictions: hedging costs money, being short costs money.

**The bad day (why this is a hard job):** a client BUYS 50k @ 100.05 right before X rallies +2%. Desk is short 50k: MTM −97,500 vs +2,500 spread → net ≈ **−95,000**. Even with an instant futures hedge (beta 0.9, futures +1.8% → +81,000), the desk loses ≈ **−14,000** to basis and timing. The spread edge is real but tiny relative to one piece of informed flow. Real desks defend with better fair-value signals, aggressive skewing, and client toxicity awareness — this motivates the future-work section.

## 5. Implementation plan (step by step)

New package: `src/main/java/CRB/`. Zero changes to matching algorithms.

### Step 0 — Expose fills (small prep change)
`AbstractOrderMatcher.trades` is currently package-private with no getter. Add a `@Getter` (Lombok, already used) so the simulator can drain new `Trade`s after each event and feed them to the desk ledger. `Trade` already carries `makerId/takerId` — desk orders are identified by ID registry.

### Step 1 — `CRB/FairValueProcess.java`
The market price the desk marks to. A seeded random walk (drift + vol params), advanced once per iteration. Without this, the book has no price dynamics and MTM/hedging are meaningless.

### Step 2 — `CRB/FuturesMarket.java`
NOT a second matching engine — a price process: `futuresPrice = fairValue * beta + basisNoise`. Hedge execution: open/close futures position at current price minus a tx cost. Tracks futures position + realized hedge P&L.

### Step 3 — `CRB/CentralRiskBook.java` (the ledger, ~80 lines)
- `netPosition` (signed shares), desk order-ID registry
- P&L breakdown: `spreadCapture`, `hedgePnl`, `borrowCost`
- `onFill(Trade)` — update position and P&L when a desk order is the maker/taker
- `unrealizedPnl(fairValue)`, `totalPnl(fairValue)`
- `printReport()` — end-of-run P&L explain

### Step 4 — `CRB/MarketMakerDesk.java` (the strategy)
- Quoting: `bid = fair - halfSpread - skew(pos)`, `ask = fair + halfSpread - skew(pos)` where `skew(pos) = k * pos / 1000` (linear inventory skew; long → quotes shift down, short → up). Cancel stale quotes, re-quote each iteration.
- Hedging policy: when `|pos| > threshold`, hedge the delta with futures — **short stock → buy futures, long stock → sell futures**, sized `beta * delta`.
- Borrow cost: accrues on short inventory at `borrowCostBps`.

### Step 5 — Hook into `OrderbookSimulator`
- New config flag `CRB_ENABLED` (default false — existing behavior untouched; existing tests keep passing).
- In CRB mode: the desk owns the passive side (its quotes replace random `PASSIVE_BUY/SELL`); `AGGRESSIVE_BUY/SELL` become client market orders; `CANCEL/MOD` events are skipped (the desk manages its own quotes); each iteration advances `FairValueProcess`, drains trades → `desk.onFill`, then `desk.maybeHedge()`.
- Hook point: `OrderbookSimulator.simulateEvents()` switch, plus `ob.getMatchingEngine().getTrades()`.

### Step 6 — Config
New `src/main/resources/simulationConfigCRB.properties` + optional keys in `SimulationConfig` (parsed only when present, so existing configs stay valid): `CRB_ENABLED`, `CRB_HALF_SPREAD_TICKS`, `CRB_QUOTE_SIZE`, `CRB_SKEW_TICKS_PER_1000_POS`, `CRB_HEDGE_THRESHOLD`, `CRB_HEDGE_MODE` (NONE|STOCK|FUTURES), `CRB_HEDGE_BETA`, `CRB_HEDGE_TX_COST_BPS`, `CRB_BORROW_COST_BPS`, `CRB_FAIR_VALUE_DRIFT`, `CRB_FAIR_VALUE_VOL`, `CRB_FUTURES_BASIS_NOISE`.

### Step 7 — The experiment (the payoff)
Three runs, **same seed**, identical client flow, different `CRB_HEDGE_MODE`:
- **NONE** — no hedging: expect largest P&L variance, inventory random-walks (shows *why* hedging exists)
- **STOCK** — hedge with same-stock market orders: stable but expensive (pays full spread)
- **FUTURES** — hedge with correlated futures: cheapest hedge cost, but P&L wobbles with basis (shows the tracking-error trade-off)

Report per run: total P&L, P&L std dev, total hedge cost, max |inventory|. The NONE vs FUTURES gap in variance = the value of hedging; STOCK vs FUTURES gap in cost = why desks use futures.

### Step 8 — Tests
`CentralRiskBookTest` (fill math, MTM), `MarketMakerDeskTest` (skew direction: long → quotes shift down; hedge trigger + direction: short → buy futures), `FairValueProcessTest` (seeded determinism). Fixed seeds, JUnit 5, matching existing test style.

## 6. Future improvements (toward industry realism)

1. **Informed / momentum-chasing client flow** — a fraction of clients trade in the direction of the next move (the bad-day scenario). Turns the sim from "too easy" into the real adverse-selection game; motivates wider spreads and skewing. *Highest-value next step.*
2. **Fair-value signal** — fair value = mid + k × recent flow imbalance (a naive alpha). Teaches why the quote anchor matters more than the skew.
3. **Multi-desk flow + internalization** — a second desk (e.g., derivatives) generating correlated flow; the central book nets the two before hedging the residual; crossing client A's buy against client B's sell internally. This is the "central" story that makes it a CRB rather than a market maker.
4. **Competing passive liquidity** — other participants quoting at the touch; queue position and re-quote latency start to matter.
5. **Avellaneda-Stoikov optimal quoting** — reservation price + optimal spread from inventory and risk aversion; the quant backbone of real desks.
6. **Multi-currency FX P&L** — positions in HKD/JPY/KRW reported in one base currency; FX spot moves become a P&L line.
7. **Per-name borrow cost / hard-to-borrow lists** — borrow cost varies by name; affects skew policy and which shorts the desk will hold.
8. **Market-structure realism** — Poisson event timing (Watts/Delft paper in `pdfs/`), opening/closing auctions, price limit bands (China ±10%, Korea ±30%), lunch breaks.
9. **Second strategy: cash-futures basis trading** — trade the spread between the index futures and the basket when it deviates from fair value (the desk's other classic Asia book, alongside flow MM). ETF create/redeem arb as a variant.
10. **Production-style reporting** — risk limits, capital usage, per-day P&L explain by component — the reporting layer a real CRB developer spends much of their time on.
