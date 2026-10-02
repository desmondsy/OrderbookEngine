import Simulation.FairValueProcess;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Random;

public class FairValueProcessTest {

    @Test
    public void testZeroVolDriftIsExact()
    {
        FairValueProcess process = new FairValueProcess(100.0, 0.01, 0.0, new Random(1));
        for (int i = 0; i < 100; i++) {
            process.step();
        }
        Assertions.assertEquals(101.0, process.current(), 1e-12); // 100 + 100 * 0.01
    }

    @Test
    public void testDeterministicGivenSeed()
    {
        FairValueProcess a = new FairValueProcess(100.0, 0.001, 0.02, new Random(42));
        FairValueProcess b = new FairValueProcess(100.0, 0.001, 0.02, new Random(42));
        for (int i = 0; i < 1000; i++) {
            Assertions.assertEquals(a.step(), b.step(), 0.0);
        }
    }

    @Test
    public void testVolatilityMovesPrice()
    {
        FairValueProcess process = new FairValueProcess(100.0, 0.0, 0.1, new Random(7));
        double first = process.current();
        for (int i = 0; i < 10000; i++) {
            process.step();
        }
        double last = process.current();
        // over 10k steps with vol 0.1 the price should wander noticeably but not absurdly far (std ≈ 10)
        Assertions.assertTrue(Math.abs(last - first) > 0.5, "price should have wandered with vol 0.1");
        Assertions.assertTrue(Math.abs(last - first) < 50.0, "price wandered implausibly far");
    }
}
