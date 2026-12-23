package dev.aircrafts.runway;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.flight.FlightMath;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lag-free, tick-sliced builder that constructs a full-scale realistic widebody airport runway
 * (default 2,500 blocks straight x 35 blocks wide + 3-block shoulders = 41 blocks total)
 * and records every modified block (including cleared terrain, trees, buildings, water, sub-base,
 * and viaduct pillars) in a compact palette-indexed undo snapshot for full lossless recovery.
 */
public final class RunwayBuilder {

    private static final int SLICES_PER_TICK = 10; // ~200m/sec -> 2500m runway in ~12.5s smoothly!
    private static final int UNDO_BLOCKS_PER_TICK = 10000;
    private static final int PILLAR_INTERVAL = 25;
    private static final int MAX_PILLAR_DEPTH = 48;
    private static final int MAX_UNDO_HISTORY_PER_PLAYER = 3;

    private final AircraftsPlugin plugin;
    private final Map<UUID, BuildJob> activeJobs = new ConcurrentHashMap<>();
    private final Map<UUID, UndoJob> activeUndoJobs = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<UndoRecord>> undoHistory = new ConcurrentHashMap<>();

    public RunwayBuilder(AircraftsPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Compact palette-indexed snapshot of every block changed during a runway build
     * (12 bytes per modified block + shared BlockData palette, supporting full lossless recovery).
     */
    public static final class UndoRecord {
        private final String worldName;
        private final String description;
        private final List<BlockData> palette = new ArrayList<>();
        private final Map<BlockData, Integer> paletteIndex = new HashMap<>();
        private int[] xs;
        private short[] ys;
        private int[] zs;
        private int[] dataIds;
        private int size = 0;

        public UndoRecord(String worldName, String description, int initialCapacity) {
            this.worldName = worldName;
            this.description = description;
            int cap = Math.max(64, initialCapacity);
            this.xs = new int[cap];
            this.ys = new short[cap];
            this.zs = new int[cap];
            this.dataIds = new int[cap];
        }

        public void record(int x, int y, int z, BlockData originalData) {
            if (originalData == null) return;
            Integer idx = paletteIndex.get(originalData);
            if (idx == null) {
                BlockData cloned = originalData.clone();
                idx = palette.size();
                palette.add(cloned);
                paletteIndex.put(cloned, idx);
            }
            if (size >= xs.length) {
                int nextCap = xs.length + Math.min(xs.length, 262_144);
                xs = Arrays.copyOf(xs, nextCap);
                ys = Arrays.copyOf(ys, nextCap);
                zs = Arrays.copyOf(zs, nextCap);
                dataIds = Arrays.copyOf(dataIds, nextCap);
            }
            xs[size] = x;
            ys[size] = (short) y;
            zs[size] = z;
            dataIds[size] = idx;
            size++;
        }

        public String getWorldName() { return worldName; }
        public String getDescription() { return description; }
        public int size() { return size; }
        public int getX(int index) { return xs[index]; }
        public int getY(int index) { return ys[index]; }
        public int getZ(int index) { return zs[index]; }
        public BlockData getBlockData(int index) { return palette.get(dataIds[index]); }
    }

    private static final class BuildJob {
        final UUID playerId;
        final World world;
        final int startX;
        final int runwayY;
        final int startZ;
        final RunwayPattern.CardinalHeading heading;
        final int length;
        final int halfWidth;
        final UndoRecord undoRecord;
        int currentAlong;
        BukkitTask task;

        BuildJob(UUID playerId, World world, int startX, int runwayY, int startZ,
                 RunwayPattern.CardinalHeading heading, int length, int halfWidth, UndoRecord undoRecord) {
            this.playerId = playerId;
            this.world = world;
            this.startX = startX;
            this.runwayY = runwayY;
            this.startZ = startZ;
            this.heading = heading;
            this.length = length;
            this.halfWidth = halfWidth;
            this.undoRecord = undoRecord;
        }
    }

    private static final class UndoJob {
        final UUID playerId;
        final World world;
        final UndoRecord record;
        int cursor; // walks backwards from record.size() - 1 down to 0
        BukkitTask task;

        UndoJob(UUID playerId, World world, UndoRecord record) {
            this.playerId = playerId;
            this.world = world;
            this.record = record;
            this.cursor = record.size() - 1;
        }
    }

    /**
     * Starts building a straight realistic runway starting at the player's current position
     * and extending {@code length} blocks (default 2,500) in the cardinal direction they face.
     */
    public boolean startBuild(Player player, int requestedLength, int requestedWidth) {
        UUID uuid = player.getUniqueId();
        if (activeJobs.containsKey(uuid)) {
            player.sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("You already have a runway build in progress! Use /aircraft runway cancel or /aircraft runway undo.", NamedTextColor.YELLOW)));
            return false;
        }
        if (activeUndoJobs.containsKey(uuid)) {
            player.sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Please wait for your current runway undo to finish first!", NamedTextColor.YELLOW)));
            return false;
        }

        int length = Math.max(RunwayPattern.MIN_LENGTH, Math.min(RunwayPattern.MAX_LENGTH, requestedLength));
        int width = Math.max(RunwayPattern.MIN_WIDTH, Math.min(RunwayPattern.MAX_WIDTH, requestedWidth));
        // Ensure odd width so centerline sits cleanly at lateral = 0
        if (width % 2 == 0) {
            width++;
        }
        int halfWidth = width / 2;

        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return false;
        }

        int startX = loc.getBlockX();
        int runwayY = loc.getBlockY() - 1;
        int startZ = loc.getBlockZ();
        RunwayPattern.CardinalHeading heading = RunwayPattern.CardinalHeading.fromYaw(loc.getYaw());

        if (runwayY < world.getMinHeight() + 3 || runwayY > world.getMaxHeight() - RunwayPattern.CLEAR_HEIGHT - 2) {
            player.sendMessage(Component.text("[Runway] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot build a runway at this altitude (Y=" + runwayY + ").", NamedTextColor.RED)));
            return false;
        }

        String desc = String.format("Runway %s/%s (%dm x %dw, %s)",
                heading.startDesignation(), heading.oppositeDesignation(), length, width, heading.name());
        UndoRecord undoRecord = new UndoRecord(world.getName(), desc, Math.min(262_144, length * (width + 6) * 2));
        BuildJob job = new BuildJob(uuid, world, startX, runwayY, startZ, heading, length, halfWidth, undoRecord);
        activeJobs.put(uuid, job);

        int endX = startX + heading.forwardX() * (length - 1);
        int endZ = startZ + heading.forwardZ() * (length - 1);

        player.sendMessage(Component.text("[Runway] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(String.format("Building Runway %s/%s: %d blocks long x %d wide (+%d shoulders) heading %s (Y=%d -> %d, %d, %d)...",
                        heading.startDesignation(), heading.oppositeDesignation(),
                        length, width, RunwayPattern.SHOULDER_WIDTH * 2, heading.name(), runwayY, endX, runwayY + 1, endZ), NamedTextColor.AQUA)));
        player.sendMessage(Component.text(" Tip: ", NamedTextColor.GRAY)
                .append(Component.text("Use /aircraft runway undo anytime to unbuild and restore every affected block!", NamedTextColor.YELLOW)));

        job.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickJob(job), 1L, 1L);
        return true;
    }

    public boolean cancelBuild(Player player) {
        BuildJob job = activeJobs.remove(player.getUniqueId());
        if (job == null) {
            player.sendMessage(Component.text("[Runway] ", NamedTextColor.GRAY)
                    .append(Component.text("No active runway construction to cancel.", NamedTextColor.GRAY)));
            return false;
        }
        if (job.task != null) {
            job.task.cancel();
        }
        if (job.undoRecord.size() > 0) {
            pushUndoRecord(player.getUniqueId(), job.undoRecord);
        }
        player.sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                .append(Component.text("Runway construction cancelled at " + job.currentAlong + "/" + job.length
                        + " blocks. Use /aircraft runway undo to recover all modified blocks!", NamedTextColor.YELLOW)));
        return true;
    }

    /**
     * Undoes the player's most recent runway build (or cancels an active build and immediately
     * unbuilds it), restoring every modified surface, sub-base, support pillar, and cleared block
     * back to its exact original BlockData.
     */
    public boolean undoLastBuild(Player player) {
        UUID uuid = player.getUniqueId();
        if (activeUndoJobs.containsKey(uuid)) {
            player.sendMessage(Component.text("[Runway Undo] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("A runway undo is already in progress!", NamedTextColor.YELLOW)));
            return false;
        }

        // If a build is currently running, stop it and undo everything placed so far
        BuildJob running = activeJobs.remove(uuid);
        UndoRecord record;
        if (running != null) {
            if (running.task != null) {
                running.task.cancel();
            }
            record = running.undoRecord;
        } else {
            Deque<UndoRecord> stack = undoHistory.get(uuid);
            record = (stack != null) ? stack.pollFirst() : null;
        }

        if (record == null || record.size() == 0) {
            player.sendMessage(Component.text("[Runway Undo] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("No recent runway build found to undo!", NamedTextColor.YELLOW)));
            return false;
        }

        World world = Bukkit.getWorld(record.getWorldName());
        if (world == null) {
            player.sendMessage(Component.text("[Runway Undo] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("World '" + record.getWorldName() + "' is not loaded.", NamedTextColor.RED)));
            return false;
        }

        UndoJob undoJob = new UndoJob(uuid, world, record);
        activeUndoJobs.put(uuid, undoJob);

        player.sendMessage(Component.text("[Runway Undo] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(String.format("Unbuilding %s and recovering %,d affected blocks...",
                        record.getDescription(), record.size()), NamedTextColor.AQUA)));

        undoJob.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickUndoJob(undoJob), 1L, 1L);
        return true;
    }

    public int getUndoCount(UUID playerId) {
        Deque<UndoRecord> stack = undoHistory.get(playerId);
        int count = stack == null ? 0 : stack.size();
        if (activeJobs.containsKey(playerId)) {
            count++;
        }
        return count;
    }

    public void cancelAll() {
        for (BuildJob job : activeJobs.values()) {
            if (job.task != null) {
                job.task.cancel();
            }
        }
        activeJobs.clear();
        for (UndoJob undo : activeUndoJobs.values()) {
            if (undo.task != null) {
                undo.task.cancel();
            }
        }
        activeUndoJobs.clear();
    }

    private void pushUndoRecord(UUID playerId, UndoRecord record) {
        Deque<UndoRecord> stack = undoHistory.computeIfAbsent(playerId, k -> new ArrayDeque<>());
        stack.addFirst(record);
        while (stack.size() > MAX_UNDO_HISTORY_PER_PLAYER) {
            stack.removeLast();
        }
    }

    private void tickJob(BuildJob job) {
        int endSlice = Math.min(job.length, job.currentAlong + SLICES_PER_TICK);
        int totalHalf = job.halfWidth + RunwayPattern.SHOULDER_WIDTH;
        int midPillarLat = job.halfWidth >= 14 ? (job.halfWidth / 2) : -1;

        for (int along = job.currentAlong; along < endSlice; along++) {
            int centerX = job.startX + job.heading.forwardX() * along;
            int centerZ = job.startZ + job.heading.forwardZ() * along;
            boolean buildPillarRow = (along % PILLAR_INTERVAL == 0);

            for (int lateral = -totalHalf; lateral <= totalHalf; lateral++) {
                int bx = centerX + job.heading.rightX() * lateral;
                int bz = centerZ + job.heading.rightZ() * lateral;

                // Ensure chunk is loaded before placing blocks
                int cx = bx >> 4;
                int cz = bz >> 4;
                if (!job.world.isChunkLoaded(cx, cz)) {
                    job.world.getChunkAt(cx, cz);
                }

                // 1. Solid concrete/stone sub-base directly underneath the pavement
                Block subBase = job.world.getBlockAt(bx, job.runwayY - 1, bz);
                setBlockRecorded(subBase, Material.STONE, job.undoRecord);

                // 2. Viaduct support pillars over valleys/oceans every 25 blocks
                int absLat = Math.abs(lateral);
                if (buildPillarRow && (absLat == job.halfWidth || lateral == 0 || (midPillarLat > 0 && absLat == midPillarLat))) {
                    buildSupportPillar(job.world, bx, job.runwayY - 2, bz, job.undoRecord);
                }

                // 3. Runway surface with realistic markings & lighting
                Material surfaceMat = RunwayPattern.surfaceMaterialAt(along, lateral, job.length, job.halfWidth, job.heading);
                Block surface = job.world.getBlockAt(bx, job.runwayY, bz);
                setBlockRecorded(surface, surfaceMat, job.undoRecord);

                // 4. Optional flush carpet light lens at runwayY + 1 + clear airspace up to CLEAR_HEIGHT
                Material accent = RunwayPattern.aboveSurfaceAccentAt(along, lateral, job.length, job.halfWidth);
                for (int dy = 1; dy <= RunwayPattern.CLEAR_HEIGHT; dy++) {
                    Block above = job.world.getBlockAt(bx, job.runwayY + dy, bz);
                    Material target = (dy == 1 && accent != null) ? accent : Material.AIR;
                    setBlockRecorded(above, target, job.undoRecord);
                }
            }
        }

        job.currentAlong = endSlice;
        Player player = Bukkit.getPlayer(job.playerId);

        if (player != null && player.isOnline()) {
            double ratio = (double) job.currentAlong / job.length;
            String bar = FlightMath.progressBar(ratio, 12);
            player.sendActionBar(Component.text("[RUNWAY BUILD] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                    .append(Component.text(bar + " ", NamedTextColor.GREEN))
                    .append(Component.text(String.format("%d/%dm (%.0f%%)", job.currentAlong, job.length, ratio * 100.0),
                            NamedTextColor.WHITE)));
        }

        if (job.currentAlong >= job.length) {
            if (job.task != null) {
                job.task.cancel();
            }
            activeJobs.remove(job.playerId);
            if (job.undoRecord.size() > 0) {
                pushUndoRecord(job.playerId, job.undoRecord);
            }

            if (player != null && player.isOnline()) {
                int endX = job.startX + job.heading.forwardX() * (job.length - 1);
                int endZ = job.startZ + job.heading.forwardZ() * (job.length - 1);
                player.sendMessage(Component.text("[Runway] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text(String.format("Runway %s/%s complete! (%dm x %dw, %s | %,d blocks saved for undo)",
                                job.heading.startDesignation(), job.heading.oppositeDesignation(),
                                job.length, job.halfWidth * 2 + 1, job.heading.name(), job.undoRecord.size()), NamedTextColor.GREEN)));
                player.sendMessage(Component.text(" Start: ", NamedTextColor.GRAY)
                        .append(Component.text(String.format("(%d, %d, %d)", job.startX, job.runwayY + 1, job.startZ), NamedTextColor.WHITE))
                        .append(Component.text(" | Far End: ", NamedTextColor.GRAY))
                        .append(Component.text(String.format("(%d, %d, %d)", endX, job.runwayY + 1, endZ), NamedTextColor.AQUA)));
                if (plugin.getPluginConfig().isSoundsEnabled()) {
                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.2f);
                }
            }
        }
    }

    private void tickUndoJob(UndoJob undoJob) {
        UndoRecord rec = undoJob.record;
        int total = rec.size();
        int processedThisTick = 0;

        while (undoJob.cursor >= 0 && processedThisTick < UNDO_BLOCKS_PER_TICK) {
            int idx = undoJob.cursor--;
            int bx = rec.getX(idx);
            int by = rec.getY(idx);
            int bz = rec.getZ(idx);

            int cx = bx >> 4;
            int cz = bz >> 4;
            if (!undoJob.world.isChunkLoaded(cx, cz)) {
                undoJob.world.getChunkAt(cx, cz);
            }

            Block block = undoJob.world.getBlockAt(bx, by, bz);
            block.setBlockData(rec.getBlockData(idx), false);
            processedThisTick++;
        }

        int restoredSoFar = total - (undoJob.cursor + 1);
        Player player = Bukkit.getPlayer(undoJob.playerId);

        if (player != null && player.isOnline()) {
            double ratio = total > 0 ? (double) restoredSoFar / total : 1.0;
            String bar = FlightMath.progressBar(ratio, 12);
            player.sendActionBar(Component.text("[RUNWAY UNDO] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                    .append(Component.text(bar + " ", NamedTextColor.YELLOW))
                    .append(Component.text(String.format("%,d/%,d blocks (%.0f%%)", restoredSoFar, total, ratio * 100.0),
                            NamedTextColor.WHITE)));
        }

        if (undoJob.cursor < 0) {
            if (undoJob.task != null) {
                undoJob.task.cancel();
            }
            activeUndoJobs.remove(undoJob.playerId);

            if (player != null && player.isOnline()) {
                player.sendMessage(Component.text("[Runway Undo] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text(String.format("Unbuilt %s and restored all %,d affected blocks!",
                                rec.getDescription(), total), NamedTextColor.GREEN)));
                if (plugin.getPluginConfig().isSoundsEnabled()) {
                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.0f);
                }
            }
        }
    }

    private static void setBlockRecorded(Block block, Material target, UndoRecord undoRecord) {
        if (block.getType() == target) {
            return;
        }
        undoRecord.record(block.getX(), block.getY(), block.getZ(), block.getBlockData());
        block.setType(target, false);
    }

    private void buildSupportPillar(World world, int x, int startY, int z, UndoRecord undoRecord) {
        int minY = Math.max(world.getMinHeight(), startY - MAX_PILLAR_DEPTH);
        for (int y = startY; y >= minY; y--) {
            Block b = world.getBlockAt(x, y, z);
            if (!b.isPassable() && !b.isLiquid() && b.getType().isSolid()) {
                break;
            }
            setBlockRecorded(b, Material.STONE_BRICKS, undoRecord);
        }
    }
}
