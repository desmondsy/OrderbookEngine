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
 */
public class OrderFlowGenerator {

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
        double noise = random.nextDouble() * makerPlacementNoise;
        double price = side == Side.BUY
                ? fairValueProcess.current() - makerHalfSpread - noise
                : fairValueProcess.current() + makerHalfSpread + noise;
        return roundToTick(price);
    }

    /** Direction for an aggressive order: informed traders trade toward fair value, noise traders random. */
    public Side aggressiveSide() {
        boolean informed = random.nextDouble() < informedFlowFraction;
        boolean buy = informed ? fairValueProcess.current() > midPrice() : random.nextBoolean();
        return buy ? Side.BUY : Side.SELL;
    }

    /** Re-price target for a modified quote: back around fair value. */
    public double modPrice(Side side) {
        return passiveOrderPrice(side);
    }

    /**
     * Price level on the given side to cancel/modify, weighted by distance from fair value —
     * stale quotes (far from fair) are managed first. Returns null if the side has no levels.
     */
    public Double staleLevelOn(Side side) {
        Map<Double, ?> levelMap = side == Side.BUY ? ob.getBuyOrderIds() : ob.getSellOrderIds();
        if (levelMap.isEmpty()) {
            return null;
        }

        List<Double> levels = new ArrayList<>(levelMap.keySet());
        double totalWeight = 0d;
        for (double level : levels) {
            totalWeight += Math.abs(level - fairValueProcess.current()) + tickSize;
        }

        double r = random.nextDouble() * totalWeight;
        for (double level : levels) {
            r -= Math.abs(level - fairValueProcess.current()) + tickSize;
            if (r <= 0) {
                return level;
            }
        }
        return levels.get(levels.size() - 1);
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
