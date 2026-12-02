package launcher;

// All Platform Support

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class PlatformManager {

    public enum OS {
        WINDOWS,
        LINUX,
        MAC,
        UNKNOWN
    }

    public static OS getOS() {
        String os = System.getProperty("os.name", "").toLowerCase();

        if (os.contains("win")) {
            return OS.WINDOWS;
        }

        if (os.contains("mac") || os.contains("darwin")) {
            return OS.MAC;
        }

        if (os.contains("linux") || os.contains("unix")) {
            return OS.LINUX;
        }

        return OS.UNKNOWN;
    }

    public static boolean isWindows() {
        return getOS() == OS.WINDOWS;
    }

    public static boolean isLinux() {
        return getOS() == OS.LINUX;
    }

    public static boolean isMac() {
        return getOS() == OS.MAC;
    }

    public static String getJavaExecutableName() {
        return isWindows() ? "java.exe" : "java";
    }

    public static String getNativeClassifierOSName() {
        if (isWindows()) {
            return "windows";
        }

        if (isMac()) {
            return "osx";
        }

        if (isLinux()) {
            return "linux";
        }

        return "windows";
    }

    public static String getAdoptiumOSName() {
        if (isWindows()) {
            return "windows";
        }

        if (isMac()) {
            return "mac";
        }

        return "linux";
    }

    public static String getAdoptiumArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase();

        if (arch.contains("aarch64") || arch.contains("arm64")) {
            return "aarch64";
        }

        if (arch.contains("x86_64") || arch.contains("amd64")) {
            return "x64";
        }

        if (arch.equals("x86") || arch.contains("i386") || arch.contains("i686")) {
            return "x32";
        }

        return "x64";
    }

    public static File getDefaultMinecraftDir() {
        String home = System.getProperty("user.home");

        if (isWindows()) {
            String appData = System.getenv("APPDATA");

            if (appData != null && !appData.trim().isEmpty()) {
                return new File(appData, ".minecraft");
            }

            return new File(home, "AppData/Roaming/.minecraft");
        }

        if (isMac()) {
            return new File(home, "Library/Application Support/minecraft");
        }

        return new File(home, ".minecraft");
    }

    public static File getLauncherDataDir() {
        String home = System.getProperty("user.home");

        if (isWindows()) {
            return new File(home, ".minecraft-launcher");
        }

        if (isMac()) {
            return new File(home, "Library/Application Support/MinecraftLauncher");
        }

        return new File(home, ".minecraft-launcher");
    }

    /**
     * Opens a folder in the desktop's file manager.
     *
     * On Linux this does not rely only on java.awt.Desktop (which is often
     * unsupported on minimal/X11 desktops). It tries the configured default
     * handler first and then a list of common file managers, including
     * Thunar/Xfce, so the "open folder" buttons work on Thunar systems.
     */
    public static void openFolder(File folder) throws Exception {
        if (folder == null) {
            return;
        }

        if (!folder.exists()) {
            folder.mkdirs();
        }

        openPath(folder, true);
    }

    /**
     * Opens a file with the default desktop application.
     */
    public static void openFile(File file) throws Exception {
        if (file == null || !file.exists()) {
            return;
        }

        openPath(file, false);
    }

    private static void openPath(File path, boolean folder) throws Exception {
        if (isLinux()) {
            if (openOnLinux(path, folder)) {
                return;
            }
        } else if (isMac()) {
            if (runCommand(new String[] { "open", path.getAbsolutePath() })) {
                return;
            }
        } else if (isWindows()) {
            String[] command = folder
                    ? new String[] { "explorer", path.getAbsolutePath() }
                    : new String[] { "explorer", "/select," + path.getAbsolutePath() };

            if (runCommand(command)) {
                return;
            }
        }

        if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()) {
            Desktop desktop = Desktop.getDesktop();

            if (desktop.isSupported(Desktop.Action.OPEN)) {
                desktop.open(path);
                return;
            }
        }

        if (isLinux()) {
            throw new Exception(
                    "No file manager found. Install Thunar, xdg-utils, Nautilus, Dolphin, Nemo or PCManFM.");
        }

        throw new Exception("Could not open " + path.getAbsolutePath());
    }

    private static boolean openOnLinux(File path, boolean folder) {
        List<String[]> candidates = new ArrayList<String[]>();
        String absolute = path.getAbsolutePath();

        boolean thunarDefault = isThunarDefaultFileManager();

        if (folder && thunarDefault) {
            candidates.add(new String[] { "thunar", absolute });
        }

        candidates.add(new String[] { "xdg-open", absolute });
        candidates.add(new String[] { "gio", "open", absolute });

        if (folder) {
            candidates.add(new String[] { "thunar", absolute });
            candidates.add(new String[] { "exo-open", "--launch", "FileManager", absolute });
            candidates.add(new String[] { "nautilus", absolute });
            candidates.add(new String[] { "nemo", absolute });
            candidates.add(new String[] { "dolphin", absolute });
            candidates.add(new String[] { "pcmanfm", absolute });
            candidates.add(new String[] { "pcmanfm-qt", absolute });
            candidates.add(new String[] { "caja", absolute });
            candidates.add(new String[] { "konqueror", absolute });
            candidates.add(new String[] { "spacefm", absolute });
        } else {
            // Files are opened by the desktop handler; Thunar stays as a last
            // resort because it shows the containing folder.
            candidates.add(new String[] { "xdg-open", absolute });
            candidates.add(new String[] { "gio", "open", absolute });
            candidates.add(new String[] { "thunar", absolute });
            candidates.add(new String[] { "dolphin", "--select", absolute });
            candidates.add(new String[] { "nautilus", "--select", absolute });
        }

        for (String[] candidate : candidates) {
            if (!isCommandAvailable(candidate[0])) {
                continue;
            }

            if (runCommand(candidate)) {
                return true;
            }
        }

        return false;
    }

    private static boolean isThunarDefaultFileManager() {
        try {
            String desktop = System.getenv("XDG_CURRENT_DESKTOP");
            String session = System.getenv("DESKTOP_SESSION");
            String combined = ((desktop == null ? "" : desktop) + " " + (session == null ? "" : session))
                    .toLowerCase(Locale.ROOT);

            if (combined.contains("xfce") || combined.contains("thunar")) {
                return true;
            }

            if (isCommandAvailable("xdg-mime")) {
                Process process = new ProcessBuilder(
                        "xdg-mime", "query", "default", "inode/directory")
                        .redirectErrorStream(true)
                        .start();

                java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(process.getInputStream()));

                StringBuilder output = new StringBuilder();
                String line;

                while ((line = reader.readLine()) != null) {
                    output.append(line);
                }

                reader.close();
                process.waitFor();

                return output.toString().toLowerCase(Locale.ROOT).contains("thunar");
            }
        } catch (Exception ignored) {
        }

        return false;
    }

    private static boolean isCommandAvailable(String command) {
        if (command == null || command.trim().isEmpty()) {
            return false;
        }

        String path = System.getenv("PATH");

        if (path == null || path.trim().isEmpty()) {
            path = "/usr/local/bin:/usr/bin:/bin";
        }

        String[] dirs = path.split(File.pathSeparator);

        for (String dir : dirs) {
            if (dir == null || dir.trim().isEmpty()) {
                continue;
            }

            File candidate = new File(dir, command);

            if (candidate.isFile() && candidate.canExecute()) {
                return true;
            }
        }

        return false;
    }

    /**
     * Starts a desktop helper command. A command that is still running after a
     * short grace period is considered successful (file managers often stay
     * alive). A quick non-zero exit means we should try the next candidate.
     */
    private static boolean runCommand(String[] command) {
        try {
            System.out.println("[Platform] Opening with: " + String.join(" ", command));

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);

            Process process = builder.start();

            try {
                boolean finished = process.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS);

                if (finished) {
                    int exit = process.exitValue();

                    if (exit != 0) {
                        System.err.println("[Platform] Command exited with code " + exit + ": " + command[0]);
                        return false;
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }

            return true;
        } catch (Exception ex) {
            System.err.println("[Platform] Could not run " + command[0] + ": " + ex.getMessage());
            return false;
        }
    }
}