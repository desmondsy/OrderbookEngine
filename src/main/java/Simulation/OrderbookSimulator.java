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

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean paused = false;
    private final AtomicInteger stepsToRun = new AtomicInteger(0);
    private final Object pauseLock = new Object();

    public OrderbookSimulator(Orderbook ob, SimulationConfig simulationConfig, Random random)
    {
        this.ob = ob;
        this.ob.setOrderBookLoggingEnabled(simulationConfig.isOrderBookLoggingEnabled());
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

            Event event = pickEvent(eventProbabilitiesMap);
            if (event == null)
            {
                logger.error("event is null. Not processing further.");
                continue;
            }

            fairValueProcess.step();
            processEvent(event);
            eventIndex++;

            if (snapshotListener != null && (emitNextSnapshot || eventIndex % snapshotEveryN == 0))
            {
                emitSnapshot(event);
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
                newTrades);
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
        double price = flowGenerator.passiveOrderPrice(Side.BUY);
        int volume = generateVolume(true, false);

        logger.debug("New event: PASSIVE_BUY - creating new order with price: {}, qty: {}", price, volume);
        ob.addOrder(new Order(0, Side.BUY, volume, price));
    }

    private void processPassiveSell()
    {
        double price = flowGenerator.passiveOrderPrice(Side.SELL);
        int volume = generateVolume(false, false);

        logger.debug("New event: PASSIVE_SELL - creating new order with price: {}, qty: {}", price, volume);
        ob.addOrder(new Order(0, Side.SELL, volume, price));
    }

    private void processAggressiveEvent()
    {
        Side side = flowGenerator.aggressiveSide();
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
        if (random.nextDouble() > 0.5)
        {
            // market order
            logger.debug("New event: AGGRESSIVE_BUY (market) - volume: {}", volume);
            ob.addOrder(new Order(0, Side.BUY, volume, null));
        }
        else
        {
            // aggressive limit order - far touch
            double price = ob.getBestAsk();
            logger.debug("New event: AGGRESSIVE_BUY (limit) - price: {}, volume: {}", price, volume);
            ob.addOrder(new Order(0, Side.BUY, volume, price));
        }
    }

    private void processAggressiveSell()
    {
//        ob.printOrderbookWithOrders();

        int volume = generateVolume(false, true);
        if (random.nextDouble() > 0.5)
        {
            // market order
            logger.debug("New event: AGGRESSIVE_SELL (market) - volume: {}", volume);
            ob.addOrder(new Order(0, Side.SELL, volume, null));
        }
        else
        {
            // aggressive limit order - far touch
            double price = ob.getBestBid();
            logger.debug("New event: AGGRESSIVE_SELL (limit) - price: {}, volume: {}", price, volume);
            ob.addOrder(new Order(0, Side.SELL, volume, price));
        }
    }

    private void processModBuy()
    {
        Double price = flowGenerator.staleLevelOn(Side.BUY);
        if (price == null || ob.getBuyOrderIds().get(price) == null || ob.getBuyOrderIds().get(price).isEmpty())
        {
            logger.debug("MOD_BUY - no order levels to mod. Skipping.");
            return;
        }

        int buyOrderIdToMod = ob.getBuyOrderIds().get(price).chooseRandomItem();

        if (random.nextDouble() > 0.5)
        {
            // mod qty
            int newQty = generateRandomNumber(1, 100);

            logger.debug("New event: MOD_BUY - going to mod orderID: {}, qty from {} to {}",
                    buyOrderIdToMod, ob.getOrderMap().get(buyOrderIdToMod).getCurrentQuantity(), newQty);
            ob.modifyOrderQty(buyOrderIdToMod, newQty);
        }
        else
        {
            // mod price: reprice toward fair value
            double newPrice = flowGenerator.modPrice(Side.BUY);
            logger.debug("New event: MOD_BUY - going to mod orderID: {} price to {}", buyOrderIdToMod, newPrice);
            ob.modifyOrderPrice(buyOrderIdToMod, newPrice);
        }
    }

    private void processModSell()
    {
        Double price = flowGenerator.staleLevelOn(Side.SELL);
        if (price == null || ob.getSellOrderIds().get(price) == null || ob.getSellOrderIds().get(price).isEmpty())
        {
            logger.debug("MOD_SELL - no order levels to mod. Skipping.");
            return;
        }

        int sellOrderIdToMod = ob.getSellOrderIds().get(price).chooseRandomItem();

        if (random.nextDouble() > 0.5)
        {
            // mod qty
            int newQty = generateRandomNumber(1, 100);
            logger.debug("New event: MOD_SELL - going to mod orderID: {}, qty from {} to {}",
                    sellOrderIdToMod, ob.getOrderMap().get(sellOrderIdToMod).getCurrentQuantity(), newQty);
            ob.modifyOrderQty(sellOrderIdToMod, newQty);
        }
        else
        {
            // mod price: reprice toward fair value
            double newPrice = flowGenerator.modPrice(Side.SELL);
            logger.debug("New event: MOD_SELL - going to mod orderID: {} price to {}", sellOrderIdToMod, newPrice);
            ob.modifyOrderPrice(sellOrderIdToMod, newPrice);
        }
    }

    private void processCancelBuy()
    {
        Double price = flowGenerator.staleLevelOn(Side.BUY);
        if (price == null || ob.getBuyOrderIds().get(price) == null || ob.getBuyOrderIds().get(price).isEmpty())
        {
            logger.debug("CANCEL_BUY - price level does not exist yet or there are no orders on that price level. Skipping.");
            return;
        }

        int buyOrderIdToCancel = ob.getBuyOrderIds().get(price).chooseRandomItem();
        logger.debug("CANCEL_BUY - going to cancel orderID: {}", buyOrderIdToCancel);
        ob.removeOrder(buyOrderIdToCancel, false);
    }

    private void processCancelSell()
    {
        Double price = flowGenerator.staleLevelOn(Side.SELL);
        if (price == null || ob.getSellOrderIds().get(price) == null || ob.getSellOrderIds().get(price).isEmpty())
        {
            logger.debug("CANCEL_SELL - price level does not exist yet or there are no orders on that price level. Skipping.");
            return;
        }

        int sellOrderIdToCancel = ob.getSellOrderIds().get(price).chooseRandomItem();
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
        double randomValue = random.nextDouble();
        double cumulativeProbability = 0.0;

        for (Map.Entry<Event, Double> entry : eventProbabilitiesMap.entrySet()) {
            cumulativeProbability += entry.getValue();
            if (randomValue <= cumulativeProbability) {
                return entry.getKey();
            }
        }

        return null;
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
