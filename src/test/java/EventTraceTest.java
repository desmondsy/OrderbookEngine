import MatchingEngine.OrderMatcherFactory;
import Orderbook.Orderbook;
import Simulation.EventTrace;
import Simulation.OrderbookSimulator;
import Simulation.SimulationConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class EventTraceTest {

    private static final int SEED = 99;
    private static final int STEPS = 500;

    /**
     * Runs runLive() paused, steps STEPS events, waits for the snapshots (1 initial + STEPS steps)
     * to confirm the steps were consumed, then stops. Returns the final book.
     */
    private Orderbook runStepped(boolean traceEnabled, List<EventTrace> traces) throws InterruptedException
    {
        Random random = new Random(SEED);
        SimulationConfig config = new SimulationConfig("simulationConfig-test.properties");
        Orderbook ob = new Orderbook(OrderMatcherFactory.createOrderMatcher(config.getMatchingEngine()), random);
        OrderbookSimulator simulator = new OrderbookSimulator(ob, config, random);
        simulator.setTraceEnabled(traceEnabled);
        if (traces != null)
        {
            simulator.setTraceListener(traces::add);
        }

        CountDownLatch done = new CountDownLatch(1 + STEPS); // 1 initial snapshot + one per step
        simulator.setSnapshotEveryN(1);
        simulator.setSnapshotListener(s -> done.countDown());

        simulator.pause();
        Thread simThread = new Thread(simulator::runLive, "sim");
        simThread.start();
        simulator.step(STEPS);

        Assertions.assertTrue(done.await(30, TimeUnit.SECONDS), "steps were not consumed in time");
        simulator.stop();
        simThread.join(5000);
        return ob;
    }

    @Test
    public void testTraceEnabledProducesIdenticalBookAndWellFormedTraces() throws InterruptedException
    {
        List<EventTrace> traces = new ArrayList<>();
        Orderbook traced = runStepped(true, traces);
        Orderbook plain = runStepped(false, null);

        // trace mode must not change the simulated outcome (identical random consumption)
        Assertions.assertEquals(plain.getBestBid(), traced.getBestBid(), 0.0);
        Assertions.assertEquals(plain.getBestAsk(), traced.getBestAsk(), 0.0);
        Assertions.assertEquals(plain.getTotalBidSize(), traced.getTotalBidSize());
        Assertions.assertEquals(plain.getTotalAskSize(), traced.getTotalAskSize());

        Assertions.assertEquals(STEPS, traces.size(), "one trace per stepped event");
        for (int i = 0; i < traces.size(); i++)
        {
            EventTrace t = traces.get(i);
            Assertions.assertEquals(i, t.getEventIndex(), "traces must be in event order");
            Assertions.assertNotNull(t.getEvent());
            Assertions.assertNotNull(t.getPickReason());
            Assertions.assertFalse(t.getPickReason().isEmpty());
            Assertions.assertNotNull(t.getAction(), "every event should describe its action");
        }
    }
}
