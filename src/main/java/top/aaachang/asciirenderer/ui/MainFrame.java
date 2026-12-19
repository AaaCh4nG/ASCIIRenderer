package top.aaachang.asciirenderer.ui;

import top.aaachang.asciirenderer.core.AsciiFrame;
import top.aaachang.asciirenderer.core.CharsetPreset;
import top.aaachang.asciirenderer.core.Palette;
import top.aaachang.asciirenderer.core.PlayerEngine;
import top.aaachang.asciirenderer.core.RenderSettings;
import top.aaachang.asciirenderer.core.VideoInfo;

import javax.swing.AbstractAction;
import javax.swing.ActionMap;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.InputMap;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Main Swing window: header, ASCII stage, render-settings sidebar and transport bar.
 */
public final class MainFrame extends JFrame implements PlayerEngine.Listener {

    private static final long serialVersionUID = 1L;

    private static final String BANNER_ENDED = "END OF STREAM  ·  按「重播」再次播放";

    private final PlayerEngine engine;
    private final AsciiCanvas canvas;
    private final Timer applyTimer;

    private long activeGeneration = -1L;
    private VideoInfo currentInfo;
    private long durationUs;
    private long lastPositionUs;
    private PlayerEngine.State uiState = PlayerEngine.State.EMPTY;
    private boolean syncingUi;
    private boolean disposed;
    private File lastDirectory;

    // Header
    private ElidedLabel fileNameLabel;
    private JLabel metaLabel;
    private PillButton openButton;

    // Transport
    private PillButton playButton;
    private PillButton stopButton;
    private JLabel currentTimeLabel;
    private JLabel totalTimeLabel;
    private JSlider timeSlider;
    private JCheckBox loopCheck;

    // Sidebar
    private JSlider columnsSlider;
    private JSlider brightnessSlider;
    private JSlider contrastSlider;
    private JLabel columnsValueLabel;
    private JLabel brightnessValueLabel;
    private JLabel contrastValueLabel;
    private JComboBox<CharsetPreset> charsetCombo;
    private JComboBox<Palette> paletteCombo;
    private JCheckBox invertCheck;

    // Latest-frame coalescing between the decode thread and the EDT.
    private final AtomicReference<FrameUpdate> pendingFrame = new AtomicReference<>();
    private final AtomicBoolean frameDrainScheduled = new AtomicBoolean(false);

    private record FrameUpdate(long generation, AsciiFrame frame, long positionMicros) {
    }

    public MainFrame() {
        super("ASCIIRenderer");
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1080, 740));

        java.awt.Rectangle usable = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        int initialWidth = Math.min(1380, Math.max(1080, usable.width - 80));
        int initialHeight = Math.min(880, Math.max(740, usable.height - 80));
        setSize(initialWidth, initialHeight);
        setLocationRelativeTo(null);
        setIconImage(createAppIcon());
        getContentPane().setBackground(Theme.BG);

        engine = new PlayerEngine(this);
        canvas = new AsciiCanvas();
        applyTimer = new Timer(45, e -> applySettingsFromControls());
        applyTimer.setRepeats(false);

        setContentPane(buildRoot());
        bindKeys();
        installDragAndDrop();

        canvas.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) {
                    return;
                }
                if (canvas.frame() == null) {
                    if (uiState != PlayerEngine.State.OPENING) {
                        chooseVideoFile();
                    }
                } else {
                    togglePlay();
                }
            }
        });

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                disposed = true;
                pendingFrame.set(null);
                shutdownEngineAsync();
            }

            @Override
            public void windowClosed(WindowEvent e) {
                disposed = true;
                shutdownEngineAsync();
            }
        });

        updatePlayButtonText(PlayerEngine.State.EMPTY);
        refreshTransportEnabled();
    }

    // ------------------------------------------------------------------ layout

    private JComponent buildRoot() {
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.add(buildHeader(), BorderLayout.NORTH);
        root.add(buildStage(), BorderLayout.CENTER);
        root.add(buildTransport(), BorderLayout.SOUTH);
        return root;
    }

    private JComponent buildHeader() {
        JPanel header = new JPanel(new BorderLayout(20, 0));
        header.setBackground(Theme.HEADER);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(13, 22, 13, 22)));

        JPanel brand = new JPanel();
        brand.setOpaque(false);
        brand.setLayout(new BoxLayout(brand, BoxLayout.Y_AXIS));

        JLabel logo = new JLabel("<html><font color='#C9F56A'>ASCII</font>"
                + "<font color='#44515E'>//</font>"
                + "<font color='#EAF0F5'>RENDERER</font></html>");
        logo.setFont(Theme.mono(21, Font.BOLD));
        logo.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel tagline = new JLabel("VIDEO  /  CHARACTER STREAM");
        tagline.setFont(Theme.mono(10, Font.PLAIN));
        tagline.setForeground(Theme.DIM);
        tagline.setAlignmentX(Component.LEFT_ALIGNMENT);

        brand.add(logo);
        brand.add(Box.createVerticalStrut(1));
        brand.add(tagline);

        JPanel fileBox = new JPanel();
        fileBox.setOpaque(false);
        fileBox.setLayout(new BoxLayout(fileBox, BoxLayout.Y_AXIS));
        fileBox.setBorder(BorderFactory.createEmptyBorder(0, 22, 0, 22));

        fileNameLabel = new ElidedLabel("未选择视频");
        fileNameLabel.setFont(Theme.ui(15, Font.BOLD));
        fileNameLabel.setForeground(Theme.TEXT);
        fileNameLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        metaLabel = new JLabel("拖入文件，或从磁盘打开一个视频");
        metaLabel.setFont(Theme.ui(12, Font.PLAIN));
        metaLabel.setForeground(Theme.MUTED);
        metaLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        fileBox.add(Box.createVerticalGlue());
        fileBox.add(fileNameLabel);
        fileBox.add(Box.createVerticalStrut(3));
        fileBox.add(metaLabel);
        fileBox.add(Box.createVerticalGlue());

        openButton = new PillButton("打开视频", Theme.ACCENT, Theme.ACCENT_HOVER,
                Theme.ACCENT_PRESSED, Theme.ACCENT_INK);
        openButton.setPreferredSize(new Dimension(118, 38));
        openButton.setToolTipText("打开视频文件 (Ctrl+O)");
        openButton.addActionListener(e -> chooseVideoFile());

        JPanel right = new JPanel(new GridBagLayout());
        right.setOpaque(false);
        right.add(openButton);

        header.add(brand, BorderLayout.WEST);
        header.add(fileBox, BorderLayout.CENTER);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JComponent buildStage() {
        JPanel stage = new JPanel(new BorderLayout(16, 0));
        stage.setBackground(Theme.BG);
        stage.setBorder(BorderFactory.createEmptyBorder(16, 16, 14, 16));
        stage.add(canvas, BorderLayout.CENTER);
        stage.add(buildSidebar(), BorderLayout.EAST);
        return stage;
    }

    private JComponent buildSidebar() {
        RoundedPanel side = new RoundedPanel(null, Theme.SIDEBAR, Theme.BORDER, 18f);
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        side.setPreferredSize(new Dimension(282, 560));

        side.add(sectionLabel("01", "画面渲染"));
        side.add(Box.createVerticalStrut(4));

        columnsValueLabel = valueLabel();
        columnsValueLabel.setText(RenderSettings.DEFAULT_COLUMNS + " 列");
        side.add(controlHeader("字符列数", columnsValueLabel));
        columnsSlider = styledSlider(RenderSettings.MIN_COLUMNS, RenderSettings.MAX_COLUMNS,
                RenderSettings.DEFAULT_COLUMNS);
        columnsSlider.setToolTipText("每行显示的 ASCII 字符数量 (↑ / ↓)");
        columnsSlider.addChangeListener(e -> {
            columnsValueLabel.setText(columnsSlider.getValue() + " 列");
            scheduleApply();
        });
        side.add(columnsSlider);
        side.add(Box.createVerticalStrut(10));

        side.add(fieldLabel("字符集 / CHARSET"));
        side.add(Box.createVerticalStrut(5));
        charsetCombo = new JComboBox<>(CharsetPreset.values());
        charsetCombo.setSelectedItem(CharsetPreset.CLASSIC);
        styleCombo(charsetCombo);
        charsetCombo.setToolTipText("亮度到 ASCII 字符的映射表");
        charsetCombo.addActionListener(e -> scheduleApply());
        side.add(charsetCombo);
        side.add(Box.createVerticalStrut(10));

        side.add(fieldLabel("配色 / PALETTE"));
        side.add(Box.createVerticalStrut(5));
        paletteCombo = new JComboBox<>(Palette.values());
        paletteCombo.setSelectedItem(Palette.TRUE_COLOR);
        styleCombo(paletteCombo);
        paletteCombo.setToolTipText("ASCII 字符的着色方案");
        paletteCombo.addActionListener(e -> scheduleApply());
        side.add(paletteCombo);
        side.add(Box.createVerticalStrut(10));

        brightnessValueLabel = valueLabel();
        brightnessValueLabel.setText("0");
        side.add(controlHeader("亮度", brightnessValueLabel));
        brightnessSlider = styledSlider(-50, 50, 0);
        brightnessSlider.setToolTipText("调整画面整体明暗");
        brightnessSlider.addChangeListener(e -> {
            int value = brightnessSlider.getValue();
            brightnessValueLabel.setText((value > 0 ? "+" : "") + value);
            scheduleApply();
        });
        side.add(brightnessSlider);
        side.add(Box.createVerticalStrut(8));

        contrastValueLabel = valueLabel();
        contrastValueLabel.setText("100%");
        side.add(controlHeader("对比度", contrastValueLabel));
        contrastSlider = styledSlider(50, 200, 100);
        contrastSlider.setToolTipText("调整明暗反差，越高字符层次越分明");
        contrastSlider.addChangeListener(e -> {
            contrastValueLabel.setText(contrastSlider.getValue() + "%");
            scheduleApply();
        });
        side.add(contrastSlider);
        side.add(Box.createVerticalStrut(10));

        invertCheck = styledCheckBox("反相显示  Invert");
        invertCheck.setToolTipText("把明暗对调：亮处留白，暗处用密字符 (I)");
        invertCheck.addActionListener(e -> scheduleApply());
        side.add(invertCheck);

        side.add(Box.createVerticalGlue());

        RoundedPanel tips = new RoundedPanel(null, Theme.TIP_BG, Theme.BORDER, 12f);
        tips.setLayout(new BoxLayout(tips, BoxLayout.Y_AXIS));
        tips.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        tips.setAlignmentX(Component.LEFT_ALIGNMENT);
        tips.setPreferredSize(new Dimension(230, 136));
        tips.setMaximumSize(new Dimension(Integer.MAX_VALUE, 146));

        JLabel tipsLabel = new JLabel("<html>"
                + "<font color='#8492A0'><b>快捷键 / SHORTCUTS</b></font><br><br>"
                + "<font color='#C9F56A'><b>SPACE</b></font>　播放 / 暂停<br>"
                + "<font color='#C9F56A'><b>← →</b></font>　后退 / 前进 5 秒<br>"
                + "<font color='#C9F56A'><b>↑ ↓</b></font>　调整字符列数<br>"
                + "<font color='#C9F56A'><b>O</b></font> 打开　"
                + "<font color='#C9F56A'><b>S</b></font> 停止　"
                + "<font color='#C9F56A'><b>L</b></font> 循环　"
                + "<font color='#C9F56A'><b>I</b></font> 反相"
                + "</html>");
        tipsLabel.setFont(Theme.ui(12, Font.PLAIN));
        tipsLabel.setForeground(Theme.TEXT_SOFT);
        tipsLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        tips.add(tipsLabel);

        side.add(tips);
        return side;
    }

    private JComponent buildTransport() {
        JPanel south = new JPanel(new BorderLayout());
        south.setBackground(Theme.HEADER);
        south.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(13, 22, 13, 22)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setOpaque(false);

        playButton = new PillButton(">  播放", Theme.ACCENT, Theme.ACCENT_HOVER,
                Theme.ACCENT_PRESSED, Theme.ACCENT_INK);
        playButton.setPreferredSize(new Dimension(118, 38));
        playButton.setToolTipText("播放 / 暂停 (Space)");
        playButton.addActionListener(e -> togglePlay());

        stopButton = new PillButton("停止", Theme.PANEL_ALT, Theme.BORDER_STRONG,
                new Color(0x33424F), Theme.TEXT);
        stopButton.setPreferredSize(new Dimension(76, 38));
        stopButton.setToolTipText("停止并回到开头 (S)");
        stopButton.addActionListener(e -> requestStop());

        left.add(playButton);
        left.add(Box.createHorizontalStrut(8));
        left.add(stopButton);
        left.add(Box.createHorizontalStrut(16));

        currentTimeLabel = new JLabel("00:00");
        currentTimeLabel.setFont(Theme.mono(14, Font.BOLD));
        currentTimeLabel.setForeground(Theme.TEXT);
        currentTimeLabel.setPreferredSize(new Dimension(48, 22));

        JLabel slash = new JLabel("/");
        slash.setFont(Theme.mono(12, Font.PLAIN));
        slash.setForeground(Theme.DIM);
        slash.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));

        totalTimeLabel = new JLabel("00:00");
        totalTimeLabel.setFont(Theme.mono(12, Font.PLAIN));
        totalTimeLabel.setForeground(Theme.MUTED);
        totalTimeLabel.setPreferredSize(new Dimension(48, 22));

        left.add(currentTimeLabel);
        left.add(slash);
        left.add(totalTimeLabel);

        timeSlider = new JSlider(0, 1000, 0);
        timeSlider.setOpaque(false);
        timeSlider.setFocusable(false);
        timeSlider.setForeground(Theme.ACCENT);
        timeSlider.setEnabled(false);
        timeSlider.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        timeSlider.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        timeSlider.setPreferredSize(new Dimension(420, 36));
        timeSlider.addChangeListener(e -> {
            if (syncingUi || currentInfo == null || durationUs <= 0L) {
                return;
            }
            int value = timeSlider.getValue();
            long previewUs = Math.round(durationUs * (value / 1000.0));
            currentTimeLabel.setText(formatTime(previewUs));
            if (!timeSlider.getValueIsAdjusting()) {
                lastPositionUs = previewUs;
                engine.seekToMicros(previewUs);
            }
        });

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        right.setOpaque(false);
        right.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0));
        loopCheck = styledCheckBox("循环播放  Loop");
        loopCheck.setToolTipText("循环播放 (L)");
        loopCheck.addActionListener(e -> engine.setLoop(loopCheck.isSelected()));
        right.add(loopCheck);

        south.add(left, BorderLayout.WEST);
        south.add(timeSlider, BorderLayout.CENTER);
        south.add(right, BorderLayout.EAST);
        return south;
    }

    private static JLabel sectionLabel(String index, String title) {
        JLabel label = new JLabel("<html><font color='#C9F56A'><b>" + index + "</b></font>&nbsp;&nbsp;"
                + "<font color='#8C99A8'><b>" + title + "</b></font></html>");
        label.setFont(Theme.ui(12, Font.BOLD));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(0, 1, 0, 0));
        label.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        return label;
    }

    private static JLabel fieldLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(Theme.ui(12, Font.PLAIN));
        label.setForeground(Theme.TEXT_SOFT);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JLabel valueLabel() {
        JLabel label = new JLabel();
        label.setFont(Theme.mono(11, Font.BOLD));
        label.setForeground(Theme.ACCENT);
        return label;
    }

    private static JPanel controlHeader(String title, JLabel value) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setPreferredSize(new Dimension(220, 22));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        row.add(fieldLabel(title), BorderLayout.WEST);
        row.add(value, BorderLayout.EAST);
        return row;
    }

    private static JSlider styledSlider(int min, int max, int value) {
        JSlider slider = new JSlider(min, max, value);
        slider.setOpaque(false);
        slider.setFocusable(false);
        slider.setForeground(Theme.ACCENT);
        slider.setAlignmentX(Component.LEFT_ALIGNMENT);
        slider.setPreferredSize(new Dimension(220, 30));
        slider.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        slider.setBorder(BorderFactory.createEmptyBorder(4, 0, 2, 0));
        slider.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return slider;
    }

    private static <T> void styleCombo(JComboBox<T> combo) {
        combo.setFont(Theme.ui(12, Font.PLAIN));
        combo.setForeground(Theme.TEXT);
        combo.setBackground(Theme.PANEL_ALT);
        combo.setFocusable(false);
        combo.setMaximumRowCount(6);
        combo.setAlignmentX(Component.LEFT_ALIGNMENT);
        combo.setPreferredSize(new Dimension(220, 32));
        combo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        combo.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    private static JCheckBox styledCheckBox(String text) {
        JCheckBox box = new JCheckBox(text);
        box.setOpaque(false);
        box.setFocusable(false);
        box.setFont(Theme.ui(12, Font.PLAIN));
        box.setForeground(Theme.TEXT_SOFT);
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
        box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return box;
    }

    // ------------------------------------------------------------------ settings

    private void scheduleApply() {
        applyTimer.restart();
    }

    private void applySettingsFromControls() {
        if (disposed) {
            return;
        }
        CharsetPreset charset = charsetCombo.getSelectedItem() instanceof CharsetPreset preset
                ? preset : CharsetPreset.CLASSIC;
        Palette palette = paletteCombo.getSelectedItem() instanceof Palette selected
                ? selected : Palette.TRUE_COLOR;
        RenderSettings settings = new RenderSettings(
                columnsSlider.getValue(),
                charset,
                palette,
                brightnessSlider.getValue() / 100.0f,
                contrastSlider.getValue() / 100.0f,
                invertCheck.isSelected());
        engine.setSettings(settings);
    }

    // ------------------------------------------------------------------ actions & keys

    private void togglePlay() {
        if (currentInfo == null
                || uiState == PlayerEngine.State.OPENING
                || uiState == PlayerEngine.State.ERROR) {
            return;
        }
        engine.togglePlay();
    }

    private void requestStop() {
        if (currentInfo == null
                || uiState == PlayerEngine.State.OPENING
                || uiState == PlayerEngine.State.ERROR) {
            return;
        }
        engine.stop();
    }

    private void seekBy(long deltaMicros) {
        if (currentInfo == null || durationUs <= 0L
                || uiState == PlayerEngine.State.OPENING
                || uiState == PlayerEngine.State.ERROR) {
            return;
        }
        long target = Math.max(0L, Math.min(durationUs - 1L, lastPositionUs + deltaMicros));
        lastPositionUs = target;
        updateTimeline(target);
        engine.seekToMicros(target);
    }

    private void nudgeColumns(int delta) {
        int next = Math.max(RenderSettings.MIN_COLUMNS,
                Math.min(RenderSettings.MAX_COLUMNS, columnsSlider.getValue() + delta));
        columnsSlider.setValue(next);
    }

    private void toggleLoop() {
        boolean next = !loopCheck.isSelected();
        loopCheck.setSelected(next);
        engine.setLoop(next);
    }

    private void toggleInvert() {
        invertCheck.setSelected(!invertCheck.isSelected());
        scheduleApply();
    }

    private void bindKeys() {
        JRootPane root = getRootPane();
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();
        int menuMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();

        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "togglePlay", this::togglePlay);
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "seekBack",
                () -> seekBy(-5_000_000L));
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "seekForward",
                () -> seekBy(5_000_000L));
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "moreColumns",
                () -> nudgeColumns(4));
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "fewerColumns",
                () -> nudgeColumns(-4));
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_O, menuMask), "openFile",
                this::chooseVideoFile);
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_S, 0), "stopPlayback",
                this::requestStop);
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_L, 0), "toggleLoop",
                this::toggleLoop);
        bind(inputMap, actionMap, KeyStroke.getKeyStroke(KeyEvent.VK_I, 0), "toggleInvert",
                this::toggleInvert);
    }

    private static void bind(InputMap inputMap, ActionMap actionMap, KeyStroke stroke, String name, Runnable action) {
        inputMap.put(stroke, name);
        actionMap.put(name, new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    // ------------------------------------------------------------------ file input

    private void chooseVideoFile() {
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle("选择要渲染的视频文件");
        chooser.setAcceptAllFileFilterUsed(true);
        chooser.setFileFilter(new FileNameExtensionFilter(
                "视频文件 (MP4, MOV, AVI, MKV, WebM, FLV, GIF ...)",
                "mp4", "mov", "m4v", "avi", "mkv", "webm", "flv", "wmv", "mpg", "mpeg", "ts", "gif"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null) {
                lastDirectory = selected.getParentFile();
                openVideo(selected.toPath());
            }
        }
    }

    public void openVideo(Path path) {
        if (path == null) {
            return;
        }
        Path absolute = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(absolute)) {
            JOptionPane.showMessageDialog(this, "找不到视频文件：\n" + absolute,
                    "ASCIIRenderer", JOptionPane.WARNING_MESSAGE);
            return;
        }

        pendingFrame.set(null);
        currentInfo = null;
        durationUs = 0L;
        lastPositionUs = 0L;
        uiState = PlayerEngine.State.OPENING;
        activeGeneration = engine.open(absolute);

        String name = fileNameOf(absolute);
        syncingUi = true;
        try {
            timeSlider.setValue(0);
        } finally {
            syncingUi = false;
        }
        currentTimeLabel.setText("00:00");
        totalTimeLabel.setText("00:00");
        fileNameLabel.setText(name);
        fileNameLabel.setToolTipText(absolute.toString());
        metaLabel.setText("正在解析视频流，请稍候…");
        setTitle(name + " — ASCIIRenderer");
        canvas.showPlaceholder("OPENING", "正在打开视频…", name);
        updatePlayButtonText(PlayerEngine.State.OPENING);
        refreshTransportEnabled();
    }

    private void installDragAndDrop() {
        setTransferHandler(createFileDropHandler());
        getRootPane().setTransferHandler(createFileDropHandler());
        canvas.setTransferHandler(createFileDropHandler());
    }

    private TransferHandler createFileDropHandler() {
        return new TransferHandler() {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean canImport(TransferSupport support) {
                return support != null && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override
            public boolean importData(TransferSupport support) {
                if (!canImport(support)) {
                    return false;
                }
                try {
                    Object data = support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (data instanceof List<?> files) {
                        for (Object item : files) {
                            if (item instanceof File file && file.isFile()) {
                                openVideo(file.toPath());
                                return true;
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Not a usable file drop.
                }
                return false;
            }
        };
    }

    // ------------------------------------------------------------------ engine callbacks

    @Override
    public void onVideoLoaded(long generation, VideoInfo info) {
        SwingUtilities.invokeLater(() -> handleVideoLoaded(generation, info));
    }

    @Override
    public void onFrame(long generation, AsciiFrame frame, long positionMicros) {
        pendingFrame.set(new FrameUpdate(generation, frame, positionMicros));
        if (frameDrainScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(this::drainPendingFrames);
        }
    }

    @Override
    public void onStateChanged(long generation, PlayerEngine.State state) {
        SwingUtilities.invokeLater(() -> handleStateChanged(generation, state));
    }

    @Override
    public void onError(long generation, String message) {
        SwingUtilities.invokeLater(() -> handleError(generation, message));
    }

    private void drainPendingFrames() {
        FrameUpdate update = pendingFrame.getAndSet(null);
        if (update != null && !disposed) {
            handleFrame(update.generation(), update.frame(), update.positionMicros());
        }
        frameDrainScheduled.set(false);
        if (pendingFrame.get() != null && frameDrainScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(this::drainPendingFrames);
        }
    }

    private void handleVideoLoaded(long generation, VideoInfo info) {
        if (disposed || generation != activeGeneration) {
            return;
        }
        currentInfo = info;
        durationUs = info.durationMicros();
        lastPositionUs = 0L;
        uiState = PlayerEngine.State.PAUSED;

        fileNameLabel.setText(info.fileName());
        fileNameLabel.setToolTipText(info.path().toString());
        metaLabel.setText(formatMeta(info));
        totalTimeLabel.setText(formatTime(durationUs));
        currentTimeLabel.setText("00:00");
        syncingUi = true;
        try {
            timeSlider.setValue(0);
        } finally {
            syncingUi = false;
        }
        setTitle(info.fileName() + " — ASCIIRenderer");
        updatePlayButtonText(uiState);
        refreshTransportEnabled();

        // Start playback automatically once a file has been opened successfully.
        engine.play();
    }

    private void handleFrame(long generation, AsciiFrame frame, long positionMicros) {
        if (disposed || generation != activeGeneration || currentInfo == null) {
            // Ignore stale coalesced frames, e.g. one that lands after an ERROR reset.
            return;
        }
        canvas.showFrame(frame);
        // A coalesced last frame can occasionally land just after the ENDED event; keep the
        // replay banner visible in that case.
        if (uiState == PlayerEngine.State.ENDED) {
            canvas.setBanner(BANNER_ENDED);
        }
        lastPositionUs = positionMicros;
        if (durationUs <= 0L) {
            currentTimeLabel.setText(formatTime(positionMicros));
        } else {
            updateTimeline(positionMicros);
        }
    }

    private void handleStateChanged(long generation, PlayerEngine.State state) {
        if (disposed || generation != activeGeneration) {
            return;
        }
        uiState = state;
        switch (state) {
            case PLAYING, PAUSED -> canvas.setBanner(null);
            case ENDED -> {
                canvas.setBanner(BANNER_ENDED);
                if (durationUs > 0L) {
                    lastPositionUs = durationUs;
                    updateTimeline(durationUs);
                }
            }
            case ERROR -> {
                currentInfo = null;
                durationUs = 0L;
                canvas.showPlaceholder("ERROR", "无法播放视频", "请确认文件可以正常播放，或尝试其他格式");
            }
            default -> {
                // OPENING / EMPTY / CLOSED do not change the canvas content.
            }
        }
        updatePlayButtonText(state);
        refreshTransportEnabled();
    }

    /** Tears the decode engine down off the EDT so FFmpeg shutdown can never freeze the UI. */
    private void shutdownEngineAsync() {
        Thread closer = new Thread(engine::close, "ascii-renderer-shutdown");
        closer.setDaemon(true);
        closer.start();
    }

    private void handleError(long generation, String message) {
        if (disposed || generation != activeGeneration) {
            return;
        }
        currentInfo = null;
        durationUs = 0L;
        uiState = PlayerEngine.State.ERROR;
        canvas.showPlaceholder("ERROR", "无法播放视频", "请确认文件可以正常播放，或尝试其他格式");
        metaLabel.setText("无法播放 · 请检查文件格式");
        updatePlayButtonText(uiState);
        refreshTransportEnabled();
        JOptionPane.showMessageDialog(this, message, "ASCIIRenderer", JOptionPane.ERROR_MESSAGE);
    }

    private void updatePlayButtonText(PlayerEngine.State state) {
        switch (state) {
            case PLAYING -> playButton.setText("||  暂停");
            case PAUSED -> playButton.setText(">  播放");
            case ENDED -> playButton.setText(">  重播");
            case OPENING -> playButton.setText("...  载入");
            default -> playButton.setText(">  播放");
        }
    }

    private void refreshTransportEnabled() {
        boolean loaded = currentInfo != null
                && uiState != PlayerEngine.State.OPENING
                && uiState != PlayerEngine.State.ERROR;
        playButton.setEnabled(loaded);
        stopButton.setEnabled(loaded);
        timeSlider.setEnabled(loaded && durationUs > 0L);
    }

    private void updateTimeline(long positionMicros) {
        if (durationUs <= 0L || timeSlider.getValueIsAdjusting()) {
            return;
        }
        double fraction = Math.max(0.0, Math.min(1.0, positionMicros / (double) durationUs));
        int value = (int) Math.round(fraction * 1000.0);
        syncingUi = true;
        try {
            timeSlider.setValue(value);
        } finally {
            syncingUi = false;
        }
        currentTimeLabel.setText(formatTime(positionMicros));
    }

    // ------------------------------------------------------------------ formatting

    private static String formatMeta(VideoInfo info) {
        String fps;
        double rate = info.frameRate();
        if (Math.abs(rate - Math.rint(rate)) < 0.01) {
            fps = Long.toString(Math.round(rate));
        } else {
            fps = String.format(Locale.ROOT, "%.2f", rate);
        }
        String duration = info.durationMicros() > 0L ? formatTime(info.durationMicros()) : "时长未知";
        return info.width() + " × " + info.height() + "   ·   " + fps + " FPS   ·   " + duration;
    }

    static String formatTime(long micros) {
        long totalSeconds = Math.max(0L, micros) / 1_000_000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }

    private static String fileNameOf(Path path) {
        Path name = path.getFileName();
        return name == null ? path.toString() : name.toString();
    }

    private static BufferedImage createAppIcon() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(0x0C1217));
            g.fillRoundRect(2, 2, 60, 60, 18, 18);
            g.setColor(Theme.ACCENT);
            g.setFont(Theme.mono(38, Font.BOLD));
            FontMetrics fm = g.getFontMetrics();
            String glyph = "A";
            g.drawString(glyph, (64 - fm.stringWidth(glyph)) / 2, (64 - fm.getHeight()) / 2 + fm.getAscent());
        } finally {
            g.dispose();
        }
        return image;
    }

    // ------------------------------------------------------------------ helper widgets

    /**
     * JLabel that clips long file names with an ellipsis instead of widening the header.
     */
    private static final class ElidedLabel extends JLabel {

        private static final long serialVersionUID = 1L;

        ElidedLabel(String text) {
            super(text);
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension size = super.getPreferredSize();
            return new Dimension(Math.min(size.width, 520), size.height);
        }

        @Override
        public Dimension getMinimumSize() {
            Dimension size = super.getPreferredSize();
            return new Dimension(Math.min(size.width, 80), size.height);
        }

        @Override
        public Dimension getMaximumSize() {
            Dimension size = super.getPreferredSize();
            return new Dimension(Integer.MAX_VALUE, size.height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            String text = getText();
            if (text == null) {
                super.paintComponent(g);
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                int available = getWidth();
                String shown = text;
                if (available > 0 && fm.stringWidth(shown) > available) {
                    String ellipsis = "…";
                    int ellipsisWidth = fm.stringWidth(ellipsis);
                    int length = shown.length();
                    while (length > 0 && fm.stringWidth(shown.substring(0, length)) + ellipsisWidth > available) {
                        length--;
                    }
                    shown = shown.substring(0, length) + ellipsis;
                }
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(getForeground());
                int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(shown, 0, y);
            } finally {
                g2.dispose();
            }
        }
    }
}
