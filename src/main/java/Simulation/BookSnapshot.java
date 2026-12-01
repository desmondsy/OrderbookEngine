package Simulation;

import Orders.Trade;
import lombok.Getter;

import java.util.List;

/**
 * Immutable point-in-time view of the orderbook, built on the simulation thread (the only thread
 * that mutates the book) and consumed by UI threads. UI code must never touch the Orderbook directly.
 */
@Getter
public class BookSnapshot {

    private final long eventIndex;
    private final Event lastEvent; // null for the initial post-init snapshot

    // top-N levels, best-first (bids descending, asks ascending); parallel price/qty arrays
    private final double[] bidPrices;
    private final int[] bidQtys;
    private final double[] askPrices;
    private final int[] askQtys;

    private final double bestBid;
    private final double bestAsk;
    private final int bestBidSize;
    private final int bestAskSize;
    private final int totalBidSize;
    private final int totalAskSize;
    private final double fairValue;

    // trades that occurred since the previous snapshot (stamped with this snapshot's eventIndex)
    private final List<Trade> newTrades;

    public BookSnapshot(long eventIndex, Event lastEvent,
                        double[] bidPrices, int[] bidQtys,
                        double[] askPrices, int[] askQtys,
                        double bestBid, double bestAsk,
                        int bestBidSize, int bestAskSize,
                        int totalBidSize, int totalAskSize,
                        double fairValue, List<Trade> newTrades) {
        this.eventIndex = eventIndex;
        this.lastEvent = lastEvent;
        this.bidPrices = bidPrices;
        this.bidQtys = bidQtys;
        this.askPrices = askPrices;
        this.askQtys = askQtys;
        this.bestBid = bestBid;
        this.bestAsk = bestAsk;
        this.bestBidSize = bestBidSize;
        this.bestAskSize = bestAskSize;
        this.totalBidSize = totalBidSize;
        this.totalAskSize = totalAskSize;
        this.fairValue = fairValue;
        this.newTrades = newTrades;
    }
}
