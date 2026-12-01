package Simulation;

import Orderbook.Orderbook;
import Orders.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Generates order parameters conditioned on the gap between fair value and the current mid,
 * so price evolution emerges from ordinary order events:
 *
 * - Passive orders quote around fair value (makers post where they think value is)
 * - Aggressive orders: informed traders (fraction p) trade toward fair value, noise traders random
 * - Cancel/modify target stale quotes (price levels far from fair value) first
 *
 * Reads the book (mid, resting levels) but never mutates it.
 *
 * Every decision has a plain method and a {@code ...WithReason} variant that additionally returns a
 * human-readable explanation. Both delegate to the same private core, so they consume the identical
 * random sequence — enabling/disabling tracing never changes the simulation outcome.
 */
public class OrderFlowGenerator {

    /** Decision + human-readable explanation of how it was reached. */
    public record PriceDecision(double price, String reason) {}
    public record SideDecision(Side side, String reason) {}
    public record LevelDecision(Double level, String reason) {}

    // core decision data — the random-consuming logic lives in the private core methods so the
    // plain and traced paths always draw the same random numbers in the same order (determinism)
    private record PassiveData(double price, double noise) {}
    private record AggressiveData(Side side, boolean informed, double fair, double mid) {}
    private record StaleData(Double level, double weight, double totalWeight, int levelCount) {}

    private final Orderbook ob;
    private final FairValueProcess fairValueProcess;
    private final double tickSize;
    private final double makerHalfSpread;
    private final double makerPlacementNoise;
    private final double informedFlowFraction;
    private final Random random;

    public OrderFlowGenerator(Orderbook ob, FairValueProcess fairValueProcess, double tickSize,
                              double makerHalfSpread, double makerPlacementNoise,
                              double informedFlowFraction, Random random) {
        this.ob = ob;
        this.fairValueProcess = fairValueProcess;
        this.tickSize = tickSize;
        this.makerHalfSpread = makerHalfSpread;
        this.makerPlacementNoise = makerPlacementNoise;
        this.informedFlowFraction = informedFlowFraction;
        this.random = random;
    }

    /** Passive quote around fair value: bid below, ask above, plus placement noise. */
    public double passiveOrderPrice(Side side) {
        return passiveData(side).price();
    }

    public PriceDecision passiveOrderPriceWithReason(Side side) {
        PassiveData d = passiveData(side);
        String sign = side == Side.BUY ? "-" : "+";
        String reason = String.format("fair %.4f %s halfSpread %.4f %s noise %.4f -> %.2f",
                fairValueProcess.current(), sign, makerHalfSpread, sign, d.noise(), d.price());
        return new PriceDecision(d.price(), reason);
    }

    private PassiveData passiveData(Side side) {
        double noise = random.nextDouble() * makerPlacementNoise;
        double price = side == Side.BUY
                ? fairValueProcess.current() - makerHalfSpread - noise
                : fairValueProcess.current() + makerHalfSpread + noise;
        return new PassiveData(roundToTick(price), noise);
    }

    /** Direction for an aggressive order: informed traders trade toward fair value, noise traders random. */
    public Side aggressiveSide() {
        return aggressiveData().side();
    }

    public SideDecision aggressiveSideWithReason() {
        AggressiveData d = aggressiveData();
        String reason = d.informed()
                ? String.format("informed flow (fair %.4f %s mid %.4f) -> %s",
                        d.fair(), d.fair() > d.mid() ? ">" : "<=", d.mid(), d.side())
                : String.format("noise flow: coin flip -> %s", d.side());
        return new SideDecision(d.side(), reason);
    }

    private AggressiveData aggressiveData() {
        boolean informed = random.nextDouble() < informedFlowFraction;
        double fair = fairValueProcess.current();
        double mid = midPrice();
        boolean buy = informed ? fair > mid : random.nextBoolean();
        return new AggressiveData(buy ? Side.BUY : Side.SELL, informed, fair, mid);
    }

    /** Re-price target for a modified quote: back around fair value. */
    public double modPrice(Side side) {
        return passiveOrderPrice(side);
    }

    public PriceDecision modPriceWithReason(Side side) {
        PriceDecision d = passiveOrderPriceWithReason(side);
        return new PriceDecision(d.price(), "reprice toward fair: " + d.reason());
    }

    /**
     * Price level on the given side to cancel/modify, weighted by distance from fair value —
     * stale quotes (far from fair) are managed first. Returns null if the side has no levels.
     */
    public Double staleLevelOn(Side side) {
        return staleData(side).level();
    }

    public LevelDecision staleLevelWithReason(Side side) {
        StaleData d = staleData(side);
        if (d.level() == null) {
            return new LevelDecision(null, "no resting levels on " + side);
        }
        String reason = String.format(
                "stale pick weighted by |level - fair|: chose %.2f (weight %.4f of %.4f over %d levels)",
                d.level(), d.weight(), d.totalWeight(), d.levelCount());
        return new LevelDecision(d.level(), reason);
    }

    private StaleData staleData(Side side) {
        Map<Double, ?> levelMap = side == Side.BUY ? ob.getBuyOrderIds() : ob.getSellOrderIds();
        if (levelMap.isEmpty()) {
            return new StaleData(null, 0d, 0d, 0);
        }

        List<Double> levels = new ArrayList<>(levelMap.keySet());
        double totalWeight = 0d;
        for (double level : levels) {
            totalWeight += Math.abs(level - fairValueProcess.current()) + tickSize;
        }

        double r = random.nextDouble() * totalWeight;
        for (double level : levels) {
            double weight = Math.abs(level - fairValueProcess.current()) + tickSize;
            r -= weight;
            if (r <= 0) {
                return new StaleData(level, weight, totalWeight, levels.size());
            }
        }
        double last = levels.get(levels.size() - 1);
        return new StaleData(last, Math.abs(last - fairValueProcess.current()) + tickSize, totalWeight, levels.size());
    }

    private double roundToTick(double price) {
        return Math.round(price / tickSize) * tickSize;
    }

    private double midPrice() {
        double bestBid = ob.getBestBid();
        double bestAsk = ob.getBestAsk();
        // sentinel guard: if a side is somehow empty, fall back to fair value
        if (bestBid <= Integer.MIN_VALUE || bestAsk >= Integer.MAX_VALUE) {
            return fairValueProcess.current();
        }
        return (bestBid + bestAsk) / 2.0;
    }
}
