package top.aaachang.asciirenderer.core;

/**
 * Colour treatment applied on top of the ASCII glyphs.
 * Non-true-colour palettes interpolate a low/high RGB pair by cell luminance.
 */
public enum Palette {
    TRUE_COLOR("原色 · Full Color", 0x000000, 0xFFFFFF),
    PHOSPHOR("荧光绿 · Matrix", 0x104A25, 0xA8FF64),
    AMBER("琥珀 · Amber", 0x5A2E00, 0xFFC65C),
    MONO("黑白 · Mono", 0x7F8B9B, 0xF7FAFD);

    private final String label;
    private final int lowRgb;
    private final int highRgb;

    Palette(String label, int lowRgb, int highRgb) {
        this.label = label;
        this.lowRgb = lowRgb;
        this.highRgb = highRgb;
    }

    public boolean isTrueColor() {
        return this == TRUE_COLOR;
    }

    public int lowRgb() {
        return lowRgb;
    }

    public int highRgb() {
        return highRgb;
    }

    @Override
    public String toString() {
        return label;
    }
}
