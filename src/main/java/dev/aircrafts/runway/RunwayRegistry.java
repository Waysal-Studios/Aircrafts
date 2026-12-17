package dev.aircrafts.runway;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.flight.FlightMath;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages player-placed Runway Start/End marker blocks ({@code /aircraft block}),
 * persists saved runways to {@code runways.yml}, and detects nearby runways
 * for Autopilot-assisted takeoff and ILS Auto-Landing.
 */
public final class RunwayRegistry {

    public static final String TYPE_START = "START";
    public static final String TYPE_END = "END";
    public static final Material START_BLOCK_MATERIAL = Material.LIME_GLAZED_TERRACOTTA;
    public static final Material END_BLOCK_MATERIAL = Material.RED_GLAZED_TERRACOTTA;

    public record NearbyRunwayMatch(SavedRunway runway, boolean reverse) {}

    public record BlockMarkerMatch(SavedRunway runway, boolean isStart) {}

    private final AircraftsPlugin plugin;
    private final File storageFile;
    private final NamespacedKey markerTypeKey;
    private final NamespacedKey markerNameKey;
    private final NamespacedKey markerRoleKey;
    // Keyed by lowercase runway name for case-insensitive lookups
    private final Map<String, SavedRunway> runways = new ConcurrentHashMap<>();

    public RunwayRegistry(AircraftsPlugin plugin) {
        this.plugin = plugin;
        this.storageFile = new File(plugin.getDataFolder(), "runways.yml");
        this.markerTypeKey = new NamespacedKey(plugin, "runway_marker_type");
        this.markerNameKey = new NamespacedKey(plugin, "runway_marker_name");
        this.markerRoleKey = new NamespacedKey(plugin, "runway_marker_role");
    }

    /**
     * Resolves any legacy {@code plugins/ElytraFly/runways.yml} file for one-time migration import
     * into Aircrafts' own {@code plugins/Aircrafts/runways.yml} folder.
     */
    public File resolveLegacyElytraFlyRunwaysFile() {
        File pluginsDir = plugin.getDataFolder().getParentFile();
        if (pluginsDir != null) {
            File efFile = new File(new File(pluginsDir, "ElytraFly"), "runways.yml");
            if (efFile.isFile()) {
                return efFile;
            }
        }
        return null;
    }

    /**
     * Loads runways from {@code plugins/Aircrafts/runways.yml}, and automatically imports any
     * missing runways from legacy {@code plugins/ElytraFly/runways.yml} into Aircrafts' own folder!
     */
    public void loadAll() {
        runways.clear();
        if (storageFile.exists()) {
            runways.putAll(readRunwaysFromFile(storageFile));
        }

        int imported = importFromLegacyElytraFly();
        if (imported > 0) {
            plugin.getLogger().info("Imported " + imported
                    + " runway(s) from legacy ElytraFly into plugins/Aircrafts/runways.yml!");
        }
    }

    /**
     * Imports any runways from {@code plugins/ElytraFly/runways.yml} (if present) directly into
     * Aircrafts' own {@code plugins/Aircrafts/runways.yml} and returns how many new runways were imported.
     */
    public int importFromLegacyElytraFly() {
        File efFile = resolveLegacyElytraFlyRunwaysFile();
        if (efFile == null || !efFile.exists()) {
            return 0;
        }
        Map<String, SavedRunway> legacy = readRunwaysFromFile(efFile);
        int added = 0;
        for (Map.Entry<String, SavedRunway> entry : legacy.entrySet()) {
            if (!runways.containsKey(entry.getKey())) {
                runways.put(entry.getKey(), entry.getValue());
                added++;
            }
        }
        if (added > 0 || !storageFile.exists()) {
            saveAll();
        }
        return added;
    }

    public void saveAll() {
        writeRunwaysToFile(storageFile, runways.values());
    }

    public static Map<String, SavedRunway> readRunwaysFromFile(File file) {
        Map<String, SavedRunway> map = new LinkedHashMap<>();
        if (file == null || !file.exists()) {
            return map;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("runways");
        if (section == null) {
            return map;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(key);
            if (s == null) continue;
            String name = s.getString("name", key);
            String world = s.getString("world", "world");
            RunwayType rwyType = RunwayType.parseOrDefault(s.getString("type", "BOTH"), RunwayType.BOTH);
            boolean hasStart = s.getBoolean("hasStart", false);
            double sx = s.getDouble("start.x", 0.0);
            double sy = s.getDouble("start.y", 64.0);
            double sz = s.getDouble("start.z", 0.0);
            boolean hasEnd = s.getBoolean("hasEnd", false);
            double ex = s.getDouble("end.x", 0.0);
            double ey = s.getDouble("end.y", 64.0);
            double ez = s.getDouble("end.z", 0.0);
            SavedRunway rwy = new SavedRunway(name, world, rwyType, hasStart, sx, sy, sz, hasEnd, ex, ey, ez);
            map.put(normalizeKey(name), rwy);
        }
        return map;
    }

    public static boolean writeRunwaysToFile(File file, Collection<SavedRunway> list) {
        if (file == null) return false;
        if (file.getParentFile() != null && !file.getParentFile().exists()) {
            file.getParentFile().mkdirs();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (SavedRunway rwy : list) {
            String path = "runways." + sanitizeYamlKey(rwy.getName());
            yaml.set(path + ".name", rwy.getName());
            yaml.set(path + ".world", rwy.getWorldName());
            yaml.set(path + ".type", rwy.getType().name());
            yaml.set(path + ".hasStart", rwy.hasStart());
            if (rwy.hasStart()) {
                yaml.set(path + ".start.x", rwy.getStartX());
                yaml.set(path + ".start.y", rwy.getStartY());
                yaml.set(path + ".start.z", rwy.getStartZ());
            }
            yaml.set(path + ".hasEnd", rwy.hasEnd());
            if (rwy.hasEnd()) {
                yaml.set(path + ".end.x", rwy.getEndX());
                yaml.set(path + ".end.y", rwy.getEndY());
                yaml.set(path + ".end.z", rwy.getEndZ());
            }
        }
        try {
            yaml.save(file);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    public static String normalizeKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static String sanitizeYamlKey(String name) {
        return normalizeKey(name).replaceAll("[^a-z0-9_-]", "_");
    }

    /**
     * Generates a clean default runway name if the player did not specify one.
     */
    public String nextDefaultRunwayName() {
        int i = 1;
        while (runways.containsKey("runway-" + i)) {
            i++;
        }
        return "Runway-" + i;
    }

    // -------------------------------------------------------------------------
    // Runway Start & End Marker Block Items (/aircraft block [name])
    // -------------------------------------------------------------------------

    public ItemStack createRunwayMarkerBlock(boolean isStart, String runwayName) {
        return createRunwayMarkerBlock(isStart, runwayName, RunwayType.BOTH);
    }

    public ItemStack createRunwayMarkerBlock(boolean isStart, String runwayName, RunwayType role) {
        RunwayType effectiveRole = role == null ? RunwayType.BOTH : role;
        String cleanName = (runwayName == null || runwayName.isBlank()) ? nextDefaultRunwayName() : runwayName.trim();
        Material mat = isStart ? START_BLOCK_MATERIAL : END_BLOCK_MATERIAL;
        ItemStack item = ItemStack.of(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            String roleText = isStart ? "Runway START Block" : "Runway END Block";
            NamedTextColor color = isStart ? NamedTextColor.GREEN : NamedTextColor.RED;
            meta.displayName(Component.text(cleanName + " (" + (isStart ? "START" : "END") + ")", color, TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text(roleText + " for: ", NamedTextColor.GRAY)
                            .append(Component.text(cleanName, NamedTextColor.WHITE))
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("Role: ", NamedTextColor.GRAY)
                            .append(Component.text(effectiveRole.getDisplayName(), NamedTextColor.AQUA))
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text(isStart
                                    ? "Place at the START threshold of your runway."
                                    : "Place at the END threshold of your runway.", NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("Tip: Rename in an Anvil or right-click after placing to configure!", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false)
            ));
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(markerTypeKey, PersistentDataType.STRING, isStart ? TYPE_START : TYPE_END);
            pdc.set(markerNameKey, PersistentDataType.STRING, cleanName);
            pdc.set(markerRoleKey, PersistentDataType.STRING, effectiveRole.name());
            item.setItemMeta(meta);
        }
        return item;
    }

    public void giveRunwayBlockPair(Player player, String requestedName) {
        giveRunwayBlockPair(player, requestedName, RunwayType.BOTH);
    }

    /**
     * Gives the player both Runway Start and Runway End marker blocks with the given role.
     */
    public void giveRunwayBlockPair(Player player, String requestedName, RunwayType role) {
        RunwayType effectiveRole = role == null ? RunwayType.BOTH : role;
        String name = (requestedName == null || requestedName.isBlank()) ? nextDefaultRunwayName() : requestedName.trim();
        ItemStack startBlock = createRunwayMarkerBlock(true, name, effectiveRole);
        ItemStack endBlock = createRunwayMarkerBlock(false, name, effectiveRole);
        player.getInventory().addItem(startBlock, endBlock);

        player.sendMessage(Component.text("[Runway Blocks] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text("Received ", NamedTextColor.WHITE))
                .append(Component.text("START", NamedTextColor.GREEN, TextDecoration.BOLD))
                .append(Component.text(" and ", NamedTextColor.WHITE))
                .append(Component.text("END", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text(" blocks for '", NamedTextColor.WHITE))
                .append(Component.text(name, NamedTextColor.AQUA, TextDecoration.BOLD))
                .append(Component.text("' [" + effectiveRole.getDisplayName() + "]! Place them at both ends of your runway.", NamedTextColor.GRAY)));
    }

    public RunwayType resolveMarkerRole(ItemStack item) {
        if (item == null || item.getType().isAir()) return RunwayType.BOTH;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return RunwayType.BOTH;
        String raw = meta.getPersistentDataContainer().get(markerRoleKey, PersistentDataType.STRING);
        return RunwayType.parseOrDefault(raw, RunwayType.BOTH);
    }

    public String getMarkerType(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        return meta.getPersistentDataContainer().get(markerTypeKey, PersistentDataType.STRING);
    }

    /**
     * Resolves the runway name from a marker block item, respecting Anvil renames!
     */
    public String resolveMarkerName(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;

        String pdcName = meta.getPersistentDataContainer().get(markerNameKey, PersistentDataType.STRING);
        Component display = meta.displayName();
        if (display != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(display).trim();
            // Strip default "(START)" / "(END)" suffix if present, otherwise use exact Anvil custom name!
            String stripped = plain
                    .replaceAll("\\s*\\((START|END)\\)\\s*$", "")
                    .trim();
            if (!stripped.isBlank()) {
                return stripped;
            }
        }
        return (pdcName == null || pdcName.isBlank()) ? nextDefaultRunwayName() : pdcName.trim();
    }

    // -------------------------------------------------------------------------
    // CRUD & Spatial Queries
    // -------------------------------------------------------------------------

    public SavedRunway setMarker(String runwayName, boolean isStart, Location blockLoc) {
        return setMarker(runwayName, isStart, blockLoc, RunwayType.BOTH);
    }

    public SavedRunway setMarker(String runwayName, boolean isStart, Location blockLoc, RunwayType role) {
        World world = blockLoc.getWorld();
        String worldName = world != null ? world.getName() : "world";
        // Store center of placed block's top surface (x + 0.5, y + 1.0, z + 0.5)
        double x = blockLoc.getBlockX() + 0.5;
        double y = blockLoc.getBlockY() + 1.0;
        double z = blockLoc.getBlockZ() + 0.5;

        String key = normalizeKey(runwayName);
        SavedRunway existing = runways.get(key);
        SavedRunway updated;
        if (existing == null || !existing.getWorldName().equals(worldName)) {
            RunwayType effectiveRole = role == null ? RunwayType.BOTH : role;
            updated = isStart
                    ? new SavedRunway(runwayName.trim(), worldName, effectiveRole, true, x, y, z, false, 0, 0, 0)
                    : new SavedRunway(runwayName.trim(), worldName, effectiveRole, false, 0, 0, 0, true, x, y, z);
        } else {
            updated = isStart
                    ? existing.withStart(worldName, x, y, z)
                    : existing.withEnd(worldName, x, y, z);
            if (role != null && role != RunwayType.BOTH && existing.getType() == RunwayType.BOTH) {
                updated = updated.withType(role);
            }
        }

        runways.put(key, updated);
        saveAll();
        return updated;
    }

    public boolean setRunwayType(String name, RunwayType newType) {
        if (name == null || newType == null) return false;
        String key = normalizeKey(name);
        SavedRunway existing = runways.get(key);
        if (existing == null) return false;
        runways.put(key, existing.withType(newType));
        saveAll();
        return true;
    }

    public Optional<BlockMarkerMatch> findMarkerAtBlock(Location blockLoc) {
        if (blockLoc == null || blockLoc.getWorld() == null) return Optional.empty();
        String worldName = blockLoc.getWorld().getName();
        int bx = blockLoc.getBlockX();
        int by = blockLoc.getBlockY();
        int bz = blockLoc.getBlockZ();

        for (SavedRunway rwy : runways.values()) {
            if (!rwy.getWorldName().equals(worldName)) continue;
            if (rwy.hasStart()
                    && (int) Math.floor(rwy.getStartX()) == bx
                    && (int) Math.floor(rwy.getStartY() - 1.0) == by
                    && (int) Math.floor(rwy.getStartZ()) == bz) {
                return Optional.of(new BlockMarkerMatch(rwy, true));
            }
            if (rwy.hasEnd()
                    && (int) Math.floor(rwy.getEndX()) == bx
                    && (int) Math.floor(rwy.getEndY() - 1.0) == by
                    && (int) Math.floor(rwy.getEndZ()) == bz) {
                return Optional.of(new BlockMarkerMatch(rwy, false));
            }
        }
        return Optional.empty();
    }

    public Optional<BlockMarkerMatch> removeMarkerAtBlock(Location blockLoc) {
        Optional<BlockMarkerMatch> matchOpt = findMarkerAtBlock(blockLoc);
        if (matchOpt.isEmpty()) return Optional.empty();

        BlockMarkerMatch match = matchOpt.get();
        SavedRunway rwy = match.runway();
        String key = normalizeKey(rwy.getName());
        SavedRunway updated = match.isStart() ? rwy.withoutStart() : rwy.withoutEnd();
        if (!updated.hasStart() && !updated.hasEnd()) {
            runways.remove(key);
        } else {
            runways.put(key, updated);
        }
        saveAll();
        return matchOpt;
    }

    public boolean renameRunway(String oldName, String newName) {
        if (oldName == null || newName == null || newName.isBlank()) {
            return false;
        }
        String oldKey = normalizeKey(oldName);
        String newKey = normalizeKey(newName);
        SavedRunway existing = runways.get(oldKey);
        if (existing == null) {
            return false;
        }
        if (!oldKey.equals(newKey) && runways.containsKey(newKey)) {
            return false;
        }
        runways.remove(oldKey);
        runways.put(newKey, existing.withName(newName.trim()));
        saveAll();
        return true;
    }

    public boolean deleteRunway(String name) {
        SavedRunway removed = runways.remove(normalizeKey(name));
        if (removed != null) {
            saveAll();
            return true;
        }
        return false;
    }

    public Optional<SavedRunway> getRunway(String name) {
        if (name == null) return Optional.empty();
        return Optional.ofNullable(runways.get(normalizeKey(name)));
    }

    public Collection<SavedRunway> getAllRunways() {
        return runways.values();
    }

    public List<SavedRunway> getCompleteRunwaysInWorld(String worldName) {
        List<SavedRunway> result = new ArrayList<>();
        for (SavedRunway rwy : runways.values()) {
            if (rwy.isComplete() && (worldName == null || rwy.getWorldName().equals(worldName))) {
                result.add(rwy);
            }
        }
        result.sort(Comparator.comparing(SavedRunway::getName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public List<SavedRunway> getTakeoffRunwaysInWorld(String worldName) {
        return getCompleteRunwaysInWorld(worldName).stream().filter(SavedRunway::allowsTakeoff).toList();
    }

    public List<SavedRunway> getLandingRunwaysInWorld(String worldName) {
        return getCompleteRunwaysInWorld(worldName).stream().filter(SavedRunway::allowsLanding).toList();
    }

    /**
     * Checks if a player at {@code loc} is positioned near the entry/start zone of a specific saved runway.
     */
    public boolean isAtRunwayTakeoffZone(Location loc, SavedRunway rwy, boolean reverse) {
        if (loc == null || loc.getWorld() == null || rwy == null || !rwy.isComplete()) return false;
        if (!rwy.getWorldName().equals(loc.getWorld().getName())) return false;
        double entryX = rwy.getEntryX(reverse);
        double entryY = rwy.getEntryY(reverse);
        double entryZ = rwy.getEntryZ(reverse);
        float yaw = rwy.getHeadingYaw(reverse);
        if (Math.abs(loc.getY() - entryY) > 4.0) return false;
        double along = FlightMath.alongTrackDistance(entryX, entryZ, yaw, loc.getX(), loc.getZ());
        double drift = FlightMath.lateralCenterlineDrift(entryX, entryZ, yaw, loc.getX(), loc.getZ());
        return along >= -30.0 && along <= rwy.getLength() * 0.40 && drift <= 22.0;
    }

    /**
     * Finds a complete saved runway allowing takeoff if the player is standing near either
     * threshold and facing roughly down the runway.
     */
    public Optional<NearbyRunwayMatch> findTakeoffRunwayAt(Location loc) {
        if (loc == null || loc.getWorld() == null) return Optional.empty();
        String worldName = loc.getWorld().getName();
        NearbyRunwayMatch best = null;
        double bestScore = Double.MAX_VALUE;

        for (SavedRunway rwy : runways.values()) {
            if (!rwy.isComplete() || !rwy.allowsTakeoff() || !rwy.getWorldName().equals(worldName)) continue;

            for (boolean reverse : new boolean[]{false, true}) {
                double entryX = rwy.getEntryX(reverse);
                double entryY = rwy.getEntryY(reverse);
                double entryZ = rwy.getEntryZ(reverse);
                float yaw = rwy.getHeadingYaw(reverse);

                // Must be at approximately runway elevation (+/- 3 blocks)
                if (Math.abs(loc.getY() - entryY) > 3.5) continue;

                double along = FlightMath.alongTrackDistance(entryX, entryZ, yaw, loc.getX(), loc.getZ());
                double drift = FlightMath.lateralCenterlineDrift(entryX, entryZ, yaw, loc.getX(), loc.getZ());

                // Player is near threshold or anywhere in the first 35% of the runway within 18m of centerline
                if (along >= -25.0 && along <= rwy.getLength() * 0.35 && drift <= 18.0) {
                    double yawDelta = Math.abs(FlightMath.normalizeAngleDelta(yaw, loc.getYaw()));
                    if (yawDelta <= 65.0) {
                        double score = drift * 2.0 + Math.abs(along) * 0.2 + yawDelta;
                        if (score < bestScore) {
                            bestScore = score;
                            best = new NearbyRunwayMatch(rwy, reverse);
                        }
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }
}
