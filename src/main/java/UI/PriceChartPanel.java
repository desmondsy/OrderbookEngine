package UI;

import Orders.Trade;
import Simulation.BookSnapshot;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Price chart of the full simulation history: best bid (green), best ask (red) as continuous
 * lines, last-trade price (amber) as a stepped line, and the hidden fair-value process (light
 * blue, dashed) that drives order flow. X-axis = event index (0 to latest), y-axis auto-scales
 * to the full run. Points are auto-downsampled (max ~MAX_POINTS per series, halved whenever
 * full) so rendering stays fast no matter how long the sim runs. Renders only from BookSnapshots.
 */
public class PriceChartPanel extends JPanel {

    private static final Color BG = new Color(0x14161A);
    private static final Color GRID = new Color(0x24282E);
    private static final Color AXIS_TEXT = new Color(0x9AA4AE);
    private static final Color BID_COLOR = new Color(0x4CAF50);
    private static final Color ASK_COLOR = new Color(0xE06C6C);
    private static final Color TRADE_COLOR = new Color(0xFFD54F);
    private static final Color FAIR_COLOR = new Color(0x4FC3F7);
    private static final Color HEADER_TEXT = new Color(0xE8E8E8);

    private static final Font FONT = new Font(Font.MONOSPACED, Font.PLAIN, 12);
    private static final int MAX_POINTS = 4000;
    private static final int PAD_LEFT = 70;
    private static final int PAD_RIGHT = 20;
    private static final int PAD_TOP = 40;
    private static final int PAD_BOTTOM = 30;

    private static class QuotePoint {
        final long eventIndex;
        final double bestBid;   // NaN if unavailable at this point
        final double bestAsk;
        final double fairValue; // hidden process driving order flow

        QuotePoint(long eventIndex, double bestBid, double bestAsk, double fairValue) {
            this.eventIndex = eventIndex;
            this.bestBid = bestBid;
            this.bestAsk = bestAsk;
            this.fairValue = fairValue;
        }
    }

    private static class TradePoint {
        final long eventIndex;
        final double price;

        TradePoint(long eventIndex, double price) {
            this.eventIndex = eventIndex;
            this.price = price;
        }
    }

    private final ArrayDeque<QuotePoint> quotePoints = new ArrayDeque<>();
    private final ArrayDeque<TradePoint> tradePoints = new ArrayDeque<>();
    private long latestEventIndex = 0;
    private int sampleStride = 1;      // after each decimation, only keep every stride-th snapshot
    private int samplesSinceAdd = 0;
    private double runningYMin = Double.MAX_VALUE;
    private double runningYMax = -Double.MAX_VALUE;

    public PriceChartPanel() {
        setBackground(BG);
        setPreferredSize(new Dimension(700, 600));
    }

    /** Called on the EDT only. */
    public void updateSnapshot(BookSnapshot snapshot) {
        latestEventIndex = snapshot.getEventIndex();

        if (++samplesSinceAdd >= sampleStride) {
            samplesSinceAdd = 0;
            double bid = snapshot.getBestBid() <= Integer.MIN_VALUE ? Double.NaN : snapshot.getBestBid();
            double ask = snapshot.getBestAsk() >= Integer.MAX_VALUE ? Double.NaN : snapshot.getBestAsk();
            quotePoints.addLast(new QuotePoint(snapshot.getEventIndex(), bid, ask, snapshot.getFairValue()));
            if (!Double.isNaN(bid)) {
                runningYMin = Math.min(runningYMin, bid);
                runningYMax = Math.max(runningYMax, bid);
            }
            if (!Double.isNaN(ask)) {
                runningYMin = Math.min(runningYMin, ask);
                runningYMax = Math.max(runningYMax, ask);
            }
            runningYMin = Math.min(runningYMin, snapshot.getFairValue());
            runningYMax = Math.max(runningYMax, snapshot.getFairValue());
        }

        for (Trade t : snapshot.getNewTrades()) {
            tradePoints.addLast(new TradePoint(snapshot.getEventIndex(), t.getPrice()));
            runningYMin = Math.min(runningYMin, t.getPrice());
            runningYMax = Math.max(runningYMax, t.getPrice());
        }

        // downsample: when a series fills up, halve it and double the stride
        if (quotePoints.size() > MAX_POINTS) {
            decimateQuotes();
            sampleStride *= 2;
        }
        if (tradePoints.size() > MAX_POINTS) {
            decimateTrades();
        }

        repaint();
    }

    private void decimateQuotes() {
        ArrayDeque<QuotePoint> halved = new ArrayDeque<>(quotePoints.size() / 2 + 1);
        boolean keep = true;
        for (QuotePoint p : quotePoints) {
            if (keep) {
                halved.addLast(p);
            }
            keep = !keep;
        }
        quotePoints.clear();
        quotePoints.addAll(halved);
        recomputeYRange();
    }

    private void decimateTrades() {
        ArrayDeque<TradePoint> halved = new ArrayDeque<>(tradePoints.size() / 2 + 1);
        boolean keep = true;
        for (TradePoint p : tradePoints) {
            if (keep) {
                halved.addLast(p);
            }
            keep = !keep;
        }
        tradePoints.clear();
        tradePoints.addAll(halved);
        recomputeYRange();
    }

    private void recomputeYRange() {
        runningYMin = Double.MAX_VALUE;
        runningYMax = -Double.MAX_VALUE;
        for (QuotePoint p : quotePoints) {
            if (!Double.isNaN(p.bestBid)) {
                runningYMin = Math.min(runningYMin, p.bestBid);
                runningYMax = Math.max(runningYMax, p.bestBid);
            }
            if (!Double.isNaN(p.bestAsk)) {
                runningYMin = Math.min(runningYMin, p.bestAsk);
                runningYMax = Math.max(runningYMax, p.bestAsk);
            }
            runningYMin = Math.min(runningYMin, p.fairValue);
            runningYMax = Math.max(runningYMax, p.fairValue);
        }
        for (TradePoint p : tradePoints) {
            runningYMin = Math.min(runningYMin, p.price);
            runningYMax = Math.max(runningYMax, p.price);
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(FONT);

        int width = getWidth();
        int height = getHeight();
        int plotW = width - PAD_LEFT - PAD_RIGHT;
        int plotH = height - PAD_TOP - PAD_BOTTOM;

        if (plotW <= 0 || plotH <= 0) return;

        long xMin = 0;
        long xMax = latestEventIndex;

        // y-scale spans the entire run (running min/max maintained incrementally)
        double yMin = runningYMin;
        double yMax = runningYMax;
        if (yMin == Double.MAX_VALUE) {
            yMin = 0;
            yMax = 1;
        }
        double padding = (yMax - yMin) * 0.08;
        yMin -= padding;
        yMax += padding;

        // header + legend
        g2.setColor(HEADER_TEXT);
        g2.drawString(String.format("Price - full history (events 0 - %d)", xMax), 8, 18);

        g2.setColor(BID_COLOR);
        g2.drawString("best bid", 8, 34);
        g2.setColor(ASK_COLOR);
        g2.drawString("best ask", 80, 34);
        g2.setColor(TRADE_COLOR);
        g2.drawString("last trade", 152, 34);
        g2.setColor(FAIR_COLOR);
        g2.drawString("fair value", 244, 34);

        // gridlines + y labels
        g2.setColor(GRID);
        for (int i = 0; i <= 4; i++) {
            int gy = PAD_TOP + plotH * i / 4;
            g2.drawLine(PAD_LEFT, gy, PAD_LEFT + plotW, gy);
        }
        g2.setColor(AXIS_TEXT);
        FontMetrics fm = g2.getFontMetrics();
        for (int i = 0; i <= 4; i++) {
            double val = yMax - (yMax - yMin) * i / 4;
            int gy = PAD_TOP + plotH * i / 4;
            g2.drawString(String.format("%.2f", val), 4, gy + fm.getAscent() / 2 - 2);
        }

        // x labels
        g2.drawString(String.valueOf(xMin), PAD_LEFT, height - 8);
        String xMaxStr = String.valueOf(xMax);
        g2.drawString(xMaxStr, PAD_LEFT + plotW - fm.stringWidth(xMaxStr), height - 8);

        // clip to plot area
        g2.setClip(PAD_LEFT, PAD_TOP, plotW, plotH);

        drawFairLine(g2, xMin, xMax, yMin, yMax, plotW, plotH);
        drawQuoteLine(g2, quotePoints, true, xMin, xMax, yMin, yMax, plotW, plotH, BID_COLOR);
        drawQuoteLine(g2, quotePoints, false, xMin, xMax, yMin, yMax, plotW, plotH, ASK_COLOR);
        drawTradeSteps(g2, xMin, xMax, yMin, yMax, plotW, plotH);

        g2.setClip(null);
    }

    private int toX(long eventIndex, long xMin, long xMax, int plotW) {
        return PAD_LEFT + (int) ((eventIndex - xMin) * plotW / Math.max(1, xMax - xMin));
    }

    private int toY(double price, double yMin, double yMax, int plotH) {
        return PAD_TOP + (int) ((yMax - price) * plotH / (yMax - yMin));
    }

    private void drawQuoteLine(Graphics2D g2, ArrayDeque<QuotePoint> points, boolean isBid,
                               long xMin, long xMax, double yMin, double yMax,
                               int plotW, int plotH, Color color) {
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1.5f));

        boolean penDown = false;
        int prevX = 0;
        int prevY = 0;
        for (QuotePoint p : points) {
            double value = isBid ? p.bestBid : p.bestAsk;
            int x = toX(p.eventIndex, xMin, xMax, plotW);
            if (Double.isNaN(value)) {
                penDown = false; // gap in the line (e.g. empty side)
                continue;
            }
            int y = toY(value, yMin, yMax, plotH);
            if (penDown) {
                g2.drawLine(prevX, prevY, x, y);
            }
            prevX = x;
            prevY = y;
            penDown = true;
        }
    }

    /** Dashed line for the hidden fair-value process, drawn first so it sits behind the quotes. */
    private void drawFairLine(Graphics2D g2, long xMin, long xMax, double yMin, double yMax,
                              int plotW, int plotH) {
        g2.setColor(FAIR_COLOR);
        g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                10f, new float[]{6f, 4f}, 0f));

        boolean penDown = false;
        int prevX = 0;
        int prevY = 0;
        for (QuotePoint p : quotePoints) {
            int x = toX(p.eventIndex, xMin, xMax, plotW);
            int y = toY(p.fairValue, yMin, yMax, plotH);
            if (penDown) {
                g2.drawLine(prevX, prevY, x, y);
            }
            prevX = x;
            prevY = y;
            penDown = true;
        }
    }

    private void drawTradeSteps(Graphics2D g2, long xMin, long xMax, double yMin, double yMax,
                                int plotW, int plotH) {
        g2.setColor(TRADE_COLOR);
        g2.setStroke(new BasicStroke(2.0f));

        TradePoint prev = null;
        Iterator<TradePoint> it = tradePoints.iterator();
        while (it.hasNext()) {
            TradePoint p = it.next();
            int x = toX(p.eventIndex, xMin, xMax, plotW);
            int y = toY(p.price, yMin, yMax, plotH);

            if (prev != null) {
                // horizontal segment holding the previous trade price, then vertical join
                int prevX = toX(prev.eventIndex, xMin, xMax, plotW);
                int prevY = toY(prev.price, yMin, yMax, plotH);
                g2.drawLine(prevX, prevY, x, prevY);
                g2.drawLine(x, prevY, x, y);
            }
            g2.fillOval(x - 3, y - 3, 6, 6);
            prev = p;
        }
        // hold the last trade price to the right edge
        if (prev != null) {
            int x = toX(prev.eventIndex, xMin, xMax, plotW);
            int y = toY(prev.price, yMin, yMax, plotH);
            g2.drawLine(x, y, PAD_LEFT + plotW, y);
        }
    }
}
