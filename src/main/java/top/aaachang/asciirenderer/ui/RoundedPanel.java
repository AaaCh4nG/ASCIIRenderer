package top.aaachang.asciirenderer.ui;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;

/**
 * Small rounded panel with a flat fill and a 1px outline.
 */
public final class RoundedPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final Color fill;
    private final Color outline;
    private final float arc;

    public RoundedPanel(LayoutManager layout, Color fill, Color outline, float arc) {
        super(layout);
        this.fill = fill;
        this.outline = outline;
        this.arc = arc;
        setOpaque(false);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            RoundRectangle2D shape = new RoundRectangle2D.Float(
                    0.5f, 0.5f, getWidth() - 1.0f, getHeight() - 1.0f, arc, arc);
            g2.setColor(fill);
            g2.fill(shape);
            if (outline != null) {
                g2.setColor(outline);
                g2.setStroke(new BasicStroke(1.0f));
                g2.draw(shape);
            }
        } finally {
            g2.dispose();
        }
        super.paintComponent(g);
    }
}
