package launcher;

public class Instance {
    public String name;
    public String username;
    public String version;
    public String type;
    public int ram;
    public String gameDirPath;
    public String icon;
    public String notes;

    public long lastPlayedAt;
    public long totalPlayTimeSeconds;

    public String customClientJarPath;
    public String jvmArgs;

    /** Per-instance Java override. 0 means automatic selection. */
    public int javaMajorVersion;

    /** Per-instance custom java executable. Empty means use managed/automatic runtime. */
    public String javaPath;

    /** Custom image icon stored inside the instance folder (icon.png). */
    public String iconImagePath;

    /** Loader version (Fabric/Quilt/Forge/NeoForge) when imported from a modpack. */
    public String loaderVersion;

    /**
     * Clean Minecraft version of the instance. When a loader profile is
     * installed, {@link #version} holds the profile id instead, so this keeps
     * the plain version available for filtering mods.
     */
    public String baseVersion;

    /** Modpack origin metadata. */
    public String modpackSource;
    public String modpackId;
    public String modpackVersionId;

    public Instance() {
        this.icon = "🌱";
        this.notes = "";
        this.customClientJarPath = "";
        this.jvmArgs = "";
        this.javaMajorVersion = 0;
        this.javaPath = "";
        this.iconImagePath = "";
        this.loaderVersion = "";
        this.baseVersion = "";
        this.modpackSource = "";
        this.modpackId = "";
        this.modpackVersionId = "";
    }

    public Instance(String name, String username, String version, String type, int ram, String gameDirPath) {
        this();
        this.name = name;
        this.username = username;
        this.version = version;
        this.type = type;
        this.ram = ram;
        this.gameDirPath = gameDirPath;
    }

    public boolean hasCustomJava() {
        return (javaPath != null && !javaPath.trim().isEmpty()) || javaMajorVersion > 0;
    }

    @Override
    public String toString() {
        if (name != null && !name.trim().isEmpty()) {
            return name;
        }

        return "Instance";
    }
}