package Simulation;

import java.util.Random;

/**
 * Hidden "true" price process that order flow is generated around. The fair value moves on
 * its own — drift and volatility per event — and the book tracks it through ordinary order
 * events (see OrderFlowGenerator). Uses the simulation's Random so runs stay deterministic.
 */
public class FairValueProcess {

    private double fairValue;
    private final double driftPerEvent;
    private final double volPerEvent;
    private final Random random;

    public FairValueProcess(double initValue, double driftPerEvent, double volPerEvent, Random random) {
        this.fairValue = initValue;
        this.driftPerEvent = driftPerEvent;
        this.volPerEvent = volPerEvent;
        this.random = random;
    }

    /** Advances fair value by one event step and returns the new value. */
    public double step() {
        fairValue += driftPerEvent + volPerEvent * random.nextGaussian();
        return fairValue;
    }

    public double current() {
        return fairValue;
    }
}
