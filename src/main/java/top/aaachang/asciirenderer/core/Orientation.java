package top.aaachang.asciirenderer.core;

/**
 * Geometric transform applied to the source picture before sampling.
 */
public enum Orientation {
    NORMAL("正常", false, false),
    MIRROR_HORIZONTAL("水平镜像", true, false),
    FLIP_VERTICAL("垂直翻转", false, true),
    ROTATE_180("旋转 180°", true, true);

    private final String label;
    private final boolean flipX;
    private final boolean flipY;

    Orientation(String label, boolean flipX, boolean flipY) {
        this.label = label;
        this.flipX = flipX;
        this.flipY = flipY;
    }

    public boolean flipX() {
        return flipX;
    }

    public boolean flipY() {
        return flipY;
    }

    @Override
    public String toString() {
        return label;
    }
}
