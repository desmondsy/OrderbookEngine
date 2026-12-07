import MatchingEngine.OrderMatcherFactory;
import Orderbook.Orderbook;
import Simulation.OrderbookSimulator;
import Simulation.SimulationConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Random;

public class SimulationTest {

    @Test
    public void testRunSimulation()
    {
        Random random = new Random(345);
        SimulationConfig simulationConfig = new SimulationConfig("simulationConfig-test.properties"); // files in src/resources/test take precedence
        Assertions.assertFalse(simulationConfig.isOrderBookLoggingEnabled());
        Orderbook ob = new Orderbook(OrderMatcherFactory.createOrderMatcher(simulationConfig.getMatchingEngine()), random);
        OrderbookSimulator simulator = new OrderbookSimulator(ob, simulationConfig, random);
        Assertions.assertFalse(ob.isOrderBookLoggingEnabled());

        simulator.run();

        // values are deterministic for this seed (event probabilities map is a LinkedHashMap, fair value process is seeded)
        Assertions.assertEquals(719, ob.getTotalBidSize());
        Assertions.assertEquals(8378, ob.getTotalAskSize());
        Assertions.assertEquals(96.31, ob.getBestAsk(), 1e-9);
        Assertions.assertEquals(96.3, ob.getBestBid(), 1e-9);
        Assertions.assertEquals(6, ob.getBestAskSize());
        Assertions.assertEquals(16, ob.getBestBidSize());
    }
}
