package dev.aircrafts.integration;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.config.AircraftsConfig;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Packages the bundled Boeing 787 Dreamliner 3D model, texture, and GPWS audio into
 * {@code Aircrafts-Boeing787.zip}, pushes it into ResourcePackManager's {@code mixer/}
 * (merger) folder, and automatically triggers {@code /rspm reload} on first launch
 * (or whenever the bundled pack updates).
 */
public final class AircraftResourcePackInstaller {

    public static final String PACK_FILE_NAME = "Aircrafts-Boeing787.zip";
    public static final String GPWS_SOUND_KEY = "aircrafts:gpws.terrain_pull_up";
    public static final String MODEL_KEY_GROUND = "boeing_787_ground";
    public static final String MODEL_KEY_AIRBORNE = "boeing_787_airborne";
    private static final String HASH_MARKER_FILE = ".rpm-pushed-hash";

    public static final List<String> PACK_ENTRIES = List.of(
            "pack.mcmeta",
            "assets/aircrafts/sounds.json",
            "assets/aircrafts/sounds/gpws/terrain_pull_up.ogg",
            "assets/aircrafts/font/hud.json",
            "assets/aircrafts/items/boeing_787_ground.json",
            "assets/aircrafts/items/boeing_787_airborne.json",
            "assets/aircrafts/items/oil_fuel.json",
            "assets/aircrafts/items/throttle_up.json",
            "assets/aircrafts/items/throttle_down.json",
            "assets/aircrafts/items/gear_lever.json",
            "assets/aircrafts/items/cockpit_mfd.json",
            "assets/aircrafts/items/pilot_flight_bag.json",
            "assets/aircrafts/items/exit_cockpit.json",
            "assets/aircrafts/models/item/boeing_787_ground.json",
            "assets/aircrafts/models/item/boeing_787_airborne.json",
            "assets/aircrafts/models/item/oil_fuel.json",
            "assets/aircrafts/models/item/throttle_up.json",
            "assets/aircrafts/models/item/throttle_down.json",
            "assets/aircrafts/models/item/gear_lever.json",
            "assets/aircrafts/models/item/cockpit_mfd.json",
            "assets/aircrafts/models/item/pilot_flight_bag.json",
            "assets/aircrafts/models/item/exit_cockpit.json",
            "assets/aircrafts/textures/item/boeing_787.png",
            "assets/aircrafts/textures/item/oil_fuel.png",
            "assets/aircrafts/textures/item/throttle_up.png",
            "assets/aircrafts/textures/item/throttle_down.png",
            "assets/aircrafts/textures/item/gear_lever.png",
            "assets/aircrafts/textures/item/cockpit_mfd.png",
            "assets/aircrafts/textures/item/pilot_flight_bag.png",
            "assets/aircrafts/textures/item/exit_cockpit.png",
            "assets/aircrafts/textures/font/icon_787_badge.png",
            "assets/aircrafts/textures/font/icon_speed.png",
            "assets/aircrafts/textures/font/icon_altitude.png",
            "assets/aircrafts/textures/font/icon_compass.png",
            "assets/aircrafts/textures/font/icon_engine.png",
            "assets/aircrafts/textures/font/icon_gear.png",
            "assets/aircrafts/textures/font/icon_fuel.png",
            "assets/aircrafts/textures/font/icon_autopilot.png",
            "assets/aircrafts/textures/font/icon_warning.png",
            "assets/aircrafts/textures/font/icon_airport.png",
            "assets/aircrafts/textures/font/bar_cyan.png",
            "assets/aircrafts/textures/font/bar_green.png",
            "assets/aircrafts/textures/font/bar_amber.png",
            "assets/aircrafts/textures/font/bar_empty.png"
    );

    public record PushResult(boolean pushed, boolean triggeredReload, Path targetPath, String message) {}

    private final AircraftsPlugin plugin;

    public AircraftResourcePackInstaller(AircraftsPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Builds the deterministic {@code Aircrafts-Boeing787.zip} resource pack bytes from classpath resources.
     */
    public static byte[] buildResourcePackZipBytes(ClassLoader classLoader) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(160 * 1024);
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (String entryPath : PACK_ENTRIES) {
                String resourcePath = "resourcepack/" + entryPath;
                try (InputStream in = classLoader.getResourceAsStream(resourcePath)) {
                    if (in == null) {
                        throw new IOException("Missing bundled resource pack entry: " + resourcePath);
                    }
                    ZipEntry ze = new ZipEntry(entryPath);
                    ze.setTime(0L);
                    zos.putNextEntry(ze);
                    in.transferTo(zos);
                    zos.closeEntry();
                }
            }
        }
        return baos.toByteArray();
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public PushResult installOnStartup() {
        AircraftsConfig config = plugin.getPluginConfig();
        if (!config.isRpmAutoPush()) {
            return new PushResult(false, false, null, "ResourcePackManager auto-push is disabled in config.");
        }
        return pushToResourcePackManager(false);
    }

    public PushResult pushToResourcePackManager(boolean forceReload) {
        AircraftsConfig config = plugin.getPluginConfig();
        try {
            byte[] zipBytes = buildResourcePackZipBytes(plugin.getClass().getClassLoader());
            String packHash = sha256Hex(zipBytes);

            // Always export a local reference copy into plugins/Aircrafts/Aircrafts-Boeing787.zip
            Path dataDir = plugin.getDataFolder().toPath();
            Files.createDirectories(dataDir);
            writeAtomically(dataDir.resolve(PACK_FILE_NAME), zipBytes);

            Path mixerDir = resolveRpmMixerDirectory(config);
            Plugin rpmPlugin = Bukkit.getPluginManager().getPlugin("ResourcePackManager");
            boolean rpmDetected = (rpmPlugin != null)
                    || Files.isDirectory(mixerDir)
                    || (mixerDir.getParent() != null && Files.isDirectory(mixerDir.getParent()));

            if (!rpmDetected) {
                plugin.getLogger().info("ResourcePackManager not detected. Saved Boeing 787 resource pack to "
                        + dataDir.resolve(PACK_FILE_NAME) + " (install ResourcePackManager for automatic push/reload).");
                return new PushResult(false, false, dataDir.resolve(PACK_FILE_NAME),
                        "ResourcePackManager not found; pack saved to plugins/Aircrafts/" + PACK_FILE_NAME);
            }

            Files.createDirectories(mixerDir);
            Path targetZip = mixerDir.resolve(PACK_FILE_NAME);
            Path hashMarker = dataDir.resolve(HASH_MARKER_FILE);

            String previousHash = Files.exists(hashMarker)
                    ? Files.readString(hashMarker, StandardCharsets.UTF_8).trim()
                    : "";

            boolean firstLaunchOrChanged = forceReload
                    || !Files.exists(targetZip)
                    || !packHash.equalsIgnoreCase(previousHash);

            if (!firstLaunchOrChanged) {
                plugin.getLogger().info("Boeing 787 resource pack already up to date in " + targetZip);
                return new PushResult(false, false, targetZip,
                        "Boeing 787 resource pack already up to date in ResourcePackManager.");
            }

            writeAtomically(targetZip, zipBytes);
            Files.writeString(hashMarker, packHash, StandardCharsets.UTF_8);

            boolean reloadScheduled = false;
            String reloadCmd = config.getRpmReloadCommand();
            if (reloadCmd != null && !reloadCmd.isBlank() && rpmPlugin != null && rpmPlugin.isEnabled()) {
                long delayTicks = forceReload ? 5L : config.getRpmReloadDelayTicks();
                String cleanCmd = reloadCmd.startsWith("/") ? reloadCmd.substring(1) : reloadCmd;
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    plugin.getLogger().info("Auto-reloading ResourcePackManager via '/" + cleanCmd + "' for Boeing 787 pack...");
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cleanCmd);
                }, delayTicks);
                reloadScheduled = true;
            } else if (rpmPlugin == null) {
                plugin.getLogger().info("Pushed " + PACK_FILE_NAME + " to " + targetZip
                        + " (ResourcePackManager not enabled yet; will be merged on RPM startup).");
            }

            String summary = reloadScheduled
                    ? "Pushed " + PACK_FILE_NAME + " to " + targetZip + " and triggered /" + reloadCmd + "!"
                    : "Pushed " + PACK_FILE_NAME + " to " + targetZip + "!";
            plugin.getLogger().info(summary);
            return new PushResult(true, reloadScheduled, targetZip, summary);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to package/push Boeing 787 resource pack", ex);
            return new PushResult(false, false, null, "Failed: " + ex.getMessage());
        }
    }

    private Path resolveRpmMixerDirectory(AircraftsConfig config) {
        String configured = config.getRpmMixerFolder();
        if (configured != null && !configured.isBlank() && !configured.equalsIgnoreCase("auto")) {
            Path p = Path.of(configured);
            return p.isAbsolute() ? p : plugin.getDataFolder().toPath().resolve(p).normalize();
        }
        Plugin rpmPlugin = Bukkit.getPluginManager().getPlugin("ResourcePackManager");
        if (rpmPlugin != null) {
            return rpmPlugin.getDataFolder().toPath().resolve("mixer");
        }
        return plugin.getDataFolder().toPath().getParent().resolve("ResourcePackManager").resolve("mixer");
    }

    private static void writeAtomically(Path target, byte[] data) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.write(tmp, data);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
