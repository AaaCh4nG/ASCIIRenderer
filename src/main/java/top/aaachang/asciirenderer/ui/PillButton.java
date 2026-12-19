package top.aaachang.asciirenderer.ui;

import javax.swing.JButton;
import javax.swing.border.EmptyBorder;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;

/**
 * Flat pill-shaped button with custom painting so it blends into the dark theme.
 */
public final class PillButton extends JButton {

    private static final long serialVersionUID = 1L;

    private final Color base;
    private final Color hover;
    private final Color pressed;

    public PillButton(String text, Color base, Color hover, Color pressed, Color ink) {
        super(text);
        this.base = base;
        this.hover = hover;
        this.pressed = pressed;

        setForeground(ink);
        setFont(Theme.ui(13, Font.BOLD));
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setFocusable(false);
        setOpaque(false);
        setRolloverEnabled(true);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setBorder(new EmptyBorder(9, 20, 9, 20));

        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                repaint();
            }
        });
        getModel().addChangeListener(e -> repaint());
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill;
            if (!isEnabled()) {
                fill = mix(base, Theme.BG, 0.56f);
            } else if (getModel().isPressed()) {
                fill = pressed;
            } else if (getModel().isRollover()) {
                fill = hover;
            } else {
                fill = base;
            }
            float arc = getHeight();
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Float(0f, 0f, getWidth(), getHeight(), arc, arc));
        } finally {
            g2.dispose();
        }
        super.paintComponent(g);
    }

    private static Color mix(Color a, Color b, float amountOfB) {
        float t = Math.max(0f, Math.min(1f, amountOfB));
        int r = Math.round(a.getRed() + (b.getRed() - a.getRed()) * t);
        int g = Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t);
        int bl = Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t);
        return new Color(r, g, bl);
    }
}
