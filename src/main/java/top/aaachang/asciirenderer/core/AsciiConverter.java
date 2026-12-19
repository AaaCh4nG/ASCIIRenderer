package top.aaachang.asciirenderer.core;

import java.awt.image.BufferedImage;
import java.util.Objects;

/**
 * Stateless converter from a decoded {@link BufferedImage} to an {@link AsciiFrame}.
 *
 * <p>Each output cell averages a small grid of source pixels (up to 4x4) so downscaling stays
 * stable, then maps the adjusted luminance to a character ramp. The grid aspect compensates for
 * the fact that monospace glyphs are taller than they are wide ({@link #CHAR_ASPECT}).</p>
 */
public final class AsciiConverter {

    /** Width / height ratio of a typical monospace terminal cell (e.g. 8x16 pixels). */
    public static final float CHAR_ASPECT = 0.5f;

    private static final float LUMA_R = 0.2126f;
    private static final float LUMA_G = 0.7152f;
    private static final float LUMA_B = 0.0722f;

    private static final int MAX_SAMPLES_PER_AXIS = 4;
    private static final int MAX_TEXT_ROWS = 4000;

    private AsciiConverter() {
    }

    /**
     * Number of character rows needed so that the character grid has roughly the same visual
     * aspect ratio as the source image.
     */
    public static int rowsFor(int columns, int imageWidth, int imageHeight) {
        return rowsFor(columns, imageWidth, imageHeight, CHAR_ASPECT);
    }

    /**
     * Number of character rows needed so that the character grid keeps the source image's aspect
     * ratio for the given character cell width/height ratio.
     */
    public static int rowsFor(int columns, int imageWidth, int imageHeight, float charAspect) {
        if (columns <= 0) {
            throw new IllegalArgumentException("columns must be positive");
        }
        if (!(charAspect > 0.0f) || Float.isInfinite(charAspect)) {
            throw new IllegalArgumentException("charAspect must be positive and finite");
        }
        if (imageWidth <= 0 || imageHeight <= 0) {
            return 1;
        }
        long rows = Math.round(columns * ((double) imageHeight / imageWidth) * charAspect);
        if (rows < 1) {
            return 1;
        }
        return (int) Math.min(rows, MAX_TEXT_ROWS);
    }

    public static AsciiFrame convert(BufferedImage image, RenderSettings settings) {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(settings, "settings");

        int srcWidth = image.getWidth();
        int srcHeight = image.getHeight();
        if (srcWidth <= 0 || srcHeight <= 0) {
            throw new IllegalArgumentException("image has no pixels");
        }

        int columns = settings.columns();
        int rows = rowsFor(columns, srcWidth, srcHeight, settings.charAspect());
        char[] ramp = settings.charset().ramp();
        int levels = ramp.length;
        int cells = columns * rows;

        char[] outChars = new char[cells];
        int[] outColors = new int[cells];
        float[] cellR = new float[cells];
        float[] cellG = new float[cells];
        float[] cellB = new float[cells];
        float[] luminanceGrid = new float[cells];

        float brightness = settings.brightness();
        float contrast = settings.contrast();
        float saturation = settings.saturation();
        boolean rotateHue = settings.hue() != 0.0f && settings.hue() != 360.0f;
        float hueCos = 1.0f;
        float hueSin = 0.0f;
        if (rotateHue) {
            double radians = Math.toRadians(settings.hue());
            hueCos = (float) Math.cos(radians);
            hueSin = (float) Math.sin(radians);
        }
        boolean invert = settings.invert();
        Orientation orientation = settings.orientation();
        boolean flipX = orientation.flipX();
        boolean flipY = orientation.flipY();

        for (int row = 0; row < rows; row++) {
            int y0 = (int) ((long) row * srcHeight / rows);
            int y1 = (int) ((long) (row + 1) * srcHeight / rows);
            if (y1 <= y0) {
                y1 = Math.min(srcHeight, y0 + 1);
            }
            int cellHeight = y1 - y0;
            int sampleRows = Math.min(MAX_SAMPLES_PER_AXIS, cellHeight);

            for (int col = 0; col < columns; col++) {
                int x0 = (int) ((long) col * srcWidth / columns);
                int x1 = (int) ((long) (col + 1) * srcWidth / columns);
                if (x1 <= x0) {
                    x1 = Math.min(srcWidth, x0 + 1);
                }
                int cellWidth = x1 - x0;
                int sampleCols = Math.min(MAX_SAMPLES_PER_AXIS, cellWidth);

                int sumR = 0;
                int sumG = 0;
                int sumB = 0;
                int samples = 0;

                for (int sy = 0; sy < sampleRows; sy++) {
                    int py = y0 + (int) (((2L * sy + 1) * cellHeight) / (2L * sampleRows));
                    if (flipY) {
                        py = srcHeight - 1 - py;
                    }
                    for (int sx = 0; sx < sampleCols; sx++) {
                        int px = x0 + (int) (((2L * sx + 1) * cellWidth) / (2L * sampleCols));
                        if (flipX) {
                            px = srcWidth - 1 - px;
                        }
                        int rgb = image.getRGB(px, py);
                        sumR += (rgb >> 16) & 0xFF;
                        sumG += (rgb >> 8) & 0xFF;
                        sumB += rgb & 0xFF;
                        samples++;
                    }
                }

                float scale = 1.0f / (samples * 255.0f);
                float r = (sumR * scale - 0.5f) * contrast + 0.5f + brightness;
                float g = (sumG * scale - 0.5f) * contrast + 0.5f + brightness;
                float b = (sumB * scale - 0.5f) * contrast + 0.5f + brightness;

                if (saturation != 1.0f) {
                    float luma = LUMA_R * r + LUMA_G * g + LUMA_B * b;
                    r = luma + (r - luma) * saturation;
                    g = luma + (g - luma) * saturation;
                    b = luma + (b - luma) * saturation;
                }

                if (rotateHue) {
                    float nr = (0.213f + hueCos * 0.787f - hueSin * 0.213f) * r
                            + (0.715f - hueCos * 0.715f - hueSin * 0.715f) * g
                            + (0.072f - hueCos * 0.072f + hueSin * 0.928f) * b;
                    float ng = (0.213f - hueCos * 0.213f + hueSin * 0.143f) * r
                            + (0.715f + hueCos * 0.285f + hueSin * 0.140f) * g
                            + (0.072f - hueCos * 0.072f - hueSin * 0.283f) * b;
                    float nb = (0.213f - hueCos * 0.213f - hueSin * 0.787f) * r
                            + (0.715f - hueCos * 0.715f + hueSin * 0.715f) * g
                            + (0.072f + hueCos * 0.928f + hueSin * 0.072f) * b;
                    r = nr;
                    g = ng;
                    b = nb;
                }

                if (invert) {
                    r = 1.0f - r;
                    g = 1.0f - g;
                    b = 1.0f - b;
                }

                r = clamp01(r);
                g = clamp01(g);
                b = clamp01(b);

                int index = row * columns + col;
                cellR[index] = r;
                cellG[index] = g;
                cellB[index] = b;
                luminanceGrid[index] = LUMA_R * r + LUMA_G * g + LUMA_B * b;
            }
        }

        float edgeEnhance = settings.edgeEnhance();
        if (edgeEnhance > 0.0f) {
            luminanceGrid = applyEdgeEnhance(luminanceGrid, rows, columns, edgeEnhance);
        }

        float[] diffuse = settings.dither() ? new float[cells] : null;
        Palette palette = settings.palette();
        boolean trueColor = palette.isTrueColor();
        int lowRgb = palette.lowRgb();
        int highRgb = palette.highRgb();

        for (int row = 0; row < rows; row++) {
            int rowOffset = row * columns;
            for (int col = 0; col < columns; col++) {
                int index = rowOffset + col;
                float luminance = luminanceGrid[index];
                int level;
                if (diffuse != null) {
                    float adjusted = clamp01(luminance + diffuse[index]);
                    level = Math.round(adjusted * (levels - 1));
                    if (level < 0) {
                        level = 0;
                    } else if (level >= levels) {
                        level = levels - 1;
                    }
                    if (levels > 1) {
                        float error = adjusted - level / (float) (levels - 1);
                        if (col + 1 < columns) {
                            diffuse[index + 1] += error * (7.0f / 16.0f);
                        }
                        if (row + 1 < rows) {
                            int below = index + columns;
                            if (col > 0) {
                                diffuse[below - 1] += error * (3.0f / 16.0f);
                            }
                            diffuse[below] += error * (5.0f / 16.0f);
                            if (col + 1 < columns) {
                                diffuse[below + 1] += error * (1.0f / 16.0f);
                            }
                        }
                    }
                } else {
                    level = Math.round(luminance * (levels - 1));
                    if (level < 0) {
                        level = 0;
                    } else if (level >= levels) {
                        level = levels - 1;
                    }
                }

                outChars[index] = ramp[level];
                outColors[index] = trueColor
                        ? boostedArgb(cellR[index], cellG[index], cellB[index])
                        : lerpRgb(lowRgb, highRgb, luminance);
            }
        }

        return new AsciiFrame(columns, rows, outChars, outColors, settings.charAspect());
    }

    /**
     * Blends each cell's luminance with its Sobel edge magnitude. Flat areas fade towards black
     * (spaces) so strong outlines stand out like line art.
     */
    private static float[] applyEdgeEnhance(float[] luminance, int rows, int columns, float weight) {
        float[] result = new float[luminance.length];
        float keep = 1.0f - weight;
        for (int row = 0; row < rows; row++) {
            int r0 = Math.max(0, row - 1);
            int r2 = Math.min(rows - 1, row + 1);
            int rowOffset = row * columns;
            int top = r0 * columns;
            int bottom = r2 * columns;
            for (int col = 0; col < columns; col++) {
                int c0 = Math.max(0, col - 1);
                int c2 = Math.min(columns - 1, col + 1);
                float tl = luminance[top + c0];
                float tc = luminance[top + col];
                float tr = luminance[top + c2];
                float ml = luminance[rowOffset + c0];
                float mr = luminance[rowOffset + c2];
                float bl = luminance[bottom + c0];
                float bc = luminance[bottom + col];
                float br = luminance[bottom + c2];
                float gx = -tl - 2.0f * ml - bl + tr + 2.0f * mr + br;
                float gy = -tl - 2.0f * tc - tr + bl + 2.0f * bc + br;
                float magnitude = clamp01((float) Math.sqrt(gx * gx + gy * gy) * 0.25f);
                int index = rowOffset + col;
                result[index] = clamp01(luminance[index] * keep + magnitude * weight);
            }
        }
        return result;
    }

    private static float clamp01(float value) {
        if (value <= 0.0f) {
            return 0.0f;
        }
        if (value >= 1.0f) {
            return 1.0f;
        }
        return value;
    }

    /**
     * Keeps the original hue while lifting dark colours so coloured glyphs remain readable on
     * the dark canvas. Pure white stays white; very dark noise is only boosted mildly.
     */
    private static int boostedArgb(float r, float g, float b) {
        float max = Math.max(r, Math.max(g, b));
        if (max > 0.001f) {
            float target = Math.min(1.0f, 0.35f + 0.75f * max);
            float gain = Math.min(2.5f, target / max);
            r = clamp01(r * gain);
            g = clamp01(g * gain);
            b = clamp01(b * gain);
        }
        return 0xFF000000
                | (Math.round(r * 255.0f) << 16)
                | (Math.round(g * 255.0f) << 8)
                | Math.round(b * 255.0f);
    }

    private static int lerpRgb(int lowRgb, int highRgb, float t) {
        int r0 = (lowRgb >> 16) & 0xFF;
        int g0 = (lowRgb >> 8) & 0xFF;
        int b0 = lowRgb & 0xFF;
        int r1 = (highRgb >> 16) & 0xFF;
        int g1 = (highRgb >> 8) & 0xFF;
        int b1 = highRgb & 0xFF;

        int r = Math.round(r0 + (r1 - r0) * t);
        int g = Math.round(g0 + (g1 - g0) * t);
        int b = Math.round(b0 + (b1 - b0) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
