package UI;

import Simulation.BookSnapshot;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * DOM-style depth ladder: ask levels above (red), bid levels below (green),
 * volume bars scaled to the largest visible level. Renders only from BookSnapshot.
 */
public class DepthLadderPanel extends JPanel {

    private static final Color BG = new Color(0x14161A);
    private static final Color HEADER_TEXT = new Color(0xE8E8E8);
    private static final Color LEVEL_TEXT = new Color(0xB8BEC4);
    private static final Color ASK_BAR = new Color(0x8C2F2F);
    private static final Color ASK_TEXT = new Color(0xE06C6C);
    private static final Color BID_BAR = new Color(0x255E2C);
    private static final Color BID_TEXT = new Color(0x66BB6A);
    private static final Color SPREAD_BG = new Color(0x1E2228);
    private static final Color SPREAD_TEXT = new Color(0x9AA4AE);
    private static final Color MID_LINE = new Color(0x8A8A8A);

    private static final Font HEADER_FONT = new Font(Font.MONOSPACED, Font.BOLD, 13);
    private static final Font LEVEL_FONT = new Font(Font.MONOSPACED, Font.PLAIN, 13);
    private static final int ROW_HEIGHT = 22;

    private volatile BookSnapshot snapshot;

    public DepthLadderPanel() {
        setBackground(BG);
        setPreferredSize(new Dimension(360, 600));
    }

    /** Called on the EDT only. */
    public void updateSnapshot(BookSnapshot snapshot) {
        this.snapshot = snapshot;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        BookSnapshot s = snapshot;
        int width = getWidth();

        g2.setFont(HEADER_FONT);
        FontMetrics headerFm = g2.getFontMetrics();
        int y = headerFm.getAscent() + 8;

        String header = s == null
                ? "Depth Ladder"
                : String.format("Depth Ladder  |  BBO: %s x %d  /  %s x %d",
                        fmtPrice(s.getBestBid()), s.getBestBidSize(),
                        fmtPrice(s.getBestAsk()), s.getBestAskSize());
        g2.setColor(HEADER_TEXT);
        g2.drawString(header, 8, y);

        // totals row
        if (s != null) {
            g2.setColor(LEVEL_TEXT);
            g2.setFont(LEVEL_FONT);
            g2.drawString(String.format("Total bid: %d   Total ask: %d   Events: %d",
                    s.getTotalBidSize(), s.getTotalAskSize(), s.getEventIndex()), 8, y + ROW_HEIGHT - 4);
        }
        y += ROW_HEIGHT + 8;

        g2.setFont(LEVEL_FONT);
        if (s == null) {
            g2.setColor(LEVEL_TEXT);
            g2.drawString("Waiting for simulation...", 8, y + ROW_HEIGHT);
            return;
        }

        int maxQty = 1;
        for (int q : s.getBidQtys()) maxQty = Math.max(maxQty, q);
        for (int q : s.getAskQtys()) maxQty = Math.max(maxQty, q);

        // asks: snapshot arrays are best-first (ascending). Render top-down so the best ask
        // sits just above the spread line -> iterate from last to first.
        for (int i = s.getAskPrices().length - 1; i >= 0; i--) {
            drawLevelRow(g2, y, s.getAskPrices()[i], s.getAskQtys()[i], maxQty, width, ASK_BAR, ASK_TEXT);
            y += ROW_HEIGHT;
        }

        // spread / mid row
        g2.setColor(SPREAD_BG);
        g2.fillRect(0, y, width, ROW_HEIGHT);
        g2.setColor(SPREAD_TEXT);
        double mid = (s.getBestBid() + s.getBestAsk()) / 2.0;
        double spread = s.getBestAsk() - s.getBestBid();
        g2.drawString(String.format("  spread: %.2f    mid: %.2f    fair: %.2f",
                spread, mid, s.getFairValue()), 8, y + ROW_HEIGHT - 7);
        g2.setColor(MID_LINE);
        g2.drawLine(0, y, width, y);
        g2.drawLine(0, y + ROW_HEIGHT, width, y + ROW_HEIGHT);
        y += ROW_HEIGHT;

        // bids: best-first (descending) -> render top-down in array order.
        for (int i = 0; i < s.getBidPrices().length; i++) {
            drawLevelRow(g2, y, s.getBidPrices()[i], s.getBidQtys()[i], maxQty, width, BID_BAR, BID_TEXT);
            y += ROW_HEIGHT;
        }
    }

    private void drawLevelRow(Graphics2D g2, int y, double price, int qty, int maxQty,
                              int panelWidth, Color barColor, Color textColor) {
        int priceColWidth = 90;
        int qtyColWidth = 80;
        int padding = 10;

        g2.setColor(textColor);
        g2.drawString(fmtPrice(price), padding, y + ROW_HEIGHT - 7);

        int barX = padding + priceColWidth;
        int barMaxWidth = panelWidth - padding * 2 - priceColWidth - qtyColWidth;
        int barWidth = (int) ((double) qty / maxQty * barMaxWidth);
        int barHeight = ROW_HEIGHT - 8;
        g2.setColor(barColor);
        g2.fillRect(barX, y + 4, Math.max(barWidth, qty > 0 ? 2 : 0), barHeight);

        g2.setColor(textColor);
        String qtyStr = String.valueOf(qty);
        int qtyX = panelWidth - padding - g2.getFontMetrics().stringWidth(qtyStr);
        g2.drawString(qtyStr, qtyX, y + ROW_HEIGHT - 7);
    }

    private static String fmtPrice(double price) {
        if (price <= Integer.MIN_VALUE || price >= Integer.MAX_VALUE) {
            return "--";
        }
        return String.format("%.2f", price);
    }
}
