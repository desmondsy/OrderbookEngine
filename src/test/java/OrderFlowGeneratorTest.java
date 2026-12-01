import MatchingEngine.OrderMatcherFactory;
import Orderbook.Orderbook;
import Orders.Order;
import Orders.Side;
import Simulation.FairValueProcess;
import Simulation.OrderFlowGenerator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Random;

public class OrderFlowGeneratorTest {

    private Orderbook createBook(Random random)
    {
        return new Orderbook(OrderMatcherFactory.createOrderMatcher("pricetime"), random);
    }

    @Test
    public void testPassiveQuotesHugFairValue()
    {
        Random random = new Random(7);
        FairValueProcess fairValue = new FairValueProcess(100.0, 0.0, 0.0, random);
        OrderFlowGenerator generator = new OrderFlowGenerator(createBook(random), fairValue, 0.01, 0.02, 0.01, 0.15, random);

        for (int i = 0; i < 1000; i++) {
            double bid = generator.passiveOrderPrice(Side.BUY);
            double ask = generator.passiveOrderPrice(Side.SELL);
            Assertions.assertTrue(bid <= 100.0 + 1e-9, "bid must be at or below fair value, got " + bid);
            Assertions.assertTrue(ask >= 100.0 - 1e-9, "ask must be at or above fair value, got " + ask);
            Assertions.assertTrue(bid >= 99.9 && ask <= 100.1, "quotes should stay near fair value");
        }
    }

    @Test
    public void testFullyInformedFlowTradesTowardFairValue()
    {
        Random random = new Random(11);
        FairValueProcess fairValue = new FairValueProcess(100.0, 0.0, 0.0, random);

        // mid above fair -> informed flow sells
        Orderbook book = createBook(random);
        book.addOrder(new Order(0, Side.BUY, 10, 101.0));
        book.addOrder(new Order(0, Side.SELL, 10, 101.1));
        OrderFlowGenerator generator = new OrderFlowGenerator(book, fairValue, 0.01, 0.02, 0.01, 1.0, random);
        for (int i = 0; i < 100; i++) {
            Assertions.assertEquals(Side.SELL, generator.aggressiveSide());
        }

        // mid below fair -> informed flow buys
        Orderbook book2 = createBook(random);
        book2.addOrder(new Order(0, Side.BUY, 10, 99.0));
        book2.addOrder(new Order(0, Side.SELL, 10, 99.1));
        OrderFlowGenerator generator2 = new OrderFlowGenerator(book2, fairValue, 0.01, 0.02, 0.01, 1.0, random);
        for (int i = 0; i < 100; i++) {
            Assertions.assertEquals(Side.BUY, generator2.aggressiveSide());
        }
    }

    @Test
    public void testNoiseFlowIsUnbiased()
    {
        Random random = new Random(13);
        FairValueProcess fairValue = new FairValueProcess(100.0, 0.0, 0.0, random);
        Orderbook book = createBook(random);
        book.addOrder(new Order(0, Side.BUY, 10, 99.0));
        book.addOrder(new Order(0, Side.SELL, 10, 101.0));
        OrderFlowGenerator generator = new OrderFlowGenerator(book, fairValue, 0.01, 0.02, 0.01, 0.0, random);

        int buys = 0;
        for (int i = 0; i < 10000; i++) {
            if (generator.aggressiveSide() == Side.BUY) {
                buys++;
            }
        }
        Assertions.assertTrue(buys > 4000 && buys < 6000, "noise flow should be roughly 50/50, got buys=" + buys);
    }

    @Test
    public void testStaleLevelsPreferred()
    {
        Random random = new Random(17);
        FairValueProcess fairValue = new FairValueProcess(100.0, 0.0, 0.0, random);
        Orderbook book = createBook(random);
        // near level: 99.9 (distance 0.1), far level: 99.0 (distance 1.0) -> far picked ~90% of the time
        book.addOrder(new Order(0, Side.BUY, 10, 99.9));
        book.addOrder(new Order(0, Side.BUY, 10, 99.0));
        OrderFlowGenerator generator = new OrderFlowGenerator(book, fairValue, 0.01, 0.02, 0.01, 0.15, random);

        int farPicks = 0;
        for (int i = 0; i < 2000; i++) {
            if (generator.staleLevelOn(Side.BUY) == 99.0) {
                farPicks++;
            }
        }
        Assertions.assertTrue(farPicks > 1400, "stale (far) level should be chosen most of the time, got " + farPicks);
    }

    @Test
    public void testStaleLevelOnEmptySideReturnsNull()
    {
        Random random = new Random(19);
        FairValueProcess fairValue = new FairValueProcess(100.0, 0.0, 0.0, random);
        OrderFlowGenerator generator = new OrderFlowGenerator(createBook(random), fairValue, 0.01, 0.02, 0.01, 0.15, random);
        Assertions.assertNull(generator.staleLevelOn(Side.BUY));
    }

    @Test
    public void testWithReasonVariantsMatchPlainOutcomes()
    {
        // the traced and plain paths must consume the identical random sequence
        Random randomA = new Random(21);
        Random randomB = new Random(21);
        FairValueProcess fairA = new FairValueProcess(100.0, 0.0, 0.0, randomA);
        FairValueProcess fairB = new FairValueProcess(100.0, 0.0, 0.0, randomB);

        Orderbook bookA = createBook(randomA);
        Orderbook bookB = createBook(randomB);
        bookA.addOrder(new Order(0, Side.BUY, 10, 99.9));
        bookA.addOrder(new Order(0, Side.BUY, 10, 99.0));
        bookA.addOrder(new Order(0, Side.SELL, 10, 100.1));
        bookB.addOrder(new Order(0, Side.BUY, 10, 99.9));
        bookB.addOrder(new Order(0, Side.BUY, 10, 99.0));
        bookB.addOrder(new Order(0, Side.SELL, 10, 100.1));

        OrderFlowGenerator plain = new OrderFlowGenerator(bookA, fairA, 0.01, 0.02, 0.01, 0.15, randomA);
        OrderFlowGenerator traced = new OrderFlowGenerator(bookB, fairB, 0.01, 0.02, 0.01, 0.15, randomB);

        for (int i = 0; i < 1000; i++)
        {
            Assertions.assertEquals(plain.passiveOrderPrice(Side.BUY),
                    traced.passiveOrderPriceWithReason(Side.BUY).price(), 0.0);
            Assertions.assertEquals(plain.passiveOrderPrice(Side.SELL),
                    traced.passiveOrderPriceWithReason(Side.SELL).price(), 0.0);
            Assertions.assertEquals(plain.aggressiveSide(),
                    traced.aggressiveSideWithReason().side());
            Assertions.assertEquals(plain.staleLevelOn(Side.BUY),
                    traced.staleLevelWithReason(Side.BUY).level());
            Assertions.assertEquals(plain.staleLevelOn(Side.SELL),
                    traced.staleLevelWithReason(Side.SELL).level());
        }

        Assertions.assertFalse(traced.passiveOrderPriceWithReason(Side.BUY).reason().isEmpty());
        Assertions.assertFalse(traced.aggressiveSideWithReason().reason().isEmpty());
        Assertions.assertFalse(traced.staleLevelWithReason(Side.SELL).reason().isEmpty());
    }
}
