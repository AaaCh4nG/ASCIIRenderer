package top.aaachang.asciirenderer.core;

/**
 * One rendered video frame: a grid of ASCII characters plus one ARGB colour per cell.
 * Instances are immutable and can safely be handed to the Swing event dispatch thread.
 */
public final class AsciiFrame {

    private final int columns;
    private final int rows;
    private final char[] chars;
    private final int[] colors;
    private final float charAspect;

    public AsciiFrame(int columns, int rows, char[] chars, int[] colors) {
        this(columns, rows, chars, colors, AsciiConverter.CHAR_ASPECT);
    }

    public AsciiFrame(int columns, int rows, char[] chars, int[] colors, float charAspect) {
        if (columns <= 0 || rows <= 0) {
            throw new IllegalArgumentException("columns and rows must be positive");
        }
        int cells = columns * rows;
        if (chars == null || colors == null || chars.length != cells || colors.length != cells) {
            throw new IllegalArgumentException("chars/colors must contain exactly " + cells + " entries");
        }
        if (!(charAspect > 0.0f) || Float.isInfinite(charAspect)) {
            throw new IllegalArgumentException("charAspect must be positive and finite");
        }
        this.columns = columns;
        this.rows = rows;
        this.chars = chars;
        this.colors = colors;
        this.charAspect = charAspect;
    }

    public int columns() {
        return columns;
    }

    public int rows() {
        return rows;
    }

    /** Width / height ratio of one character cell used when this frame was rendered. */
    public float charAspect() {
        return charAspect;
    }

    /**
     * Backing character grid in row-major order. Read-only by convention; the painter reads it
     * directly to avoid copying thousands of cells on every repaint.
     */
    public char[] chars() {
        return chars;
    }

    /**
     * Backing ARGB colour grid in row-major order. Read-only by convention.
     */
    public int[] colors() {
        return colors;
    }

    public char charAt(int row, int column) {
        return chars[index(row, column)];
    }

    public int colorAt(int row, int column) {
        return colors[index(row, column)];
    }

    public String line(int row) {
        if (row < 0 || row >= rows) {
            throw new IndexOutOfBoundsException("row " + row + " out of bounds for " + rows + " rows");
        }
        return new String(chars, row * columns, columns);
    }

    /** Newline-separated plain text version of the frame (useful for copying or exporting). */
    public String toPlainText() {
        StringBuilder sb = new StringBuilder((columns + 1) * rows);
        for (int row = 0; row < rows; row++) {
            sb.append(chars, row * columns, columns);
            if (row < rows - 1) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private int index(int row, int column) {
        if (row < 0 || row >= rows || column < 0 || column >= columns) {
            throw new IndexOutOfBoundsException("cell (" + row + ", " + column + ") out of bounds");
        }
        return row * columns + column;
    }
}
