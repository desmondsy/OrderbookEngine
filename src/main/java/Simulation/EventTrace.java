package Simulation;

import Orders.Trade;
import lombok.Getter;

import java.util.List;

/**
 * Immutable explanation of a single simulated event, for step-by-step inspection in the UI:
 * which event was picked and why, the flow-generator decision behind it, the resulting order
 * action, the fills (price changes) it caused, and the BBO/totals before and after.
 * Built on the sim thread only.
 */
@Getter
public class EventTrace {

    private final long eventIndex;
    private final Event event;
    private final String pickReason;      // why pickEvent landed on this event type
    private final double fairValue;       // fair value used for this event (after the per-event step)
    private final double midBefore;       // mid before the event
    private final String decisionReason;  // why the flow generator chose what it chose
    private final String action;          // the resulting order/orderbook action (null if skipped)
    private final double bestBidBefore;
    private final double bestAskBefore;
    private final double bestBidAfter;
    private final double bestAskAfter;
    private final int totalBidBefore;
    private final int totalAskBefore;
    private final int totalBidAfter;
    private final int totalAskAfter;
    private final List<Trade> trades;     // fills caused by this event

    public EventTrace(long eventIndex, Event event, String pickReason, double fairValue,
                      double midBefore, String decisionReason, String action,
                      double bestBidBefore, double bestAskBefore,
                      double bestBidAfter, double bestAskAfter,
                      int totalBidBefore, int totalAskBefore,
                      int totalBidAfter, int totalAskAfter,
                      List<Trade> trades) {
        this.eventIndex = eventIndex;
        this.event = event;
        this.pickReason = pickReason;
        this.fairValue = fairValue;
        this.midBefore = midBefore;
        this.decisionReason = decisionReason;
        this.action = action;
        this.bestBidBefore = bestBidBefore;
        this.bestAskBefore = bestAskBefore;
        this.bestBidAfter = bestBidAfter;
        this.bestAskAfter = bestAskAfter;
        this.totalBidBefore = totalBidBefore;
        this.totalAskBefore = totalAskBefore;
        this.totalBidAfter = totalBidAfter;
        this.totalAskAfter = totalAskAfter;
        this.trades = trades;
    }
}
