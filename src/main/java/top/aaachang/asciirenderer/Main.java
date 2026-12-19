package top.aaachang.asciirenderer;

import com.formdev.flatlaf.FlatDarkLaf;
import top.aaachang.asciirenderer.ui.MainFrame;
import top.aaachang.asciirenderer.ui.Theme;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Application entry point.
 *
 * <p>Usage: {@code java ... top.aaachang.asciirenderer.Main [video-file ...]}. Files can also be
 * opened from the UI (multi-select), passed via drag &amp; drop, or with Ctrl+O.</p>
 */
public final class Main {

    private Main() {
    }

    static void main(String[] args) {
        installLookAndFeel();

        // Keeping main() alive until the window is closed makes the app behave well both when
        // launched directly and when launched through `mvn exec:java`.
        CountDownLatch exitLatch = new CountDownLatch(1);
        SwingUtilities.invokeLater(() -> {
            try {
                MainFrame frame = new MainFrame();
                frame.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosed(WindowEvent e) {
                        exitLatch.countDown();
                    }
                });
                frame.setVisible(true);
                List<Path> videos = new ArrayList<>();
                for (String arg : args) {
                    if (arg == null || arg.isBlank()) {
                        continue;
                    }
                    try {
                        videos.add(Paths.get(arg));
                    } catch (InvalidPathException ignored) {
                        // Ignore malformed command-line paths.
                    }
                }
                if (!videos.isEmpty()) {
                    frame.importVideos(videos);
                }
            } catch (Throwable t) {
                t.printStackTrace();
                exitLatch.countDown();
            }
        });

        try {
            exitLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void installLookAndFeel() {
        FlatDarkLaf.setup();
        UIManager.put("defaultFont", Theme.ui(13, Font.PLAIN));
        UIManager.put("Component.accentColor", Theme.ACCENT);
        UIManager.put("Component.focusColor", Theme.ACCENT);
        UIManager.put("Component.borderColor", Theme.BORDER_STRONG);
        UIManager.put("Slider.thumbColor", Theme.ACCENT);
        UIManager.put("Slider.trackColor", Theme.BORDER_STRONG);
        UIManager.put("Slider.activeTrackColor", Theme.ACCENT);
        UIManager.put("ComboBox.background", Theme.PANEL_ALT);
        UIManager.put("ComboBox.foreground", Theme.TEXT);
        UIManager.put("PopupMenu.background", Theme.PANEL_ALT);
    }
}
