package top.aaachang.asciirenderer.ui;

import top.aaachang.asciirenderer.core.AsciiFrame;
import top.aaachang.asciirenderer.core.AsciiRecordingExporter;
import top.aaachang.asciirenderer.core.AsciiVideoExporter;
import top.aaachang.asciirenderer.core.CharsetPreset;
import top.aaachang.asciirenderer.core.CommandScriptGenerator;
import top.aaachang.asciirenderer.core.ExportOptions;
import top.aaachang.asciirenderer.core.Orientation;
import top.aaachang.asciirenderer.core.Palette;
import top.aaachang.asciirenderer.core.PlayerEngine;
import top.aaachang.asciirenderer.core.RenderSettings;
import top.aaachang.asciirenderer.core.VideoInfo;

import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.ActionMap;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.InputMap;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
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
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final Timer seekTimer;
    private long pendingSeekUs = -1L;

    private long activeGeneration = -1L;
    private VideoInfo currentInfo;
    private long durationUs;
    private long lastPositionUs;
    private PlayerEngine.State uiState = PlayerEngine.State.EMPTY;
    private boolean syncingUi;
    private boolean disposed;
    private boolean settingsDirty;
    private boolean syncingSettings;
    private boolean autoPlayOnLoad = true;
    private File lastDirectory;
    private ExportOptions lastExportOptions = ExportOptions.defaults();

    // Header
    private ElidedLabel fileNameLabel;
    private JLabel metaLabel;
    private PillButton openButton;
    private PillButton exportButton;
    private PillButton scriptButton;

    // Playlist
    private RoundedPanel playlistCard;
    private DefaultListModel<Path> playlistModel;
    private JList<Path> playlistList;
    private Path activePlaylistPath;
    private final Map<Path, RenderSettings> settingsByVideo = new HashMap<>();
    private final Map<Path, Long> progressByVideo = new HashMap<>();

    // Transport
    private PillButton playButton;
    private PillButton stopButton;
    private JLabel currentTimeLabel;
    private JLabel totalTimeLabel;
    private JSlider timeSlider;
    private JSlider volumeSlider;
    private JLabel volumeValueLabel;
    private JCheckBox loopCheck;

    // Sidebar
    private JSlider columnsSlider;
    private JSlider charAspectSlider;
    private JSlider brightnessSlider;
    private JSlider contrastSlider;
    private JSlider hueSlider;
    private JSlider saturationSlider;
    private JSlider edgeSlider;
    private JLabel columnsValueLabel;
    private JLabel charAspectValueLabel;
    private JLabel brightnessValueLabel;
    private JLabel contrastValueLabel;
    private JLabel hueValueLabel;
    private JLabel saturationValueLabel;
    private JLabel edgeValueLabel;
    private JComboBox<CharsetPreset> charsetCombo;
    private JComboBox<Palette> paletteCombo;
    private JComboBox<Orientation> orientationCombo;
    private JCheckBox invertCheck;
    private JCheckBox ditherCheck;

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
        setIconImages(createAppIcons());
        getContentPane().setBackground(Theme.BG);

        engine = new PlayerEngine(this);
        canvas = new AsciiCanvas();
        Timer throttle = new Timer(30, null);
        throttle.addActionListener(e -> {
            if (settingsDirty) {
                settingsDirty = false;
                applySettingsFromControls();
                throttle.restart();
            }
        });
        throttle.setRepeats(false);
        applyTimer = throttle;

        Timer seekThrottle = new Timer(40, null);
        seekThrottle.addActionListener(e -> {
            if (pendingSeekUs >= 0L) {
                long target = pendingSeekUs;
                pendingSeekUs = -1L;
                lastPositionUs = target;
                engine.seekToMicros(target);
                seekThrottle.restart();
            }
        });
        seekThrottle.setRepeats(false);
        seekTimer = seekThrottle;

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
                applyTimer.stop();
                seekTimer.stop();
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

        JLabel logo = new JLabel("ASCIIRenderer");
        logo.setFont(Theme.mono(20, Font.BOLD));
        logo.setForeground(Theme.TEXT);
        logo.setAlignmentX(Component.LEFT_ALIGNMENT);
        brand.add(Box.createVerticalGlue());
        brand.add(logo);
        brand.add(Box.createVerticalGlue());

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

        exportButton = neutralButton("导出视频", 92);
        exportButton.setToolTipText("按当前画面设置将当前视频导出为视频文件");
        exportButton.setEnabled(false);
        exportButton.addActionListener(e -> chooseExportVideo());

        scriptButton = neutralButton("生成脚本", 92);
        scriptButton.setToolTipText("逐帧录制当前 ASCII 动画并生成不依赖原视频的命令行播放脚本");
        scriptButton.setEnabled(false);
        scriptButton.addActionListener(e -> chooseCommandScript());

        PillButton aboutButton = neutralButton("关于", 64);
        aboutButton.setToolTipText("关于 ASCIIRenderer");
        aboutButton.addActionListener(e -> showAbout());

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        right.add(scriptButton);
        right.add(exportButton);
        right.add(openButton);
        right.add(aboutButton);

        header.add(brand, BorderLayout.WEST);
        header.add(fileBox, BorderLayout.CENTER);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JComponent buildStage() {
        JPanel stage = new JPanel(new BorderLayout(16, 0));
        stage.setBackground(Theme.BG);
        stage.setBorder(BorderFactory.createEmptyBorder(16, 16, 14, 16));
        stage.add(buildPlaylist(), BorderLayout.WEST);
        stage.add(canvas, BorderLayout.CENTER);

        JScrollPane sidebarScroll = new JScrollPane(buildSidebar(),
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sidebarScroll.setBorder(BorderFactory.createEmptyBorder());
        sidebarScroll.setOpaque(false);
        sidebarScroll.getViewport().setOpaque(false);
        sidebarScroll.getVerticalScrollBar().setUnitIncrement(16);
        sidebarScroll.setPreferredSize(new Dimension(260, 560));
        stage.add(sidebarScroll, BorderLayout.EAST);
        return stage;
    }

    private JComponent buildPlaylist() {
        RoundedPanel card = new RoundedPanel(null, Theme.SIDEBAR, Theme.BORDER, 18f);
        card.setLayout(new BorderLayout(0, 10));
        card.setBorder(BorderFactory.createEmptyBorder(16, 12, 12, 12));
        card.setPreferredSize(new Dimension(220, 560));

        JLabel title = sectionLabel("播放列表");
        title.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        card.add(title, BorderLayout.NORTH);

        playlistModel = new DefaultListModel<>();
        playlistList = new PlaylistList(playlistModel);
        playlistList.setOpaque(false);
        playlistList.setFocusable(false);
        playlistList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        playlistList.setFixedCellHeight(40);
        playlistList.setCellRenderer(new PlaylistRenderer());
        playlistList.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        playlistList.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) {
                return;
            }
            Path selected = playlistList.getSelectedValue();
            if (selected == null || selected.equals(activePlaylistPath)) {
                return;
            }
            openVideo(selected);
        });
        playlistList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) {
                    return;
                }
                int index = playlistList.locationToIndex(e.getPoint());
                if (index < 0) {
                    return;
                }
                java.awt.Rectangle bounds = playlistList.getCellBounds(index, index);
                if (bounds == null || !bounds.contains(e.getPoint())) {
                    return;
                }
                Path clicked = playlistModel.getElementAt(index);
                // Selection does not change when the failed item is clicked again; allow retrying it.
                if (clicked.equals(activePlaylistPath)
                        && (uiState == PlayerEngine.State.ERROR || uiState == PlayerEngine.State.EMPTY)) {
                    openVideo(clicked);
                }
            }
        });

        JScrollPane scroll = new JScrollPane(playlistList,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        card.add(scroll, BorderLayout.CENTER);

        playlistCard = card;
        card.setVisible(false);
        return card;
    }

    private void addToPlaylist(Path absolute) {
        if (playlistModel.contains(absolute)) {
            return;
        }
        playlistModel.addElement(absolute);
        if (playlistCard != null && !playlistCard.isVisible()) {
            playlistCard.setVisible(true);
            revalidate();
        }
    }

    private JComponent buildSidebar() {
        RoundedPanel side = new RoundedPanel(null, Theme.SIDEBAR, Theme.BORDER, 18f);
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));

        side.add(buildSidebarHeader());
        side.add(Box.createVerticalStrut(12));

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

        charAspectValueLabel = valueLabel();
        charAspectValueLabel.setText(String.format(Locale.ROOT, "%.2f", RenderSettings.DEFAULT_CHAR_ASPECT));
        side.add(controlHeader("字符宽高比", charAspectValueLabel));
        charAspectSlider = styledSlider(
                Math.round(RenderSettings.MIN_CHAR_ASPECT * 100f),
                Math.round(RenderSettings.MAX_CHAR_ASPECT * 100f),
                Math.round(RenderSettings.DEFAULT_CHAR_ASPECT * 100f));
        charAspectSlider.setToolTipText("单个字符的宽高比，越大字符越宽、同列数下行数越多");
        charAspectSlider.addChangeListener(e -> {
            charAspectValueLabel.setText(String.format(Locale.ROOT, "%.2f", charAspectSlider.getValue() / 100.0));
            scheduleApply();
        });
        side.add(charAspectSlider);
        side.add(Box.createVerticalStrut(10));

        side.add(fieldLabel("画面方向"));
        side.add(Box.createVerticalStrut(5));
        orientationCombo = new JComboBox<>(Orientation.values());
        orientationCombo.setSelectedItem(Orientation.NORMAL);
        styleCombo(orientationCombo);
        orientationCombo.setToolTipText("对源画面进行水平镜像、垂直翻转或旋转 180°");
        orientationCombo.addActionListener(e -> scheduleApply());
        side.add(orientationCombo);
        side.add(Box.createVerticalStrut(10));

        side.add(fieldLabel("字符集"));
        side.add(Box.createVerticalStrut(5));
        charsetCombo = new JComboBox<>(CharsetPreset.values());
        charsetCombo.setSelectedItem(CharsetPreset.CLASSIC);
        styleCombo(charsetCombo);
        charsetCombo.setToolTipText("亮度到 ASCII 字符的映射表");
        charsetCombo.addActionListener(e -> scheduleApply());
        side.add(charsetCombo);
        side.add(Box.createVerticalStrut(10));

        side.add(fieldLabel("配色"));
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
        side.add(Box.createVerticalStrut(8));

        hueValueLabel = valueLabel();
        hueValueLabel.setText("0°");
        side.add(controlHeader("色相", hueValueLabel));
        hueSlider = styledSlider(
                Math.round(RenderSettings.MIN_HUE),
                Math.round(RenderSettings.MAX_HUE), 0);
        hueSlider.setToolTipText("旋转色相角度（仅原色配色下可见）");
        hueSlider.addChangeListener(e -> {
            hueValueLabel.setText(hueSlider.getValue() + "°");
            scheduleApply();
        });
        side.add(hueSlider);
        side.add(Box.createVerticalStrut(8));

        saturationValueLabel = valueLabel();
        saturationValueLabel.setText("100%");
        side.add(controlHeader("饱和度", saturationValueLabel));
        saturationSlider = styledSlider(
                Math.round(RenderSettings.MIN_SATURATION * 100f),
                Math.round(RenderSettings.MAX_SATURATION * 100f), 100);
        saturationSlider.setToolTipText("0% 为灰度，越高色彩越浓（仅原色配色下可见）");
        saturationSlider.addChangeListener(e -> {
            saturationValueLabel.setText(saturationSlider.getValue() + "%");
            scheduleApply();
        });
        side.add(saturationSlider);
        side.add(Box.createVerticalStrut(8));

        edgeValueLabel = valueLabel();
        edgeValueLabel.setText("0%");
        side.add(controlHeader("边缘强化", edgeValueLabel));
        edgeSlider = styledSlider(
                Math.round(RenderSettings.MIN_EDGE_ENHANCE * 100f),
                Math.round(RenderSettings.MAX_EDGE_ENHANCE * 100f), 0);
        edgeSlider.setToolTipText("按 Sobel 边缘强度选择字符，越高越接近线稿效果");
        edgeSlider.addChangeListener(e -> {
            edgeValueLabel.setText(edgeSlider.getValue() + "%");
            scheduleApply();
        });
        side.add(edgeSlider);
        side.add(Box.createVerticalStrut(10));

        invertCheck = styledCheckBox("反相显示");
        invertCheck.setToolTipText("把明暗对调：亮处留白，暗处用密字符 (I)");
        invertCheck.addActionListener(e -> scheduleApply());
        side.add(invertCheck);

        ditherCheck = styledCheckBox("抖动处理");
        ditherCheck.setToolTipText("Floyd–Steinberg 误差扩散，让明暗过渡更平滑");
        ditherCheck.addActionListener(e -> scheduleApply());
        side.add(ditherCheck);

        side.add(Box.createVerticalGlue());
        return side;
    }

    private JComponent buildSidebarHeader() {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        row.add(sectionLabel("画面设置"), BorderLayout.WEST);

        PillButton resetButton = new PillButton("重置", Theme.PANEL_ALT, Theme.BORDER,
                Theme.BORDER_STRONG, Theme.TEXT_SOFT);
        resetButton.setFont(Theme.ui(11, Font.BOLD));
        resetButton.setBorder(BorderFactory.createEmptyBorder(2, 12, 2, 12));
        resetButton.setPreferredSize(new Dimension(56, 26));
        resetButton.setToolTipText("将所有画面设置恢复为默认值");
        resetButton.addActionListener(e -> resetSettings());
        row.add(resetButton, BorderLayout.EAST);
        return row;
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

        stopButton = new PillButton("停止", Theme.PANEL_ALT, Theme.BORDER,
                Theme.BORDER_STRONG, Theme.TEXT);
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
        timeSlider.setPreferredSize(new Dimension(380, 36));
        timeSlider.addChangeListener(e -> {
            if (syncingUi || currentInfo == null || durationUs <= 0L) {
                return;
            }
            int value = timeSlider.getValue();
            long previewUs = Math.round(durationUs * (value / 1000.0));
            currentTimeLabel.setText(formatTime(previewUs));
            if (timeSlider.getValueIsAdjusting()) {
                previewSeek(previewUs);
            } else {
                seekTimer.stop();
                pendingSeekUs = -1L;
                lastPositionUs = previewUs;
                engine.seekToMicros(previewUs);
            }
        });

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        right.setOpaque(false);
        right.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0));

        JLabel volumeLabel = new JLabel("音量");
        volumeLabel.setFont(Theme.ui(12, Font.PLAIN));
        volumeLabel.setForeground(Theme.TEXT_SOFT);
        volumeSlider = new JSlider(0, 100, 100);
        volumeSlider.setOpaque(false);
        volumeSlider.setFocusable(false);
        volumeSlider.setForeground(Theme.ACCENT);
        volumeSlider.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        volumeSlider.setPreferredSize(new Dimension(96, 30));
        volumeSlider.setToolTipText("调整应用内播放音量");
        volumeValueLabel = valueLabel();
        volumeValueLabel.setText("100%");
        volumeValueLabel.setPreferredSize(new Dimension(38, 22));
        volumeSlider.addChangeListener(e -> {
            int value = volumeSlider.getValue();
            volumeValueLabel.setText(value + "%");
            engine.setVolume(value / 100.0f);
        });
        right.add(volumeLabel);
        right.add(Box.createHorizontalStrut(4));
        right.add(volumeSlider);
        right.add(Box.createHorizontalStrut(4));
        right.add(volumeValueLabel);
        right.add(Box.createHorizontalStrut(14));

        loopCheck = styledCheckBox("循环播放");
        loopCheck.setToolTipText("循环播放 (L)");
        loopCheck.addActionListener(e -> engine.setLoop(loopCheck.isSelected()));
        right.add(loopCheck);

        south.add(left, BorderLayout.WEST);
        south.add(timeSlider, BorderLayout.CENTER);
        south.add(right, BorderLayout.EAST);
        return south;
    }

    private static PillButton neutralButton(String text, int width) {
        PillButton button = new PillButton(text, Theme.PANEL_ALT, Theme.BORDER,
                Theme.BORDER_STRONG, Theme.TEXT);
        button.setFont(Theme.ui(12, Font.BOLD));
        button.setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 12));
        button.setPreferredSize(new Dimension(width, 38));
        return button;
    }

    private static JLabel sectionLabel(String title) {
        JLabel label = new JLabel(title);
        label.setFont(Theme.ui(13, Font.BOLD));
        label.setForeground(Theme.TEXT);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(0, 1, 0, 0));
        label.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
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

    private void previewSeek(long targetUs) {
        pendingSeekUs = targetUs;
        if (!seekTimer.isRunning()) {
            pendingSeekUs = -1L;
            lastPositionUs = targetUs;
            engine.seekToMicros(targetUs);
            seekTimer.start();
        }
    }

    private void scheduleApply() {
        if (syncingSettings) {
            return;
        }
        settingsDirty = true;
        if (!applyTimer.isRunning()) {
            // Apply the first change immediately for instant feedback, then throttle the
            // remaining slider updates that arrive while the user keeps dragging.
            settingsDirty = false;
            applySettingsFromControls();
            applyTimer.start();
        }
    }

    private void applySettingsFromControls() {
        if (disposed) {
            return;
        }
        RenderSettings settings = currentRenderSettings();
        if (activePlaylistPath != null) {
            settingsByVideo.put(activePlaylistPath, settings);
        }
        engine.setSettings(settings);
    }

    private RenderSettings currentRenderSettings() {
        CharsetPreset charset = charsetCombo.getSelectedItem() instanceof CharsetPreset preset
                ? preset : CharsetPreset.CLASSIC;
        Palette palette = paletteCombo.getSelectedItem() instanceof Palette selected
                ? selected : Palette.TRUE_COLOR;
        Orientation orientation = orientationCombo.getSelectedItem() instanceof Orientation selectedOrientation
                ? selectedOrientation : Orientation.NORMAL;
        return new RenderSettings(
                columnsSlider.getValue(),
                charset,
                palette,
                brightnessSlider.getValue() / 100.0f,
                contrastSlider.getValue() / 100.0f,
                invertCheck.isSelected(),
                hueSlider.getValue(),
                saturationSlider.getValue() / 100.0f,
                ditherCheck.isSelected(),
                edgeSlider.getValue() / 100.0f,
                charAspectSlider.getValue() / 100.0f,
                orientation);
    }

    private void resetSettings() {
        RenderSettings defaults = RenderSettings.defaults();
        syncingSettings = true;
        try {
            applySettingsToControls(defaults);
        } finally {
            syncingSettings = false;
        }
        refreshSettingLabels();
        scheduleApply();
    }

    private void applySettingsToControls(RenderSettings settings) {
        columnsSlider.setValue(settings.columns());
        charAspectSlider.setValue(Math.round(settings.charAspect() * 100f));
        orientationCombo.setSelectedItem(settings.orientation());
        charsetCombo.setSelectedItem(settings.charset());
        paletteCombo.setSelectedItem(settings.palette());
        brightnessSlider.setValue(Math.round(settings.brightness() * 100f));
        contrastSlider.setValue(Math.round(settings.contrast() * 100f));
        hueSlider.setValue(Math.round(settings.hue()));
        saturationSlider.setValue(Math.round(settings.saturation() * 100f));
        edgeSlider.setValue(Math.round(settings.edgeEnhance() * 100f));
        invertCheck.setSelected(settings.invert());
        ditherCheck.setSelected(settings.dither());
    }

    private void refreshSettingLabels() {
        columnsValueLabel.setText(columnsSlider.getValue() + " 列");
        charAspectValueLabel.setText(String.format(Locale.ROOT, "%.2f", charAspectSlider.getValue() / 100.0));
        int brightness = brightnessSlider.getValue();
        brightnessValueLabel.setText((brightness > 0 ? "+" : "") + brightness);
        contrastValueLabel.setText(contrastSlider.getValue() + "%");
        hueValueLabel.setText(hueSlider.getValue() + "°");
        saturationValueLabel.setText(saturationSlider.getValue() + "%");
        edgeValueLabel.setText(edgeSlider.getValue() + "%");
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
        chooser.setDialogTitle("选择要渲染的视频文件（可多选）");
        chooser.setMultiSelectionEnabled(true);
        chooser.setAcceptAllFileFilterUsed(true);
        chooser.setFileFilter(new FileNameExtensionFilter(
                "视频文件 (MP4, MOV, AVI, MKV, WebM, FLV, GIF ...)",
                "mp4", "mov", "m4v", "avi", "mkv", "webm", "flv", "wmv", "mpg", "mpeg", "ts", "gif"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File[] selected = chooser.getSelectedFiles();
            if (selected != null && selected.length > 0) {
                lastDirectory = selected[0].getParentFile();
                List<Path> paths = new ArrayList<>(selected.length);
                for (File file : selected) {
                    paths.add(file.toPath());
                }
                importVideos(paths);
            }
        }
    }

    /**
     * Adds every existing file to the playlist and starts playing the first one.
     */
    public void importVideos(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        List<Path> valid = new ArrayList<>();
        for (Path path : paths) {
            if (path == null) {
                continue;
            }
            Path absolute = path.toAbsolutePath().normalize();
            if (Files.isRegularFile(absolute)) {
                valid.add(absolute);
                addToPlaylist(absolute);
            }
        }
        if (valid.isEmpty()) {
            Path first = paths.get(0);
            if (first != null) {
                JOptionPane.showMessageDialog(this,
                        "找不到视频文件：\n" + first.toAbsolutePath().normalize(),
                        "ASCIIRenderer", JOptionPane.WARNING_MESSAGE);
            }
            return;
        }
        openVideo(valid.get(0));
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

        addToPlaylist(absolute);

        Path previousPath = activePlaylistPath;
        autoPlayOnLoad = previousPath == null
                || uiState == PlayerEngine.State.ERROR
                || uiState == PlayerEngine.State.EMPTY;
        if (previousPath != null) {
            settingsByVideo.put(previousPath, currentRenderSettings());
            if (currentInfo != null) {
                progressByVideo.put(previousPath, lastPositionUs);
            }
        }

        RenderSettings restoredSettings = settingsByVideo.getOrDefault(absolute, RenderSettings.defaults());
        long restoredProgress = Math.max(0L, progressByVideo.getOrDefault(absolute, 0L));

        activePlaylistPath = absolute;
        playlistList.setSelectedValue(absolute, true);

        applyTimer.stop();
        seekTimer.stop();
        settingsDirty = false;
        pendingSeekUs = -1L;
        pendingFrame.set(null);
        currentInfo = null;
        durationUs = 0L;
        lastPositionUs = restoredProgress;
        uiState = PlayerEngine.State.OPENING;

        syncingSettings = true;
        try {
            applySettingsToControls(restoredSettings);
        } finally {
            syncingSettings = false;
        }
        refreshSettingLabels();
        engine.setSettings(restoredSettings);
        activeGeneration = engine.open(absolute, restoredProgress);

        String name = fileNameOf(absolute);
        syncingUi = true;
        try {
            timeSlider.setValue(0);
        } finally {
            syncingUi = false;
        }
        currentTimeLabel.setText(formatTime(restoredProgress));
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
                        List<Path> paths = new ArrayList<>();
                        for (Object item : files) {
                            if (item instanceof File file && file.isFile()) {
                                paths.add(file.toPath());
                            }
                        }
                        if (!paths.isEmpty()) {
                            importVideos(paths);
                            return true;
                        }
                    }
                } catch (Exception ignored) {
                    // Not a usable file drop.
                }
                return false;
            }
        };
    }

    // ------------------------------------------------------------------ export & about

    private void chooseExportVideo() {
        if (currentInfo == null) {
            return;
        }
        JFileChooser chooser = new JFileChooser(lastDirectory);
        chooser.setDialogTitle("导出 ASCII 视频");
        FileNameExtensionFilter mp4 = new FileNameExtensionFilter("MP4 视频 (*.mp4)", "mp4");
        FileNameExtensionFilter mov = new FileNameExtensionFilter("MOV 视频 (*.mov)", "mov");
        FileNameExtensionFilter mkv = new FileNameExtensionFilter("MKV 视频 (*.mkv)", "mkv");
        FileNameExtensionFilter avi = new FileNameExtensionFilter("AVI 视频 (*.avi)", "avi");
        FileNameExtensionFilter webm = new FileNameExtensionFilter("WebM 视频 (*.webm)", "webm");
        FileNameExtensionFilter gif = new FileNameExtensionFilter("GIF 动图 (*.gif)", "gif");
        FileNameExtensionFilter[] filters = {mp4, mov, mkv, avi, webm, gif};
        chooser.setAcceptAllFileFilterUsed(false);
        for (FileNameExtensionFilter filter : filters) {
            chooser.addChoosableFileFilter(filter);
        }
        chooser.setFileFilter(mp4);
        String base = stripExtension(currentInfo.fileName());
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), base + "_ascii.mp4"));
        chooser.addPropertyChangeListener(JFileChooser.FILE_FILTER_CHANGED_PROPERTY, evt -> {
            if (!(evt.getNewValue() instanceof FileNameExtensionFilter filter)
                    || filter.getExtensions().length == 0) {
                return;
            }
            File current = chooser.getSelectedFile();
            if (current == null) {
                return;
            }
            String wanted = filter.getExtensions()[0];
            String name = current.getName();
            int dot = name.lastIndexOf('.');
            String next;
            if (dot <= 0) {
                next = name + "." + wanted;
            } else {
                String existing = name.substring(dot + 1).toLowerCase(Locale.ROOT);
                boolean supported = existing.equals("mp4") || existing.equals("mov") || existing.equals("mkv")
                        || existing.equals("avi") || existing.equals("webm") || existing.equals("gif");
                next = supported && !existing.equals(wanted)
                        ? name.substring(0, dot + 1) + wanted : name;
            }
            if (!next.equals(name)) {
                File parent = current.getParentFile();
                chooser.setSelectedFile(parent == null ? new File(next) : new File(parent, next));
            }
        });
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File selected = chooser.getSelectedFile();
        if (selected == null) {
            return;
        }
        String extension = ".mp4";
        for (FileNameExtensionFilter filter : filters) {
            if (filter == chooser.getFileFilter()) {
                extension = "." + filter.getExtensions()[0];
                break;
            }
        }
        Path target = ensureExtension(selected.toPath(), extension);
        if (!confirmOverwrite(target)) {
            return;
        }
        Path parent = target.getParent();
        if (parent != null) {
            lastDirectory = parent.toFile();
        }
        ExportOptions options = lastExportOptions;
        if (!extension.equals(".gif")) {
            options = chooseExportOptions(target);
            if (options == null) {
                return;
            }
            lastExportOptions = options;
        }
        startExport(currentInfo.path(), target, currentRenderSettings(), options);
    }

    private ExportOptions chooseExportOptions(Path target) {
        JDialog dialog = new JDialog(this, "导出设置", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setResizable(false);

        JPanel content = new JPanel(new BorderLayout(0, 14));
        content.setBackground(Theme.SIDEBAR);
        content.setBorder(BorderFactory.createEmptyBorder(20, 24, 16, 24));

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);
        String fileName = target.getFileName() == null ? target.toString() : target.getFileName().toString();
        JLabel targetLabel = new JLabel("导出到：" + fileName);
        targetLabel.setFont(Theme.ui(13, Font.BOLD));
        targetLabel.setForeground(Theme.TEXT);
        targetLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel hintLabel = new JLabel("码率控制文件大小，质量控制编码精细度。");
        hintLabel.setFont(Theme.ui(11, Font.PLAIN));
        hintLabel.setForeground(Theme.MUTED);
        hintLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.add(targetLabel);
        header.add(Box.createVerticalStrut(4));
        header.add(hintLabel);

        JComboBox<String> bitrateBox = new JComboBox<>(new String[]{"2", "4", "6", "8", "12", "16", "24"});
        bitrateBox.setEditable(true);
        bitrateBox.setFont(Theme.mono(12, Font.PLAIN));
        bitrateBox.setSelectedItem(formatBitrateMbps(lastExportOptions.videoBitrate()));
        bitrateBox.setToolTipText("目标码率（Mbps）。数值越小文件越小，越大画质越好。");
        bitrateBox.setPreferredSize(new Dimension(150, 30));
        JPanel bitrateRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bitrateRow.setOpaque(false);
        bitrateRow.add(bitrateBox);
        JLabel bitrateUnit = new JLabel(" Mbps");
        bitrateUnit.setFont(Theme.ui(12, Font.PLAIN));
        bitrateUnit.setForeground(Theme.TEXT_SOFT);
        bitrateRow.add(bitrateUnit);

        JComboBox<String> qualityBox = new JComboBox<>(new String[]{
                "省空间（文件更小）", "标准（推荐）", "高画质（文件更大）"});
        qualityBox.setFont(Theme.ui(12, Font.PLAIN));
        qualityBox.setPreferredSize(new Dimension(220, 30));
        qualityBox.setToolTipText("省空间 / 标准 / 高画质通过调整编码器的量化范围实现；高画质可能使文件超过目标码率。");
        qualityBox.setSelectedIndex(switch (lastExportOptions.quality()) {
            case LOW -> 0;
            case HIGH -> 2;
            default -> 1;
        });

        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridy = 0;
        gc.insets = new Insets(4, 0, 4, 12);
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0;
        JLabel bitrateLabel = fieldLabel("视频码率");
        form.add(bitrateLabel, gc);
        gc.gridx = 1;
        form.add(bitrateRow, gc);
        gc.gridy = 1;
        gc.gridx = 0;
        form.add(fieldLabel("画面质量"), gc);
        gc.gridx = 1;
        form.add(qualityBox, gc);

        AtomicReference<ExportOptions> result = new AtomicReference<>();
        PillButton cancelButton = neutralButton("取消", 80);
        cancelButton.setPreferredSize(new Dimension(80, 34));
        cancelButton.addActionListener(e -> dialog.dispose());
        PillButton startButton = new PillButton("开始导出", Theme.ACCENT, Theme.ACCENT_HOVER,
                Theme.ACCENT_PRESSED, Theme.ACCENT_INK);
        startButton.setFont(Theme.ui(12, Font.BOLD));
        startButton.setPreferredSize(new Dimension(100, 34));
        startButton.addActionListener(e -> {
            String raw = bitrateBox.getEditor().getItem() == null
                    ? "" : bitrateBox.getEditor().getItem().toString();
            String text = raw.trim().toLowerCase(Locale.ROOT).replace("mbps", "").trim();
            double mbps;
            try {
                mbps = Double.parseDouble(text);
            } catch (NumberFormatException ex) {
                mbps = Double.NaN;
            }
            if (!(mbps >= 0.1 && mbps <= 100.0)) {
                JOptionPane.showMessageDialog(dialog, "请输入 0.1 - 100 之间的码率（Mbps）。",
                        "导出设置", JOptionPane.WARNING_MESSAGE);
                return;
            }
            int bitrate = (int) Math.round(mbps * 1_000_000.0);
            ExportOptions.Quality quality = switch (qualityBox.getSelectedIndex()) {
                case 0 -> ExportOptions.Quality.LOW;
                case 2 -> ExportOptions.Quality.HIGH;
                default -> ExportOptions.Quality.STANDARD;
            };
            try {
                result.set(new ExportOptions(bitrate, quality));
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(dialog, ex.getMessage(),
                        "导出设置", JOptionPane.WARNING_MESSAGE);
                return;
            }
            dialog.dispose();
        });

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(cancelButton);
        buttons.add(startButton);

        content.add(header, BorderLayout.NORTH);
        content.add(form, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.getRootPane().setDefaultButton(startButton);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        return result.get();
    }

    private static String formatBitrateMbps(int bitrate) {
        double mbps = bitrate / 1_000_000.0;
        if (Math.abs(mbps - Math.rint(mbps)) < 1e-9) {
            return Long.toString(Math.round(mbps));
        }
        return String.format(Locale.ROOT, "%.2f", mbps).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private void startExport(Path source, Path target, RenderSettings settings, ExportOptions options) {
        JDialog dialog = new JDialog(this, "导出视频", true);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        dialog.setResizable(false);

        JPanel content = new JPanel(new BorderLayout(0, 14));
        content.setBackground(Theme.SIDEBAR);
        content.setBorder(BorderFactory.createEmptyBorder(20, 24, 16, 24));

        JLabel status = new JLabel("正在渲染并编码…");
        status.setFont(Theme.ui(13, Font.BOLD));
        status.setForeground(Theme.TEXT);

        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setValue(0);
        bar.setStringPainted(true);
        bar.setString("0%");
        bar.setForeground(Theme.ACCENT);
        bar.setBackground(Theme.PANEL_ALT);
        bar.setFont(Theme.mono(11, Font.BOLD));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        PillButton cancelButton = neutralButton("取消", 76);
        cancelButton.setPreferredSize(new Dimension(76, 32));
        cancelButton.addActionListener(e -> {
            cancelled.set(true);
            cancelButton.setEnabled(false);
            status.setText("正在取消…");
        });
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bottom.setOpaque(false);
        bottom.add(cancelButton);

        content.add(status, BorderLayout.NORTH);
        content.add(bar, BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setSize(380, 150);
        dialog.setLocationRelativeTo(this);

        SwingWorker<Boolean, Integer> worker = new SwingWorker<>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                return AsciiVideoExporter.export(source, target, settings, options,
                        progress -> publish((int) Math.round(progress * 1000.0)),
                        cancelled::get);
            }

            @Override
            protected void process(java.util.List<Integer> chunks) {
                int value = chunks.get(chunks.size() - 1);
                if (value < 0) {
                    bar.setIndeterminate(true);
                    bar.setString("处理中…");
                    return;
                }
                if (bar.isIndeterminate()) {
                    bar.setIndeterminate(false);
                }
                bar.setValue(value);
                bar.setString((value / 10) + "%");
            }

            @Override
            protected void done() {
                dialog.dispose();
                String message;
                int messageType;
                try {
                    boolean ok = get();
                    if (ok) {
                        message = "导出完成：\n" + target.toAbsolutePath().normalize();
                        messageType = JOptionPane.INFORMATION_MESSAGE;
                    } else {
                        message = "已取消导出。";
                        messageType = JOptionPane.INFORMATION_MESSAGE;
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    message = "导出失败：" + describeError(cause);
                    messageType = JOptionPane.ERROR_MESSAGE;
                }
                String finalMessage = message;
                int finalType = messageType;
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                        MainFrame.this, finalMessage, "ASCIIRenderer", finalType));
            }
        };
        worker.execute();
        dialog.setVisible(true);
    }

    private void chooseCommandScript() {
        if (currentInfo == null) {
            return;
        }
        String ext = CommandScriptGenerator.defaultExtension();
        boolean windows = ".bat".equals(ext);
        Path distributionRoot = CommandScriptGenerator.distributionRoot();
        File startDirectory = distributionRoot != null ? distributionRoot.toFile() : lastDirectory;
        JFileChooser chooser = new JFileChooser(startDirectory);
        chooser.setDialogTitle(distributionRoot != null
                ? "生成命令行播放脚本（仅限分发包目录内）"
                : "生成命令行播放脚本");
        chooser.setAcceptAllFileFilterUsed(true);
        chooser.setFileFilter(new FileNameExtensionFilter(
                windows ? "Windows 批处理脚本 (*.bat, *.cmd)" : "Shell 脚本 (*.sh)",
                windows ? "bat" : "sh"));
        String base = stripExtension(currentInfo.fileName());
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), base + "_ascii" + ext));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File selected = chooser.getSelectedFile();
        if (selected == null) {
            return;
        }
        Path target = ensureExtension(selected.toPath(), ext).toAbsolutePath().normalize();
        if (distributionRoot != null) {
            Path targetParent = target.getParent();
            if (targetParent == null || !targetParent.startsWith(distributionRoot)) {
                JOptionPane.showMessageDialog(this,
                        "命令行脚本只能保存在分发包目录内：\n" + distributionRoot,
                        "ASCIIRenderer", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        if (!confirmOverwrite(target)) {
            return;
        }
        Path recordingTarget = CommandScriptGenerator.recordingPathFor(target);
        if (Files.exists(recordingTarget) && !confirmOverwrite(recordingTarget)) {
            return;
        }
        Path parent = target.getParent();
        if (parent != null) {
            lastDirectory = parent.toFile();
        }
        startScriptGeneration(currentInfo.path(), target, recordingTarget, currentRenderSettings());
    }

    private void startScriptGeneration(Path video, Path scriptTarget, Path recordingTarget,
            RenderSettings settings) {
        JDialog dialog = new JDialog(this, "生成命令行脚本", true);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        dialog.setResizable(false);

        JPanel content = new JPanel(new BorderLayout(0, 14));
        content.setBackground(Theme.SIDEBAR);
        content.setBorder(BorderFactory.createEmptyBorder(20, 24, 16, 24));

        JLabel status = new JLabel("正在逐帧渲染并录制 ASCII 动画…");
        status.setFont(Theme.ui(13, Font.BOLD));
        status.setForeground(Theme.TEXT);

        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setValue(0);
        bar.setStringPainted(true);
        bar.setString("0%");
        bar.setForeground(Theme.ACCENT);
        bar.setBackground(Theme.PANEL_ALT);
        bar.setFont(Theme.mono(11, Font.BOLD));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        PillButton cancelButton = neutralButton("取消", 76);
        cancelButton.setPreferredSize(new Dimension(76, 32));
        cancelButton.addActionListener(e -> {
            cancelled.set(true);
            cancelButton.setEnabled(false);
            status.setText("正在取消…");
        });
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bottom.setOpaque(false);
        bottom.add(cancelButton);

        content.add(status, BorderLayout.NORTH);
        content.add(bar, BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        dialog.setContentPane(content);
        dialog.setSize(380, 150);
        dialog.setLocationRelativeTo(this);

        SwingWorker<Boolean, Integer> worker = new SwingWorker<>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                Path tempRecording = recordingTarget.resolveSibling(
                        recordingTarget.getFileName() + ".tmp");
                Files.deleteIfExists(tempRecording);
                try {
                    boolean ok = AsciiRecordingExporter.record(video, tempRecording, settings,
                            progress -> publish((int) Math.round(progress * 1000.0)),
                            cancelled::get);
                    if (!ok) {
                        return false;
                    }
                    Files.move(tempRecording, recordingTarget, StandardCopyOption.REPLACE_EXISTING);
                    CommandScriptGenerator.writeRecording(recordingTarget, scriptTarget);
                    publish(1000);
                    return true;
                } finally {
                    Files.deleteIfExists(tempRecording);
                }
            }

            @Override
            protected void process(java.util.List<Integer> chunks) {
                int value = chunks.get(chunks.size() - 1);
                if (value < 0) {
                    bar.setIndeterminate(true);
                    bar.setString("处理中…");
                    return;
                }
                if (bar.isIndeterminate()) {
                    bar.setIndeterminate(false);
                }
                bar.setValue(value);
                bar.setString((value / 10) + "%");
            }

            @Override
            protected void done() {
                dialog.dispose();
                String message;
                int messageType;
                try {
                    boolean ok = get();
                    if (ok) {
                        long size = Files.exists(recordingTarget) ? Files.size(recordingTarget) : 0L;
                        message = "已生成命令行脚本：\n" + scriptTarget.toAbsolutePath().normalize()
                                + "\n\n已录制帧数据：" + recordingTarget.toAbsolutePath().normalize()
                                + "\n（" + formatFileSize(size) + "）"
                                + "\n\n执行脚本即可在终端中播放，不再需要原视频文件；请将 .ascr 数据文件与脚本一起保留。";
                        messageType = JOptionPane.INFORMATION_MESSAGE;
                    } else {
                        message = "已取消生成。";
                        messageType = JOptionPane.INFORMATION_MESSAGE;
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    message = "生成脚本失败：" + describeError(cause);
                    messageType = JOptionPane.ERROR_MESSAGE;
                }
                String finalMessage = message;
                int finalType = messageType;
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                        MainFrame.this, finalMessage, "ASCIIRenderer", finalType));
            }
        };
        worker.execute();
        dialog.setVisible(true);
    }

    private static String formatFileSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    private void showAbout() {
        JOptionPane.showMessageDialog(this,
                "ASCIIRenderer\n\n将视频渲染为纯 ASCII 字符画\n\n由AaaCh4nG开发",
                "关于 ASCIIRenderer", JOptionPane.INFORMATION_MESSAGE);
    }

    private boolean confirmOverwrite(Path target) {
        if (!Files.exists(target)) {
            return true;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "文件已存在：\n" + target + "\n\n是否覆盖？", "ASCIIRenderer",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        return choice == JOptionPane.YES_OPTION;
    }

    private static Path ensureExtension(Path path, String defaultExtension) {
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (name.lastIndexOf('.') < 0) {
            String fileName = name + defaultExtension;
            Path parent = path.getParent();
            return parent == null ? Path.of(fileName) : parent.resolve(fileName);
        }
        return path;
    }

    private static String stripExtension(String name) {
        if (name == null || name.isBlank()) {
            return "video";
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String describeError(Throwable t) {
        String message = t.getMessage();
        String type = t.getClass().getSimpleName();
        return message == null || message.isBlank() ? type : type + ": " + message;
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
        if (durationUs > 0L) {
            lastPositionUs = Math.min(lastPositionUs, durationUs);
        }
        uiState = PlayerEngine.State.PAUSED;

        fileNameLabel.setText(info.fileName());
        fileNameLabel.setToolTipText(info.path().toString());
        metaLabel.setText(formatMeta(info));
        totalTimeLabel.setText(formatTime(durationUs));
        currentTimeLabel.setText(formatTime(lastPositionUs));
        syncingUi = true;
        try {
            timeSlider.setValue(0);
        } finally {
            syncingUi = false;
        }
        if (durationUs > 0L) {
            updateTimeline(lastPositionUs);
        }
        setTitle(info.fileName() + " — ASCIIRenderer");
        updatePlayButtonText(uiState);
        refreshTransportEnabled();

        // Start playback automatically only when opening the first video; switching between
        // playlist items keeps the restored position paused until the user presses play.
        if (autoPlayOnLoad) {
            engine.play();
        }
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
        if (exportButton != null) {
            exportButton.setEnabled(loaded);
        }
        if (scriptButton != null) {
            scriptButton.setEnabled(loaded);
        }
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

    private static List<Image> createAppIcons() {
        List<Image> icons = new ArrayList<>();
        for (int size : new int[]{16, 24, 32, 48, 64, 128, 256}) {
            try (InputStream in = MainFrame.class.getResourceAsStream("/icons/app-" + size + ".png")) {
                if (in == null) {
                    continue;
                }
                BufferedImage image = ImageIO.read(in);
                if (image != null) {
                    icons.add(image);
                }
            } catch (IOException ignored) {
                // Fall back to the drawn icon if a bundled resource cannot be read.
            }
        }
        if (icons.isEmpty()) {
            icons.add(createFallbackAppIcon());
        }
        return icons;
    }

    private static BufferedImage createFallbackAppIcon() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Theme.BG);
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

    private static String elideText(String text, FontMetrics fm, int available) {
        if (text == null) {
            return "";
        }
        if (available <= 0 || fm.stringWidth(text) <= available) {
            return text;
        }
        String ellipsis = "…";
        int ellipsisWidth = fm.stringWidth(ellipsis);
        int length = text.length();
        while (length > 0 && fm.stringWidth(text.substring(0, length)) + ellipsisWidth > available) {
            length--;
        }
        return text.substring(0, length) + ellipsis;
    }

    /**
     * JList that ignores presses/clicks outside any cell so clicking the empty area below the
     * rows cannot select (and switch to) the nearest row.
     */
    private static final class PlaylistList extends JList<Path> {

        private static final long serialVersionUID = 1L;

        PlaylistList(javax.swing.ListModel<Path> model) {
            super(model);
        }

        @Override
        protected void processMouseEvent(MouseEvent e) {
            int id = e.getID();
            if (id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_CLICKED) {
                int index = locationToIndex(e.getPoint());
                if (index < 0) {
                    return;
                }
                java.awt.Rectangle bounds = getCellBounds(index, index);
                if (bounds == null || !bounds.contains(e.getPoint())) {
                    return;
                }
            }
            super.processMouseEvent(e);
        }
    }

    /**
     * Renders one playlist row: file name, with a highlighted background and accent bar when active.
     */
    private static final class PlaylistRenderer extends JPanel implements ListCellRenderer<Path> {

        private static final long serialVersionUID = 1L;

        private String text = "";
        private boolean active;

        PlaylistRenderer() {
            setOpaque(false);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Path> list, Path value,
                int index, boolean isSelected, boolean cellHasFocus) {
            Path name = value.getFileName();
            this.text = name == null ? value.toString() : name.toString();
            this.active = isSelected;
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int width = getWidth();
                int height = getHeight();
                if (active) {
                    g2.setColor(Theme.PANEL_ALT);
                    g2.fillRoundRect(0, 2, width, height - 4, 10, 10);
                    g2.setColor(Theme.TEXT);
                    g2.fillRoundRect(0, 10, 3, height - 20, 3, 3);
                }
                g2.setFont(Theme.ui(12, active ? Font.BOLD : Font.PLAIN));
                FontMetrics fm = g2.getFontMetrics();
                String shown = elideText(text, fm, width - 18);
                g2.setColor(active ? Theme.TEXT : Theme.TEXT_SOFT);
                int y = (height - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(shown, 11, y);
            } finally {
                g2.dispose();
            }
        }
    }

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
                String shown = elideText(text, fm, getWidth());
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
