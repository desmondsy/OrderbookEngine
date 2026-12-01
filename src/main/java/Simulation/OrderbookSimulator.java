package Simulation;

import Orderbook.Orderbook;
import Orders.Limit;
import Orders.Order;
import Orders.Side;
import Orders.Trade;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class OrderbookSimulator {

    private static final Logger logger = LogManager.getLogger(OrderbookSimulator.class);
    private Orderbook ob;

    private final String MATCHING_ENGINE;
    private final int INIT_ITERATIONS; // build the book, no matching during this phase
    private final int ITERATIONS; // post init
    private final double PRORATA_FAR_TOUCH_MIN_MULTIPLIER;
    private final double PRORATA_FAR_TOUCH_MAX_MULTIPLIER;

    private final Map<Event, Double> eventProbabilitiesMap; // event type mix only — direction/price come from the flow generator
    private final FairValueProcess fairValueProcess;
    private final OrderFlowGenerator flowGenerator;

    private Random random;

    // live/UI mode support: snapshots are emitted on the sim thread (the only thread touching the book).
    // The listener is expected to be the bottleneck (e.g. a bounded queue) so backpressure throttles the sim.
    private BookSnapshotListener snapshotListener = null;
    private volatile int snapshotEveryN = 1;
    private volatile long snapshotDelayMs = 0;
    private int snapshotDepth = 12;
    private long eventIndex = 0;
    private int lastTradeCount = 0;
    private boolean emitNextSnapshot = false; // sim thread only
    private Event lastProcessedEvent = null; // sim thread only, for snapshot attribution

    // step-through tracing: emits a per-event EventTrace explanation (UI trace mode).
    // Trace mode consumes the identical random sequence as plain mode (see OrderFlowGenerator),
    // so enabling it never changes the simulated outcome.
    private volatile boolean traceEnabled = false;
    private volatile Consumer<EventTrace> traceListener = null;
    private String traceDecision = null; // sim thread only, filled by process methods when traceEnabled
    private String traceAction = null;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean paused = false;
    private final AtomicInteger stepsToRun = new AtomicInteger(0);
    private final Object pauseLock = new Object();

    public OrderbookSimulator(Orderbook ob, SimulationConfig simulationConfig, Random random)
    {
        this.ob = ob;
        this.MATCHING_ENGINE = simulationConfig.getMatchingEngine();
        this.INIT_ITERATIONS = simulationConfig.getInitIterations();
        this.ITERATIONS = simulationConfig.getIterations();
        this.PRORATA_FAR_TOUCH_MIN_MULTIPLIER = simulationConfig.getProRataFarTouchMinMultiplier();
        this.PRORATA_FAR_TOUCH_MAX_MULTIPLIER = simulationConfig.getProRataFarTouchMaxMultiplier();

        this.eventProbabilitiesMap = EventProbabilitiesLoader.createEventProbabilitiesMap();
        this.fairValueProcess = new FairValueProcess(simulationConfig.getFairValueInit(),
                simulationConfig.getFairValueDriftPerEvent(), simulationConfig.getFairValueVolPerEvent(), random);
        this.flowGenerator = new OrderFlowGenerator(ob, fairValueProcess, simulationConfig.getTickSize(),
                simulationConfig.getMakerHalfSpread(), simulationConfig.getMakerPlacementNoise(),
                simulationConfig.getInformedFlowFraction(), random);

        this.random = random;
    }

    public void run()
    {
        logParameters();
        initializeOrderbook();
        simulateEvents();
    }

    private void initializeOrderbook()
    {
        // seed the book with quotes around fair value
        ob.addOrder(new Order(0, Side.BUY, 50, flowGenerator.passiveOrderPrice(Side.BUY)));
        ob.addOrder(new Order(0, Side.SELL, 50, flowGenerator.passiveOrderPrice(Side.SELL)));

        // initialize the order book with passive orders only on each side.
        for (int i=0;i<INIT_ITERATIONS;i++) {
            int volume = generateRandomNumber(1, 100);

            if (random.nextDouble() > 0.5)
            {
                // PASSIVE BUY
                ob.addOrder(new Order(0, Side.BUY, volume, flowGenerator.passiveOrderPrice(Side.BUY)));
            }
            else
            {
                // PASSIVE SELL
                ob.addOrder(new Order(0, Side.SELL, volume, flowGenerator.passiveOrderPrice(Side.SELL)));
            }
        }
    }

    private void simulateEvents()
    {
        // core simulation method
        for (int i=0;i<ITERATIONS;i++)
        {
            Event event = pickEvent(eventProbabilitiesMap);
            logger.debug("\n");

            if (event == null)
            {
                logger.error("event is null. Not processing further.");
                continue;
            }

            fairValueProcess.step();
            processEvent(event);
        }

        ob.printOrderbook();
    }

    /**
     * Live variant of the simulation: runs until {@link #stop()} is called instead of a fixed
     * ITERATIONS count. Emits a {@link BookSnapshot} to the listener (if set) every
     * {@code snapshotEveryN} events, plus one initial snapshot after book initialization.
     * Identical event sequence to {@code run()} for the same seed.
     */
    public void runLive()
    {
        logParameters();
        initializeOrderbook();
        running.set(true);
        emitSnapshot(null);

        while (running.get())
        {
            waitIfPaused();
            if (!running.get())
            {
                break;
            }

            if (traceEnabled && traceListener != null)
            {
                if (!processTracedEvent())
                {
                    continue;
                }
            }
            else
            {
                Event event = pickEvent(eventProbabilitiesMap);
                if (event == null)
                {
                    logger.error("event is null. Not processing further.");
                    continue;
                }

                fairValueProcess.step();
                processEvent(event);
                lastProcessedEvent = event;
                eventIndex++;
            }

            if (snapshotListener != null && (emitNextSnapshot || eventIndex % snapshotEveryN == 0))
            {
                emitSnapshot(lastProcessedEvent);
                emitNextSnapshot = false;

                // optional live-mode throttle: slows the sim so events are easy to follow
                if (snapshotDelayMs > 0)
                {
                    try
                    {
                        Thread.sleep(snapshotDelayMs);
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        ob.printOrderbook();
    }

    private void waitIfPaused()
    {
        synchronized (pauseLock)
        {
            while (paused && running.get() && stepsToRun.get() == 0)
            {
                try
                {
                    pauseLock.wait();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return;
                }
            }

            if (stepsToRun.get() > 0)
            {
                // consume one step: process a single event even while paused
                stepsToRun.decrementAndGet();
                emitNextSnapshot = true; // steps always produce a snapshot so the UI updates
            }
        }
    }

    public void pause()
    {
        paused = true;
    }

    public void resume()
    {
        synchronized (pauseLock)
        {
            paused = false;
            pauseLock.notifyAll();
        }
    }

    public void stop()
    {
        running.set(false);
        resume();
    }

    public void step(int n)
    {
        synchronized (pauseLock)
        {
            stepsToRun.addAndGet(n);
            pauseLock.notifyAll();
        }
    }

    public void setSnapshotListener(BookSnapshotListener snapshotListener)
    {
        this.snapshotListener = snapshotListener;
    }

    public void setSnapshotEveryN(int snapshotEveryN)
    {
        this.snapshotEveryN = Math.max(1, snapshotEveryN);
    }

    public void setSnapshotDelayMs(long snapshotDelayMs)
    {
        this.snapshotDelayMs = Math.max(0, snapshotDelayMs);
    }

    public void setSnapshotDepth(int snapshotDepth)
    {
        this.snapshotDepth = Math.max(1, snapshotDepth);
    }

    public void setTraceEnabled(boolean traceEnabled)
    {
        this.traceEnabled = traceEnabled;
    }

    public void setTraceListener(Consumer<EventTrace> traceListener)
    {
        this.traceListener = traceListener;
    }

    private void emitSnapshot(Event lastEvent)
    {
        if (snapshotListener == null)
        {
            return;
        }
        snapshotListener.onSnapshot(buildSnapshot(lastEvent));
    }

    /**
     * Copies the top-N levels of both sides and the trades that occurred since the last snapshot.
     * Called on the sim thread only, so reading the book directly is safe.
     */
    private BookSnapshot buildSnapshot(Event lastEvent)
    {
        List<Double> bidPricesList = new ArrayList<>();
        List<Integer> bidQtysList = new ArrayList<>();
        int bidLevels = 0;
        for (Limit limit : ob.getBidLimits())
        {
            if (bidLevels >= snapshotDepth) break;
            bidPricesList.add(limit.getPrice());
            bidQtysList.add(limit.getTotalVolumeAtLimit());
            bidLevels++;
        }

        List<Double> askPricesList = new ArrayList<>();
        List<Integer> askQtysList = new ArrayList<>();
        int askLevels = 0;
        for (Limit limit : ob.getAskLimits())
        {
            if (askLevels >= snapshotDepth) break;
            askPricesList.add(limit.getPrice());
            askQtysList.add(limit.getTotalVolumeAtLimit());
            askLevels++;
        }

        List<Trade> allTrades = ob.getMatchingEngine().getTrades();
        List<Trade> newTrades = new ArrayList<>(allTrades.subList(lastTradeCount, allTrades.size()));
        lastTradeCount = allTrades.size();

        return new BookSnapshot(eventIndex, lastEvent,
                bidPricesList.stream().mapToDouble(Double::doubleValue).toArray(),
                bidQtysList.stream().mapToInt(Integer::intValue).toArray(),
                askPricesList.stream().mapToDouble(Double::doubleValue).toArray(),
                askQtysList.stream().mapToInt(Integer::intValue).toArray(),
                ob.getBestBid(), ob.getBestAsk(),
                ob.getBestBidSize(), ob.getBestAskSize(),
                ob.getTotalBidSize(), ob.getTotalAskSize(),
                fairValueProcess.current(),
                newTrades);
    }

    /**
     * Picks, explains, processes and traces a single event. Returns false if no event was picked.
     * Must consume the identical random sequence as the plain path in {@code runLive()}.
     */
    private boolean processTracedEvent()
    {
        EventPick pick = pickWithReason(true);
        if (pick.event() == null)
        {
            logger.error("event is null. Not processing further.");
            return false;
        }

        double bestBidBefore = ob.getBestBid();
        double bestAskBefore = ob.getBestAsk();
        int totalBidBefore = ob.getTotalBidSize();
        int totalAskBefore = ob.getTotalAskSize();

        fairValueProcess.step();
        double fairValue = fairValueProcess.current();
        double midBefore = (bestBidBefore <= Integer.MIN_VALUE || bestAskBefore >= Integer.MAX_VALUE)
                ? fairValue : (bestBidBefore + bestAskBefore) / 2.0;

        traceDecision = null;
        traceAction = null;
        lastProcessedEvent = pick.event();
        int tradesBefore = ob.getMatchingEngine().getTrades().size();
        processEvent(pick.event());

        List<Trade> allTrades = ob.getMatchingEngine().getTrades();
        List<Trade> eventTrades = new ArrayList<>(allTrades.subList(tradesBefore, allTrades.size()));

        EventTrace trace = new EventTrace(eventIndex, pick.event(), pick.reason(), fairValue, midBefore,
                traceDecision, traceAction,
                bestBidBefore, bestAskBefore, ob.getBestBid(), ob.getBestAsk(),
                totalBidBefore, totalAskBefore, ob.getTotalBidSize(), ob.getTotalAskSize(),
                eventTrades);

        eventIndex++;
        traceListener.accept(trace);
        return true;
    }

    private record EventPick(Event event, String reason) {}

    /**
     * Single implementation of the weighted event pick; the reason string is only built when
     * requested (tracing), so plain mode pays no extra cost and both modes draw identically.
     */
    private EventPick pickWithReason(boolean withReason)
    {
        double randomValue = random.nextDouble();
        double cumulativeProbability = 0.0;

        for (Map.Entry<Event, Double> entry : eventProbabilitiesMap.entrySet()) {
            cumulativeProbability += entry.getValue();
            if (randomValue <= cumulativeProbability) {
                String reason = withReason
                        ? String.format("random %.4f fell in bucket %s (weight %.4f, cumulative %.4f)",
                                randomValue, entry.getKey(), entry.getValue(), cumulativeProbability)
                        : null;
                return new EventPick(entry.getKey(), reason);
            }
        }

        return new EventPick(null, withReason ? "no bucket matched" : null);
    }

    private static String fmtPrice(double price)
    {
        if (price <= Integer.MIN_VALUE || price >= Integer.MAX_VALUE)
        {
            return "--";
        }
        return String.format("%.2f", price);
    }

    private void processEvent(Event event)
    {
            switch (event)
            {
                case PASSIVE_BUY:
                    processPassiveBuy();
                    break;

                case PASSIVE_SELL:
                    processPassiveSell();
                    break;

                case AGGRESSIVE_BUY:
                case AGGRESSIVE_SELL:
                    // direction is decided by the flow generator (informed vs noise), not by the picked event type
                    processAggressiveEvent();
                    break;

                case MOD_BUY:
                    processModBuy();
                    break;

                case MOD_SELL:
                    processModSell();
                    break;

                case CANCEL_BUY:
                    processCancelBuy();
                    break;

                case CANCEL_SELL:
                    processCancelSell();
                    break;

                default:
                    break;
        }
    }

    private void processPassiveBuy()
    {
        double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.PriceDecision d = flowGenerator.passiveOrderPriceWithReason(Side.BUY);
            price = d.price();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.passiveOrderPrice(Side.BUY);
        }
        int volume = generateVolume(true, false);
        if (traceEnabled)
        {
            traceAction = String.format("add limit BUY %d @ %s", volume, fmtPrice(price));
        }

        logger.debug("New event: PASSIVE_BUY - creating new order with price: {}, qty: {}", price, volume);
        ob.addOrder(new Order(0, Side.BUY, volume, price));
    }

    private void processPassiveSell()
    {
        double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.PriceDecision d = flowGenerator.passiveOrderPriceWithReason(Side.SELL);
            price = d.price();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.passiveOrderPrice(Side.SELL);
        }
        int volume = generateVolume(false, false);
        if (traceEnabled)
        {
            traceAction = String.format("add limit SELL %d @ %s", volume, fmtPrice(price));
        }

        logger.debug("New event: PASSIVE_SELL - creating new order with price: {}, qty: {}", price, volume);
        ob.addOrder(new Order(0, Side.SELL, volume, price));
    }

    private void processAggressiveEvent()
    {
        Side side;
        if (traceEnabled)
        {
            OrderFlowGenerator.SideDecision d = flowGenerator.aggressiveSideWithReason();
            side = d.side();
            traceDecision = d.reason();
        }
        else
        {
            side = flowGenerator.aggressiveSide();
        }
        if (side == Side.BUY)
        {
            processAggressiveBuy();
        }
        else
        {
            processAggressiveSell();
        }
    }

    private void processAggressiveBuy()
    {
        int volume = generateVolume(true, true);
        boolean isMarket = random.nextDouble() > 0.5;
        if (isMarket)
        {
            if (traceEnabled)
            {
                traceAction = String.format("market BUY %d", volume);
            }
            logger.debug("New event: AGGRESSIVE_BUY (market) - volume: {}", volume);
            ob.addOrder(new Order(0, Side.BUY, volume, null));
        }
        else
        {
            // aggressive limit order - far touch
            double price = ob.getBestAsk();
            if (traceEnabled)
            {
                traceAction = String.format("limit BUY %d @ %s (far touch)", volume, fmtPrice(price));
            }
            logger.debug("New event: AGGRESSIVE_BUY (limit) - price: {}, volume: {}", price, volume);
            ob.addOrder(new Order(0, Side.BUY, volume, price));
        }
    }

    private void processAggressiveSell()
    {
//        ob.printOrderbookWithOrders();

        int volume = generateVolume(false, true);
        boolean isMarket = random.nextDouble() > 0.5;
        if (isMarket)
        {
            if (traceEnabled)
            {
                traceAction = String.format("market SELL %d", volume);
            }
            logger.debug("New event: AGGRESSIVE_SELL (market) - volume: {}", volume);
            ob.addOrder(new Order(0, Side.SELL, volume, null));
        }
        else
        {
            // aggressive limit order - far touch
            double price = ob.getBestBid();
            if (traceEnabled)
            {
                traceAction = String.format("limit SELL %d @ %s (far touch)", volume, fmtPrice(price));
            }
            logger.debug("New event: AGGRESSIVE_SELL (limit) - price: {}, volume: {}", price, volume);
            ob.addOrder(new Order(0, Side.SELL, volume, price));
        }
    }

    private void processModBuy()
    {
        Double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.LevelDecision d = flowGenerator.staleLevelWithReason(Side.BUY);
            price = d.level();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.staleLevelOn(Side.BUY);
        }
        if (price == null || ob.getBuyOrderIds().get(price) == null || ob.getBuyOrderIds().get(price).isEmpty())
        {
            if (traceEnabled)
            {
                traceAction = "no buy levels to modify - skipped";
            }
            logger.debug("MOD_BUY - no order levels to mod. Skipping.");
            return;
        }

        int buyOrderIdToMod = ob.getBuyOrderIds().get(price).chooseRandomItem();
        Order orderToMod = ob.getOrderMap().get(buyOrderIdToMod);

        if (random.nextDouble() > 0.5)
        {
            // mod qty
            int newQty = generateRandomNumber(1, 100);
            if (traceEnabled)
            {
                traceAction = String.format("mod qty BUY #%d @ %s: %d -> %d",
                        buyOrderIdToMod, fmtPrice(price), orderToMod.getCurrentQuantity(), newQty);
            }

            logger.debug("New event: MOD_BUY - going to mod orderID: {}, qty from {} to {}",
                    buyOrderIdToMod, ob.getOrderMap().get(buyOrderIdToMod).getCurrentQuantity(), newQty);
            ob.modifyOrderQty(buyOrderIdToMod, newQty);
        }
        else
        {
            // mod price: reprice toward fair value
            double newPrice;
            if (traceEnabled)
            {
                OrderFlowGenerator.PriceDecision d = flowGenerator.modPriceWithReason(Side.BUY);
                newPrice = d.price();
                traceDecision += " | " + d.reason();
                traceAction = String.format("reprice BUY #%d: %s -> %s",
                        buyOrderIdToMod, fmtPrice(price), fmtPrice(newPrice));
            }
            else
            {
                newPrice = flowGenerator.modPrice(Side.BUY);
            }
            logger.debug("New event: MOD_BUY - going to mod orderID: {} price to {}", buyOrderIdToMod, newPrice);
            ob.modifyOrderPrice(buyOrderIdToMod, newPrice);
        }
    }

    private void processModSell()
    {
        Double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.LevelDecision d = flowGenerator.staleLevelWithReason(Side.SELL);
            price = d.level();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.staleLevelOn(Side.SELL);
        }
        if (price == null || ob.getSellOrderIds().get(price) == null || ob.getSellOrderIds().get(price).isEmpty())
        {
            if (traceEnabled)
            {
                traceAction = "no sell levels to modify - skipped";
            }
            logger.debug("MOD_SELL - no order levels to mod. Skipping.");
            return;
        }

        int sellOrderIdToMod = ob.getSellOrderIds().get(price).chooseRandomItem();
        Order orderToMod = ob.getOrderMap().get(sellOrderIdToMod);

        if (random.nextDouble() > 0.5)
        {
            // mod qty
            int newQty = generateRandomNumber(1, 100);
            if (traceEnabled)
            {
                traceAction = String.format("mod qty SELL #%d @ %s: %d -> %d",
                        sellOrderIdToMod, fmtPrice(price), orderToMod.getCurrentQuantity(), newQty);
            }
            logger.debug("New event: MOD_SELL - going to mod orderID: {}, qty from {} to {}",
                    sellOrderIdToMod, ob.getOrderMap().get(sellOrderIdToMod).getCurrentQuantity(), newQty);
            ob.modifyOrderQty(sellOrderIdToMod, newQty);
        }
        else
        {
            // mod price: reprice toward fair value
            double newPrice;
            if (traceEnabled)
            {
                OrderFlowGenerator.PriceDecision d = flowGenerator.modPriceWithReason(Side.SELL);
                newPrice = d.price();
                traceDecision += " | " + d.reason();
                traceAction = String.format("reprice SELL #%d: %s -> %s",
                        sellOrderIdToMod, fmtPrice(price), fmtPrice(newPrice));
            }
            else
            {
                newPrice = flowGenerator.modPrice(Side.SELL);
            }
            logger.debug("New event: MOD_SELL - going to mod orderID: {} price to {}", sellOrderIdToMod, newPrice);
            ob.modifyOrderPrice(sellOrderIdToMod, newPrice);
        }
    }

    private void processCancelBuy()
    {
        Double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.LevelDecision d = flowGenerator.staleLevelWithReason(Side.BUY);
            price = d.level();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.staleLevelOn(Side.BUY);
        }
        if (price == null || ob.getBuyOrderIds().get(price) == null || ob.getBuyOrderIds().get(price).isEmpty())
        {
            if (traceEnabled)
            {
                traceAction = "no buy levels to cancel - skipped";
            }
            logger.debug("CANCEL_BUY - price level does not exist yet or there are no orders on that price level. Skipping.");
            return;
        }

        int buyOrderIdToCancel = ob.getBuyOrderIds().get(price).chooseRandomItem();
        Order orderToCancel = ob.getOrderMap().get(buyOrderIdToCancel);
        if (traceEnabled)
        {
            traceAction = String.format("cancel BUY #%d: qty %d @ %s",
                    buyOrderIdToCancel, orderToCancel.getCurrentQuantity(), fmtPrice(price));
        }
        logger.debug("CANCEL_BUY - going to cancel orderID: {}", buyOrderIdToCancel);
        ob.removeOrder(buyOrderIdToCancel, false);
    }

    private void processCancelSell()
    {
        Double price;
        if (traceEnabled)
        {
            OrderFlowGenerator.LevelDecision d = flowGenerator.staleLevelWithReason(Side.SELL);
            price = d.level();
            traceDecision = d.reason();
        }
        else
        {
            price = flowGenerator.staleLevelOn(Side.SELL);
        }
        if (price == null || ob.getSellOrderIds().get(price) == null || ob.getSellOrderIds().get(price).isEmpty())
        {
            if (traceEnabled)
            {
                traceAction = "no sell levels to cancel - skipped";
            }
            logger.debug("CANCEL_SELL - price level does not exist yet or there are no orders on that price level. Skipping.");
            return;
        }

        int sellOrderIdToCancel = ob.getSellOrderIds().get(price).chooseRandomItem();
        Order orderToCancel = ob.getOrderMap().get(sellOrderIdToCancel);
        if (traceEnabled)
        {
            traceAction = String.format("cancel SELL #%d: qty %d @ %s",
                    sellOrderIdToCancel, orderToCancel.getCurrentQuantity(), fmtPrice(price));
        }
        logger.debug("CANCEL_SELL - going to cancel orderID: {}", sellOrderIdToCancel);
        ob.removeOrder(sellOrderIdToCancel, false);
    }

    private int generateVolume(boolean isBuy, boolean isAggressiveEvent)
    {
        if (MATCHING_ENGINE.contains("prorata") && isAggressiveEvent)
        {
            // random value between PRORATA_FAR_TOUCH_MIN_MULTIPLIER and PRORATA_FAR_TOUCH_MAX_MULTIPLIER
            double rand = PRORATA_FAR_TOUCH_MIN_MULTIPLIER + random.nextDouble() * (PRORATA_FAR_TOUCH_MAX_MULTIPLIER - PRORATA_FAR_TOUCH_MIN_MULTIPLIER);

            // for pro rata orders, we want to simulate larger order quantities in order to see the pro rata distribution effect more clearly
            if (isBuy)
            {
                logger.debug("generating prorata volume. rand: {}, bestAskVolume: {}", rand, ob.getBestAskSize());
                return Math.max(1, (int) (rand * ob.getBestAskSize()));
            }
            else
            {
                logger.debug("generating prorata volume. rand: {}, bestBidVolume: {}", rand, ob.getBestBidSize());
                return Math.max(1, (int) (rand * ob.getBestBidSize()));
            }
        }

        return generateRandomNumber(1, 100);
    }

    private Event pickEvent(Map<Event, Double> eventProbabilitiesMap)
    {
        return pickWithReason(false).event();
    }

    public int generateRandomNumber(int min, int max) {
        return random.nextInt(max - min + 1) + min;
    }

    private void logParameters()
    {
        logger.debug("SIMULATION PARAMETERS:");
        logger.debug("MATCHING_ENGINE: {}", MATCHING_ENGINE);
        logger.debug("INIT_ITERATIONS: {}", INIT_ITERATIONS);
        logger.debug("ITERATIONS: {}", ITERATIONS);
        logger.debug("FAIR_VALUE_INIT: {}", fairValueProcess.current());
        logger.debug("PRORATA_FAR_TOUCH_MIN_MULTIPLIER: {}", PRORATA_FAR_TOUCH_MIN_MULTIPLIER);
        logger.debug("PRORATA_FAR_TOUCH_MAX_MULTIPLIER: {}", PRORATA_FAR_TOUCH_MAX_MULTIPLIER);
        logger.debug("\n");
    }
}
