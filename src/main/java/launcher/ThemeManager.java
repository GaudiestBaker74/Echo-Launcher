package launcher;

import javafx.application.Platform;
import javafx.scene.Scene;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.prefs.Preferences;

/**
 * Runtime light/dark theme switching. A small user stylesheet is generated
 * in the launcher data folder so it does not depend on extra resources.
 */
public class ThemeManager {

    public static final String LIGHT = "Sure";
    public static final String DARK = "Dark";

    private static Scene scene;
    private static final Preferences PREFS = Preferences.userNodeForPackage(ThemeManager.class);

    public static void init(Scene scene) {
        ThemeManager.scene = scene;
        applyTheme(getCurrentTheme());
    }

    /**
     * Applies the selected theme to a secondary window without changing the
     * scene used by the main window.
     */
    public static void apply(Scene target) {
        if (target == null) {
            return;
        }

        String theme = getCurrentTheme();
        Runnable action = new Runnable() {
            @Override
            public void run() {
                target.getStylesheets().clear();

                try {
                    URL base = LauncherUI.class.getResource("/style.css");

                    if (base != null) {
                        target.getStylesheets().add(base.toExternalForm());
                    }
                } catch (Exception ignored) {
                }

                if (DARK.equals(theme)) {
                    try {
                        target.getStylesheets().add(
                                getDarkStylesheet().toURI().toURL().toExternalForm());
                    } catch (Exception ignored) {
                    }
                }
            }
        };

        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    public static String getCurrentTheme() {
        String theme = PREFS.get("theme", LIGHT);

        if (!DARK.equals(theme)) {
            return LIGHT;
        }

        return DARK;
    }

    public static void setTheme(String theme) {
        String value = DARK.equals(theme) ? DARK : LIGHT;
        PREFS.put("theme", value);

        try {
            PREFS.flush();
        } catch (Exception ignored) {
        }

        applyTheme(value);
    }

    public static void applyTheme(String theme) {
        if (scene == null) {
            return;
        }

        Runnable action = new Runnable() {
            @Override
            public void run() {
                scene.getStylesheets().clear();

                try {
                    URL base = LauncherUI.class.getResource("/style.css");

                    if (base != null) {
                        scene.getStylesheets().add(base.toExternalForm());
                    }
                } catch (Exception ignored) {
                }

                if (DARK.equals(theme)) {
                    try {
                        File file = getDarkStylesheet();
                        scene.getStylesheets().add(file.toURI().toURL().toExternalForm());
                    } catch (Exception ex) {
                        ex.printStackTrace();
                    }
                }
            }
        };

        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    public static File getDarkStylesheet() throws Exception {
        File dir = new File(PlatformManager.getLauncherDataDir(), "themes");

        if (!dir.exists()) {
            dir.mkdirs();
        }

        File file = new File(dir, "dark.css");

        if (!file.exists()) {
            String css = buildDarkCss();
            Files.write(file.toPath(), css.getBytes(StandardCharsets.UTF_8));
        }

        return file;
    }

    private static String buildDarkCss() {
        return ""
                + ".root{-fx-base:#1f2430;-fx-background:#151922;-fx-control-inner-background:#1d2330;"
                + "-fx-text-base-color:#e5e7eb;-fx-text-fill:#e5e7eb;-fx-accent:#4f8cff;"
                + "-fx-focus-color:#4f8cff;-fx-faint-focus-color:transparent;}\n"
                + ".label{-fx-text-fill:#e5e7eb;}\n"
                + ".button{-fx-background-color:#2a3242;-fx-text-fill:#e5e7eb;-fx-border-color:#3b465a;"
                + "-fx-border-radius:6;-fx-background-radius:6;-fx-cursor:hand;}\n"
                + ".button:hover{-fx-background-color:#354157;}\n"
                + ".button:pressed{-fx-background-color:#222b3a;}\n"
                + ".secondary-button{-fx-background-color:#263042;-fx-text-fill:#cbd5e1;}\n"
                + ".list-view,.table-view,.tree-view,.text-area,.text-field,.combo-box,.choice-box,"
                + ".scroll-pane,.scroll-pane > .viewport{-fx-background-color:#1b2130;-fx-control-inner-background:#1b2130;"
                + "-fx-text-fill:#e5e7eb;-fx-border-color:#303b4f;}\n"
                + ".list-cell,.table-cell,.table-row-cell{-fx-background-color:#1b2130;-fx-text-fill:#e5e7eb;"
                + "-fx-border-color:#283246;}\n"
                + ".list-cell:filled:selected,.table-row-cell:selected{-fx-background-color:#2f4d7d;"
                + "-fx-text-fill:white;}\n"
                + ".tab-pane .tab-header-area .tab-header-background{-fx-background-color:#151922;}\n"
                + ".tab{-fx-background-color:#222a38;-fx-text-fill:#cbd5e1;}\n"
                + ".tab:selected{-fx-background-color:#2f4d7d;-fx-text-fill:white;}\n"
                + ".tab .tab-label{-fx-text-fill:inherit;}\n"
                + ".menu-bar,.menu-bar .menu,.context-menu{-fx-background-color:#1b2130;-fx-text-fill:#e5e7eb;}\n"
                + ".menu-item{-fx-background-color:#1b2130;}\n"
                + ".menu-item .label{-fx-text-fill:#e5e7eb;}\n"
                + ".menu-item:focused{-fx-background-color:#2f4d7d;}\n"
                + ".check-box{-fx-text-fill:#e5e7eb;}\n"
                + ".check-box .box{-fx-background-color:#232c3d;-fx-border-color:#46536a;}\n"
                + ".separator .line{-fx-border-color:#364155;}\n"
                + ".tooltip{-fx-background-color:#222b3a;-fx-text-fill:#f8fafc;}\n";
    }
}