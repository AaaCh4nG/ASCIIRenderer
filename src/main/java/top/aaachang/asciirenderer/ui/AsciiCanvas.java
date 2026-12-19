package top.aaachang.asciirenderer.ui;

import top.aaachang.asciirenderer.core.AsciiConverter;
import top.aaachang.asciirenderer.core.AsciiFrame;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Objects;

/**
 * Paints an {@link AsciiFrame} with a real monospace font (true ASCII glyphs, no bitmap tricks)
 * and shows a designed standby / loading placeholder when no video is loaded.
 */
public final class AsciiCanvas extends JComponent {

    private static final long serialVersionUID = 1L;

    private AsciiFrame frame;
    private String banner;

    private String hudLabel = "STANDBY";
    private String placeholderTitle = "拖入视频文件，或点击「打开视频」";
    private String placeholderHint = "支持 MP4 / MOV / AVI / MKV / WebM / FLV / GIF 等格式";

    // Cached font metrics ratios and per-size font, recomputed lazily on the EDT.
    private double advanceRatio;
    private double heightRatio;
    private Font cachedFont;
    private int cachedFontSize = -1;
    private FontMetrics cachedMetrics;

    public AsciiCanvas() {
        setOpaque(false);
        setPreferredSize(new Dimension(920, 620));
        setMinimumSize(new Dimension(360, 260));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setFont(Theme.ui(13, Font.PLAIN));
    }

    public void showFrame(AsciiFrame newFrame) {
        this.frame = Objects.requireNonNull(newFrame, "newFrame");
        this.banner = null;
        repaint();
    }

    public void showPlaceholder(String hud, String title, String hint) {
        this.frame = null;
        this.banner = null;
        this.hudLabel = hud == null ? "" : hud;
        this.placeholderTitle = title == null ? "" : title;
        this.placeholderHint = hint == null ? "" : hint;
        repaint();
    }

    public void setBanner(String newBanner) {
        if (Objects.equals(this.banner, newBanner)) {
            return;
        }
        this.banner = newBanner;
        repaint();
    }

    public AsciiFrame frame() {
        return frame;
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }

        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

            RoundRectangle2D card = new RoundRectangle2D.Float(
                    0.5f, 0.5f, width - 1.0f, height - 1.0f, 18.0f, 18.0f);
            g2.setColor(Theme.CANVAS);
            g2.fill(card);
            g2.setColor(Theme.BORDER);
            g2.setStroke(new BasicStroke(1.0f));
            g2.draw(card);

            Shape previousClip = g2.getClip();
            g2.clip(card);
            try {
                if (frame == null) {
                    paintPlaceholder(g2, width, height);
                } else {
                    paintFrame(g2, frame, width, height);
                    if (banner != null) {
                        paintBanner(g2, width, height, banner);
                    }
                }
            } finally {
                g2.setClip(previousClip);
            }
        } finally {
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------ ASCII painting

    private void paintFrame(Graphics2D g2, AsciiFrame ascii, int width, int height) {
        int cols = ascii.columns();
        int rows = ascii.rows();
        if (cols <= 0 || rows <= 0) {
            return;
        }

        int pad = Math.max(12, Math.min(24, Math.min(width, height) / 28));
        double availableWidth = width - pad * 2.0;
        double availableHeight = height - pad * 2.0;
        if (availableWidth < 20.0 || availableHeight < 20.0) {
            return;
        }

        // Fit the grid without distorting the character cells.
        double cellHeight = Math.min(
                availableHeight / rows,
                (availableWidth / cols) / AsciiConverter.CHAR_ASPECT);
        cellHeight *= 0.96;
        double cellWidth = cellHeight * AsciiConverter.CHAR_ASPECT;
        double gridWidth = cellWidth * cols;
        double gridHeight = cellHeight * rows;
        double originX = (width - gridWidth) / 2.0;
        double originY = (height - gridHeight) / 2.0;

        ensureFontRatios();
        int fontSize = Math.max(4, (int) Math.floor(
                Math.min(cellHeight / heightRatio, cellWidth / advanceRatio) * 0.97));
        Font font = fontForSize(fontSize);
        FontMetrics metrics = cachedMetrics;

        int textHeight = metrics.getAscent() + metrics.getDescent();
        double xInset = Math.max(0.0, (cellWidth - metrics.charWidth('M')) / 2.0);
        double baselineBase = originY + Math.max(0.0, (cellHeight - textHeight) / 2.0) + metrics.getAscent();

        char[] chars = ascii.chars();
        int[] colors = ascii.colors();

        g2.setFont(font);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);

        int lastColor = 0;
        for (int row = 0; row < rows; row++) {
            int y = (int) Math.round(baselineBase + row * cellHeight);
            int rowOffset = row * cols;
            for (int col = 0; col < cols; col++) {
                int index = rowOffset + col;
                char ch = chars[index];
                if (ch == ' ') {
                    continue;
                }
                int color = colors[index];
                if (color != lastColor) {
                    g2.setColor(new Color(color, true));
                    lastColor = color;
                }
                int x = (int) Math.round(originX + col * cellWidth + xInset);
                g2.drawChars(chars, index, 1, x, y);
            }
        }
    }

    private void ensureFontRatios() {
        if (advanceRatio > 0.0 && heightRatio > 0.0) {
            return;
        }
        Font probe = new Font(Theme.monoFamily(), Font.PLAIN, 100);
        FontMetrics probeMetrics = getFontMetrics(probe);
        double advance = probeMetrics.charWidth('M');
        if (advance <= 0.0) {
            // Can happen before the component is displayable; use a safe default.
            advance = 55.0;
        }
        double lineHeight = probeMetrics.getAscent() + probeMetrics.getDescent();
        if (lineHeight <= 0.0) {
            lineHeight = 110.0;
        }
        advanceRatio = advance / 100.0;
        heightRatio = lineHeight / 100.0;
    }

    private Font fontForSize(int size) {
        if (cachedFont == null || cachedFontSize != size) {
            cachedFont = new Font(Theme.monoFamily(), Font.PLAIN, size);
            cachedFontSize = size;
            cachedMetrics = getFontMetrics(cachedFont);
        }
        return cachedFont;
    }

    private void paintBanner(Graphics2D g2, int width, int height, String text) {
        Font font = Theme.ui(13, Font.BOLD);
        g2.setFont(font);
        FontMetrics fm = g2.getFontMetrics();
        int textWidth = fm.stringWidth(text);
        int pillWidth = textWidth + 40;
        int pillHeight = 36;
        float x = (width - pillWidth) / 2.0f;
        float y = height - pillHeight - 26.0f;

        RoundRectangle2D pill = new RoundRectangle2D.Float(x, y, pillWidth, pillHeight, pillHeight, pillHeight);
        g2.setColor(new Color(7, 10, 13, 224));
        g2.fill(pill);
        g2.setColor(Theme.ACCENT);
        g2.setStroke(new BasicStroke(1.2f));
        g2.draw(pill);

        g2.setColor(Theme.TEXT);
        float textY = y + (pillHeight - fm.getHeight()) / 2.0f + fm.getAscent();
        g2.drawString(text, x + (pillWidth - textWidth) / 2.0f, textY);
    }

    // ------------------------------------------------------------------ placeholder

    private void paintPlaceholder(Graphics2D g2, int width, int height) {
        int margin = 18;
        int bracket = 22;

        // Corner brackets give the empty state a "viewfinder" feel.
        g2.setColor(Theme.BORDER_STRONG);
        g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        drawBracket(g2, margin, margin, bracket, 1, 1);
        drawBracket(g2, width - margin, margin, bracket, -1, 1);
        drawBracket(g2, margin, height - margin, bracket, 1, -1);
        drawBracket(g2, width - margin, height - margin, bracket, -1, -1);

        // Top HUD labels.
        g2.setFont(Theme.mono(11, Font.BOLD));
        g2.setColor(Theme.DIM);
        g2.drawString("ASCII://" + hudLabel, margin + 12, margin + 18);
        String topRight = "DROP FILE  /  RENDER LIVE";
        FontMetrics hudMetrics = g2.getFontMetrics();
        g2.drawString(topRight, width - margin - 12 - hudMetrics.stringWidth(topRight), margin + 18);

        // Centered icon, headline and hint.
        int centerX = width / 2;
        int iconSize = 92;
        int iconY = Math.max(margin + 44, height / 2 - 92);
        RoundRectangle2D iconBox = new RoundRectangle2D.Float(
                centerX - iconSize / 2.0f, iconY, iconSize, iconSize, 24.0f, 24.0f);
        g2.setColor(new Color(0x0E151C));
        g2.fill(iconBox);
        g2.setColor(Theme.BORDER_STRONG);
        g2.setStroke(new BasicStroke(1.2f));
        g2.draw(iconBox);

        Color iconColor = "ERROR".equals(hudLabel) ? Theme.DANGER : Theme.ACCENT;
        float cx = centerX;
        float cy = iconY + iconSize / 2.0f;
        Path2D.Float triangle = new Path2D.Float();
        triangle.moveTo(cx - 9.0f, cy - 15.0f);
        triangle.lineTo(cx - 9.0f, cy + 15.0f);
        triangle.lineTo(cx + 16.0f, cy);
        triangle.closePath();
        g2.setColor(iconColor);
        g2.fill(triangle);

        Font titleFont = Theme.ui(Math.max(15, Math.min(21, width / 44)), Font.BOLD);
        g2.setFont(titleFont);
        FontMetrics titleMetrics = g2.getFontMetrics();
        g2.setColor(Theme.TEXT);
        int titleY = iconY + iconSize + 42;
        g2.drawString(placeholderTitle, (width - titleMetrics.stringWidth(placeholderTitle)) / 2, titleY);

        g2.setFont(Theme.ui(13, Font.PLAIN));
        FontMetrics hintMetrics = g2.getFontMetrics();
        g2.setColor(Theme.MUTED);
        g2.drawString(placeholderHint, (width - hintMetrics.stringWidth(placeholderHint)) / 2, titleY + 26);

        // Bottom format strip.
        g2.setFont(Theme.mono(11, Font.PLAIN));
        FontMetrics footMetrics = g2.getFontMetrics();
        g2.setColor(Theme.DIM);
        String foot = "MP4  /  MOV  /  AVI  /  MKV  /  WEBM  /  FLV  /  GIF";
        int footY = height - margin - 16;
        if (footY > titleY + 52) {
            g2.drawString(foot, (width - footMetrics.stringWidth(foot)) / 2, footY);
        }
    }

    private static void drawBracket(Graphics2D g2, int x, int y, int length, int dirX, int dirY) {
        g2.drawLine(x, y, x + dirX * length, y);
        g2.drawLine(x, y, x, y + dirY * length);
    }
}
