package UI;

import MatchingEngine.OrderMatcherFactory;
import Orderbook.Orderbook;
import Orders.Trade;
import Simulation.BookSnapshot;
import Simulation.EventTrace;
import Simulation.OrderbookSimulator;
import Simulation.SimulationConfig;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import javax.imageio.ImageIO;

/**
 * Live visualization of the orderbook simulation: depth ladder + full-history price chart.
 *
 * Usage: java -cp <jar-or-classpath> UI.OrderbookUI [configFile] [seed]
 * Defaults: simulationConfig.properties / 123.
 *
 * The simulation runs on a worker thread and pushes immutable BookSnapshots into a bounded
 * queue; backpressure on the queue throttles the sim. A 30 FPS Swing timer drains the queue
 * and repaints. Per-event debug logging is disabled (root level WARN) so it doesn't dominate.
 * Stop ends the sim but keeps the window (and final plot) on screen; Save PNG exports the chart.
 *
 * The GUI starts in step mode: the book is seeded and the initial state is shown, then nothing
 * happens until Step (one explained event per click) or Resume (continuous running). Step
 * automatically enables tracing, so every click appends an EventTrace (why the event was picked,
 * the flow decision, the action, fills and BBO change) to the bottom panel.
 */
public class OrderbookUI {

    private static final int[] SPEED_OPTIONS = {1, 10, 100, 1000, 10000};
    private static final int[] DELAY_OPTIONS = {0, 100, 250, 500, 1000};

    private final OrderbookSimulator simulator;
    private final DepthLadderPanel ladderPanel = new DepthLadderPanel();
    private final PriceChartPanel chartPanel = new PriceChartPanel();
    private final JLabel statsLabel = new JLabel("Starting...");
    private final JButton pauseButton = new JButton("Resume");
    private final JButton stepButton = new JButton("Step");
    private final JCheckBox traceCheckBox = new JCheckBox("Trace");
    private final JTextArea traceArea = new JTextArea();
    private final int seed;

    private JSlider speedSlider; // field so trace mode can restore the snapshot rate on toggle-off

    private final BlockingQueue<BookSnapshot> snapshotQueue = new ArrayBlockingQueue<>(2);
    // the GUI starts in step mode: the book is seeded, then nothing happens until Step (or Resume)
    private volatile boolean paused = true;
    private volatile boolean stopped = false;
    private long lastEventCount = 0;

    public OrderbookUI(String configFile, int seed) {
        // per-event debug logging would dominate runtime; keep WARN and above in UI mode
        Configurator.setRootLevel(Level.WARN);
        this.seed = seed;

        Random random = new Random(seed);
        SimulationConfig config = new SimulationConfig(configFile);
        Orderbook ob = new Orderbook(OrderMatcherFactory.createOrderMatcher(config.getMatchingEngine()), random);
        simulator = new OrderbookSimulator(ob, config, random);
        simulator.setSnapshotDepth(12);
        simulator.setSnapshotEveryN(100);
        simulator.setSnapshotListener(snapshot -> {
            try {
                snapshotQueue.put(snapshot);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        // traces only flow when trace mode is on (checked in the UI); emitted from the sim thread,
        // so marshal to the EDT. Volume is low (one per stepped event).
        simulator.setTraceListener(trace -> SwingUtilities.invokeLater(() -> appendTrace(trace)));
    }

    private void buildAndShow() {
        JFrame frame = new JFrame("Orderbook Simulation");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());
        frame.add(buildControlBar(), BorderLayout.NORTH);

        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, ladderPanel, chartPanel);
        splitPane.setResizeWeight(0.35);
        splitPane.setDividerLocation(420);
        splitPane.setBorder(null);

        // trace area: per-event explanation, most useful when stepping with Trace enabled
        traceArea.setEditable(false);
        traceArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        traceArea.setBackground(new Color(0x14161A));
        traceArea.setForeground(new Color(0xC8CDD2));
        JScrollPane traceScroll = new JScrollPane(traceArea);
        traceScroll.setBorder(BorderFactory.createTitledBorder("Event trace - click Step to walk through events"));
        traceScroll.setPreferredSize(new Dimension(1200, 200));

        JSplitPane verticalSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, splitPane, traceScroll);
        verticalSplit.setResizeWeight(0.8);
        verticalSplit.setBorder(null);
        frame.add(verticalSplit, BorderLayout.CENTER);

        frame.setSize(1200, 820);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                simulator.stop();
            }
        });

        startSimulationThread();
        startRenderTimer();
    }

    private JPanel buildControlBar() {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        bar.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));

        pauseButton.addActionListener(e -> {
            if (paused) {
                simulator.resume();
                paused = false;
                pauseButton.setText("Pause");
            } else {
                simulator.pause();
                paused = true;
                pauseButton.setText("Resume");
            }
        });
        bar.add(pauseButton);

        stepButton.addActionListener(e -> {
            // one click = one explained step: pause the sim, turn tracing on, process one event
            if (!paused) {
                simulator.pause();
                paused = true;
                pauseButton.setText("Resume");
            }
            if (!traceCheckBox.isSelected()) {
                traceCheckBox.setSelected(true);
                simulator.setTraceEnabled(true);
                simulator.setSnapshotEveryN(1);
            }
            simulator.step(1);
        });
        bar.add(stepButton);

        JButton stopButton = new JButton("Stop");
        stopButton.addActionListener(e -> {
            simulator.stop();
            stopped = true;
            pauseButton.setEnabled(false);
            stepButton.setEnabled(false);
        });
        bar.add(stopButton);

        JButton saveButton = new JButton("Save PNG");
        saveButton.addActionListener(e -> saveChartPng());
        bar.add(saveButton);

        bar.add(new JLabel("Events/snapshot:"));
        speedSlider = new JSlider(0, SPEED_OPTIONS.length - 1, 2);
        speedSlider.setSnapToTicks(true);
        speedSlider.setMajorTickSpacing(1);
        speedSlider.setPaintTicks(true);
        JLabel speedValueLabel = new JLabel(String.valueOf(SPEED_OPTIONS[speedSlider.getValue()]));
        speedSlider.addChangeListener(e -> {
            int value = SPEED_OPTIONS[speedSlider.getValue()];
            simulator.setSnapshotEveryN(value);
            speedValueLabel.setText(String.valueOf(value));
        });
        bar.add(speedSlider);
        bar.add(speedValueLabel);

        bar.add(new JLabel("Delay ms:"));
        JSlider delaySlider = new JSlider(0, DELAY_OPTIONS.length - 1, 0);
        delaySlider.setSnapToTicks(true);
        delaySlider.setMajorTickSpacing(1);
        delaySlider.setPaintTicks(true);
        JLabel delayValueLabel = new JLabel(String.valueOf(DELAY_OPTIONS[delaySlider.getValue()]));
        delaySlider.addChangeListener(e -> {
            int value = DELAY_OPTIONS[delaySlider.getValue()];
            simulator.setSnapshotDelayMs(value);
            delayValueLabel.setText(String.valueOf(value));
        });
        bar.add(delaySlider);
        bar.add(delayValueLabel);

        traceCheckBox.addActionListener(e -> {
            boolean on = traceCheckBox.isSelected();
            simulator.setTraceEnabled(on);
            // trace mode wants one snapshot per event so the ladder/chart move with each step
            simulator.setSnapshotEveryN(on ? 1 : SPEED_OPTIONS[speedSlider.getValue()]);
        });
        bar.add(traceCheckBox);

        statsLabel.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 0));
        bar.add(statsLabel);

        return bar;
    }

    /** Called on the EDT only (via the trace listener). */
    private void appendTrace(EventTrace t) {
        traceArea.append(formatTrace(t));
        // keep the area bounded when tracing while running at speed
        int len = traceArea.getDocument().getLength();
        if (len > 100_000) {
            String text = traceArea.getText();
            traceArea.setText("... (earlier traces trimmed)\n" + text.substring(text.length() - 20_000));
        }
    }

    private static String formatTrace(EventTrace t) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("-- Event #%d ------------------------------------------------------%n", t.getEventIndex()));
        sb.append(String.format("Picked : %s%n", t.getEvent()));
        sb.append(String.format("Why    : %s%n", t.getPickReason()));
        sb.append(String.format("Fair   : %.2f   Mid: %s%n", t.getFairValue(), fmtPrice(t.getMidBefore())));
        if (t.getDecisionReason() != null) {
            sb.append(String.format("Decision: %s%n", t.getDecisionReason()));
        }
        if (t.getAction() != null) {
            sb.append(String.format("Action : %s%n", t.getAction()));
        }
        if (!t.getTrades().isEmpty()) {
            StringBuilder fills = new StringBuilder();
            for (Trade tr : t.getTrades()) {
                if (fills.length() > 0) {
                    fills.append(" | ");
                }
                fills.append(String.format("%d @ %s", tr.getVolume(), fmtPrice(tr.getPrice())));
            }
            sb.append(String.format("Fills  : %s%n", fills));
        }
        sb.append(String.format("BBO    : %s / %s  ->  %s / %s%n",
                fmtPrice(t.getBestBidBefore()), fmtPrice(t.getBestAskBefore()),
                fmtPrice(t.getBestBidAfter()), fmtPrice(t.getBestAskAfter())));
        sb.append(String.format("Totals : bid %d -> %d   ask %d -> %d%n%n",
                t.getTotalBidBefore(), t.getTotalBidAfter(),
                t.getTotalAskBefore(), t.getTotalAskAfter()));
        return sb.toString();
    }

    private static String fmtPrice(double price) {
        if (price <= Integer.MIN_VALUE || price >= Integer.MAX_VALUE) {
            return "--";
        }
        return String.format("%.2f", price);
    }

    /** Renders the price chart panel to a PNG in the working directory. */
    private void saveChartPng() {
        try {
            BufferedImage image = new BufferedImage(Math.max(1, chartPanel.getWidth()),
                    Math.max(1, chartPanel.getHeight()), BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = image.createGraphics();
            chartPanel.paint(g2);
            g2.dispose();

            File file = new File(String.format("price_chart_seed_%d.png", seed));
            ImageIO.write(image, "png", file);
            statsLabel.setText("Saved " + file.getAbsolutePath());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(null, "Failed to save PNG: " + ex.getMessage(),
                    "Save failed", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void startSimulationThread() {
        // pause before starting so the sim seeds the book and then waits for a Step
        simulator.pause();
        Thread simThread = new Thread(simulator::runLive, "sim-worker");
        simThread.setDaemon(true);
        simThread.start();
    }

    private void startRenderTimer() {
        Timer timer = new Timer(33, e -> {
            BookSnapshot latest = null;
            BookSnapshot s;
            while ((s = snapshotQueue.poll()) != null) {
                latest = s;
            }
            if (latest != null) {
                ladderPanel.updateSnapshot(latest);
                chartPanel.updateSnapshot(latest);

                double eventsPerSec = (latest.getEventIndex() - lastEventCount) / 0.033;
                lastEventCount = latest.getEventIndex();
                String lastEvent = latest.getLastEvent() == null ? "init" : latest.getLastEvent().name();
                String state = stopped ? "STOPPED" : paused ? "PAUSED" : "RUNNING";
                statsLabel.setText(String.format("Events: %d | %.0f ev/s | Fair: %.2f | Last: %s | %s",
                        latest.getEventIndex(), eventsPerSec, latest.getFairValue(), lastEvent, state));
            }
        });
        timer.start();
    }

    public static void main(String[] args) {
        String configFile = args.length > 0 ? args[0] : "simulationConfig.properties";
        int seed = 123;
        if (args.length > 1) {
            seed = Integer.parseInt(args[1]);
        }

        final String finalConfigFile = configFile;
        final int finalSeed = seed;
        SwingUtilities.invokeLater(() -> new OrderbookUI(finalConfigFile, finalSeed).buildAndShow());
    }
}
