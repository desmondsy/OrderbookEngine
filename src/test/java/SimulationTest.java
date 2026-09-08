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
        Orderbook ob = new Orderbook(OrderMatcherFactory.createOrderMatcher(simulationConfig.getMatchingEngine()), random);
        OrderbookSimulator simulator = new OrderbookSimulator(ob, simulationConfig, random);

        simulator.run();

        // values are deterministic for this seed (event probabilities map is a LinkedHashMap)
        Assertions.assertEquals(28065, ob.getTotalBidSize());
        Assertions.assertEquals(43584, ob.getTotalAskSize());
        Assertions.assertEquals(98, ob.getBestAsk());
        Assertions.assertEquals(97, ob.getBestBid());
        Assertions.assertEquals(36, ob.getBestAskSize());
        Assertions.assertEquals(11903, ob.getBestBidSize());
    }
}
