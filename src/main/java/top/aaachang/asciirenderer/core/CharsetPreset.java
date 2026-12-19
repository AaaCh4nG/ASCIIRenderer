package top.aaachang.asciirenderer.core;

/**
 * Character ramps ordered from darkest (space) to brightest.
 * Every ramp contains only printable 7-bit ASCII characters.
 */
public enum CharsetPreset {
    CLASSIC("Classic", " .:-=+*#%@"),
    EXTENDED("Extended", " .'`^\",:;Il!i><~+_-?][}{1)(|\\/tfjrxnuvczXYUJCLQ0OZmwqpdbkhao*#MW&8%B@$"),
    MINIMAL("Minimal", " .oO@"),
    BINARY("Binary", " .#");

    private final String title;
    private final char[] ramp;

    CharsetPreset(String title, String ramp) {
        this.title = title;
        this.ramp = ramp.toCharArray();
    }

    /** A fresh copy of the ramp, dark to bright. */
    public char[] ramp() {
        return ramp.clone();
    }

    public int levels() {
        return ramp.length;
    }

    public String displayName() {
        return title + " · " + ramp.length + " 级";
    }

    @Override
    public String toString() {
        return displayName();
    }
}
