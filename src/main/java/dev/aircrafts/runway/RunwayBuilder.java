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
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lag-free, tick-sliced builder that constructs a full-scale realistic airport runway
 * (default 2000 blocks straight) with asphalt pavement, paved shoulders, blast-pad chevrons,
 * piano-key thresholds, runway numbers, aiming/touchdown markings, dashed centerline,
 * recessed lights, PAPI lights, airspace clearance, and support pillars over valleys/water.
 */
public final class RunwayBuilder {

    private static final int SLICES_PER_TICK = 12; // ~240 blocks/sec -> 2000 blocks in ~8.3s smoothly!
    private static final int PILLAR_INTERVAL = 25;
    private static final int MAX_PILLAR_DEPTH = 48;

    private final AircraftsPlugin plugin;
    private final Map<UUID, BuildJob> activeJobs = new ConcurrentHashMap<>();

    public RunwayBuilder(AircraftsPlugin plugin) {
        this.plugin = plugin;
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
        int currentAlong;
        BukkitTask task;

        BuildJob(UUID playerId, World world, int startX, int runwayY, int startZ,
                 RunwayPattern.CardinalHeading heading, int length, int halfWidth) {
            this.playerId = playerId;
            this.world = world;
            this.startX = startX;
            this.runwayY = runwayY;
            this.startZ = startZ;
            this.heading = heading;
            this.length = length;
            this.halfWidth = halfWidth;
        }
    }

    /**
     * Starts building a straight realistic runway starting at the player's current position
     * and extending {@code length} blocks (default 2000) in the cardinal direction they face.
     */
    public boolean startBuild(Player player, int requestedLength, int requestedWidth) {
        UUID uuid = player.getUniqueId();
        if (activeJobs.containsKey(uuid)) {
            player.sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("You already have a runway build in progress! Use /aircraft runway cancel to stop it.", NamedTextColor.YELLOW)));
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

        BuildJob job = new BuildJob(uuid, world, startX, runwayY, startZ, heading, length, halfWidth);
        activeJobs.put(uuid, job);

        int endX = startX + heading.forwardX() * (length - 1);
        int endZ = startZ + heading.forwardZ() * (length - 1);

        player.sendMessage(Component.text("[Runway] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(String.format("Building Runway %s/%s: %d blocks long x %d wide heading %s (Y=%d -> %d, %d, %d)...",
                        heading.startDesignation(), heading.oppositeDesignation(),
                        length, width, heading.name(), runwayY, endX, runwayY + 1, endZ), NamedTextColor.AQUA)));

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
        player.sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                .append(Component.text("Runway construction cancelled at " + job.currentAlong + "/" + job.length + " blocks.", NamedTextColor.YELLOW)));
        return true;
    }

    public void cancelAll() {
        for (BuildJob job : activeJobs.values()) {
            if (job.task != null) {
                job.task.cancel();
            }
        }
        activeJobs.clear();
    }

    private void tickJob(BuildJob job) {
        int endSlice = Math.min(job.length, job.currentAlong + SLICES_PER_TICK);
        int totalHalf = job.halfWidth + RunwayPattern.SHOULDER_WIDTH;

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
                if (subBase.getType() != Material.STONE) {
                    subBase.setType(Material.STONE, false);
                }

                // 2. Viaduct support pillars over valleys/oceans on runway edges every 25 blocks
                if (buildPillarRow && (Math.abs(lateral) == job.halfWidth || lateral == 0)) {
                    buildSupportPillar(job.world, bx, job.runwayY - 2, bz);
                }

                // 3. Runway surface with realistic markings & lighting
                Material surfaceMat = RunwayPattern.surfaceMaterialAt(along, lateral, job.length, job.halfWidth, job.heading);
                Block surface = job.world.getBlockAt(bx, job.runwayY, bz);
                if (surface.getType() != surfaceMat) {
                    surface.setType(surfaceMat, false);
                }

                // 4. Optional flush carpet light lens at runwayY + 1 + clear airspace up to CLEAR_HEIGHT
                Material accent = RunwayPattern.aboveSurfaceAccentAt(along, lateral, job.length, job.halfWidth);
                for (int dy = 1; dy <= RunwayPattern.CLEAR_HEIGHT; dy++) {
                    Block above = job.world.getBlockAt(bx, job.runwayY + dy, bz);
                    Material target = (dy == 1 && accent != null) ? accent : Material.AIR;
                    if (above.getType() != target) {
                        above.setType(target, false);
                    }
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

            if (player != null && player.isOnline()) {
                int endX = job.startX + job.heading.forwardX() * (job.length - 1);
                int endZ = job.startZ + job.heading.forwardZ() * (job.length - 1);
                player.sendMessage(Component.text("[Runway] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text(String.format("Runway %s/%s complete! (%d blocks straight, %s)",
                                job.heading.startDesignation(), job.heading.oppositeDesignation(),
                                job.length, job.heading.name()), NamedTextColor.GREEN)));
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

    private void buildSupportPillar(World world, int x, int startY, int z) {
        int minY = Math.max(world.getMinHeight(), startY - MAX_PILLAR_DEPTH);
        for (int y = startY; y >= minY; y--) {
            Block b = world.getBlockAt(x, y, z);
            if (!b.isPassable() && !b.isLiquid() && b.getType().isSolid()) {
                break;
            }
            b.setType(Material.STONE_BRICKS, false);
        }
    }
}
