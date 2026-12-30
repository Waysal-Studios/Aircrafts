package dev.aircrafts.airport;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.integration.AircraftBlueMapBridge;
import dev.aircrafts.runway.RunwayPattern;
import dev.aircrafts.runway.RunwayRegistry;
import dev.aircrafts.runway.SavedRunway;
import net.kyori.adventure.bossbar.BossBar;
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

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Tick-sliced, lag-free International Airport Builder featuring:
 * <ul>
 *   <li>BlueMap preview BEFORE building (works even when live BlueMap aircraft tracking is disabled)</li>
 *   <li>3 full-scale 4,000m runways (2 parallel + 1 crosswind) auto-registered with airport name & ICAO codes</li>
 *   <li>Complete airport infrastructure: Grand Passenger Terminal + 6 Jetbridges, 48m ATC Tower,
 *       2 Widebody Maintenance Hangars, Concrete Apron, Parallel & High-Speed Taxiways, Fuel Farm, ARFF Fire Station</li>
 *   <li>Optional overhead mountain/terrain clearing ({@code clearAbove})</li>
 *   <li>Disk-backed GZIP Undo AND Redo with 100% original block restoration</li>
 * </ul>
 */
public final class AirportBuilder {

    private static final long TICK_BUDGET_NANOS = 11_000_000L; // ~11ms/tick max -> keeps server smooth 20 TPS
    private static final int MAX_HISTORY_PER_PLAYER = 3;
    private static final int PILLAR_INTERVAL = 40;
    private static final int MAX_PILLAR_DEPTH = 36;

    private final AircraftsPlugin plugin;
    private final RunwayRegistry runwayRegistry;
    private final Path historyDir;

    private final Map<UUID, AirportLayout> pendingPreviews = new ConcurrentHashMap<>();
    private final Map<UUID, BuildJob> activeBuilds = new ConcurrentHashMap<>();
    private final Map<UUID, ReplayJob> activeReplays = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<AirportHistoryStore.HistoryEntry>> undoStacks = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<AirportHistoryStore.HistoryEntry>> redoStacks = new ConcurrentHashMap<>();

    private final Map<Material, BlockData> dataCache = new EnumMap<>(Material.class);

    public AirportBuilder(AircraftsPlugin plugin, RunwayRegistry runwayRegistry) {
        this.plugin = plugin;
        this.runwayRegistry = runwayRegistry;
        this.historyDir = plugin.getDataFolder().toPath().resolve("airport-history");
    }

    private BlockData bd(Material mat) {
        return dataCache.computeIfAbsent(mat, Material::createBlockData);
    }

    public AirportLayout getPendingPreview(UUID playerId) {
        return pendingPreviews.get(playerId);
    }

    public boolean hasActiveJob(UUID playerId) {
        return activeBuilds.containsKey(playerId) || activeReplays.containsKey(playerId);
    }

    public int getUndoCount(UUID playerId) {
        Deque<AirportHistoryStore.HistoryEntry> d = undoStacks.get(playerId);
        return (d == null ? 0 : d.size()) + (activeBuilds.containsKey(playerId) ? 1 : 0);
    }

    public int getRedoCount(UUID playerId) {
        Deque<AirportHistoryStore.HistoryEntry> d = redoStacks.get(playerId);
        return d == null ? 0 : d.size();
    }

    // =========================================================================
    // 1. BlueMap Preview (Stage 1 before Confirmation)
    // =========================================================================

    public AirportLayout previewAirport(Player player, String airportName, boolean clearAbove) {
        UUID uuid = player.getUniqueId();
        if (hasActiveJob(uuid)) {
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Wait for your current airport build/undo/redo to finish first (or use /aircraft airport cancel).", NamedTextColor.YELLOW)));
            return null;
        }
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world == null) return null;

        int deckY = loc.getBlockY() - 1;
        if (deckY < world.getMinHeight() + 4 || deckY > world.getMaxHeight() - AirportLayout.TOWER_HEIGHT - 4) {
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot build an airport at altitude Y=" + deckY + " (need room for 48m ATC tower).", NamedTextColor.RED)));
            return null;
        }

        RunwayPattern.CardinalHeading heading = RunwayPattern.CardinalHeading.fromYaw(loc.getYaw());
        AirportLayout layout = new AirportLayout(airportName, world.getName(), loc.getBlockX(), deckY, loc.getBlockZ(), heading, clearAbove);
        pendingPreviews.put(uuid, layout);

        AircraftBlueMapBridge bm = plugin.getBlueMapBridge();
        boolean bmShown = bm != null && bm.showAirportPreview(uuid, layout);

        player.sendMessage(Component.text("✈ [Airport Preview] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text(layout.getAirportName(), NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text(" (" + heading.name() + ", Y=" + deckY + ", Clear Mountains Above: "
                        + (clearAbove ? "YES" : "NO") + ")", NamedTextColor.WHITE)));
        for (AirportLayout.AirportRunwaySpec r : layout.getRunways()) {
            player.sendMessage(Component.text("  • ", NamedTextColor.DARK_GRAY)
                    .append(Component.text(r.registeredName(), NamedTextColor.GREEN, TextDecoration.BOLD))
                    .append(Component.text(String.format(" — 4,000m (%d,%d -> %d,%d)", r.startX(), r.startZ(), r.endX(), r.endZ()), NamedTextColor.GRAY)));
        }
        if (bmShown) {
            player.sendMessage(Component.text("  ✓ ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("BlueMap preview markers are now LIVE (works even when live aircraft tracking is off)! Check BlueMap, then confirm.", NamedTextColor.AQUA)));
        } else {
            player.sendMessage(Component.text("  ℹ ", NamedTextColor.YELLOW)
                    .append(Component.text("BlueMap is not loaded on this server, so preview coordinates are shown above. Confirm when ready!", NamedTextColor.GRAY)));
        }
        return layout;
    }

    public boolean cancelPreview(Player player) {
        UUID uuid = player.getUniqueId();
        AirportLayout removed = pendingPreviews.remove(uuid);
        AircraftBlueMapBridge bm = plugin.getBlueMapBridge();
        if (bm != null) {
            bm.clearAirportPreview(uuid);
        }
        if (removed != null) {
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Cancelled airport preview for '" + removed.getAirportName() + "' and cleared BlueMap markers.", NamedTextColor.YELLOW)));
            return true;
        }
        return false;
    }

    // =========================================================================
    // 2. Confirm & Build Airport (Tick-Sliced)
    // =========================================================================

    public boolean confirmBuild(Player player) {
        UUID uuid = player.getUniqueId();
        if (hasActiveJob(uuid)) {
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("An airport operation is already in progress!", NamedTextColor.YELLOW)));
            return false;
        }
        AirportLayout layout = pendingPreviews.remove(uuid);
        AircraftBlueMapBridge bm = plugin.getBlueMapBridge();
        if (bm != null) {
            bm.clearAirportPreview(uuid);
        }
        if (layout == null) {
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("No pending airport preview! Run /aircraft airport preview <name> first.", NamedTextColor.YELLOW)));
            return false;
        }
        World world = Bukkit.getWorld(layout.getWorldName());
        if (world == null) {
            player.sendMessage(Component.text("[Airport] World '" + layout.getWorldName() + "' is not loaded.", NamedTextColor.RED));
            return false;
        }

        // Starting a new build clears the redo stack
        clearRedoStack(uuid);

        Path journalPath = historyDir.resolve(uuid + "-" + System.currentTimeMillis() + ".bin.gz");
        AirportHistoryStore.JournalWriter writer;
        try {
            writer = new AirportHistoryStore.JournalWriter(journalPath);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to open airport history journal", ex);
            player.sendMessage(Component.text("[Airport] Failed to create undo journal: " + ex.getMessage(), NamedTextColor.RED));
            return false;
        }

        BossBar bar = BossBar.bossBar(
                Component.text("Building Airport: " + layout.getAirportName() + " (0%)", NamedTextColor.AQUA, TextDecoration.BOLD),
                0.0f, BossBar.Color.BLUE, BossBar.Overlay.NOTCHED_10
        );
        player.showBossBar(bar);

        BuildJob job = new BuildJob(uuid, world, layout, writer, bar);
        activeBuilds.put(uuid, job);

        player.sendMessage(Component.text("✈ [Airport] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text("Construction started for ", NamedTextColor.WHITE))
                .append(Component.text(layout.getAirportName(), NamedTextColor.AQUA, TextDecoration.BOLD))
                .append(Component.text(" (3× 4,000m runways + Terminal + 48m ATC Tower + 2 Hangars + Fuel Farm + Fire Station)...", NamedTextColor.GRAY)));

        job.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickBuildJob(job), 1L, 1L);
        return true;
    }

    public boolean cancelActiveOrPreview(Player player) {
        if (cancelPreview(player)) {
            return true;
        }
        UUID uuid = player.getUniqueId();
        BuildJob job = activeBuilds.remove(uuid);
        if (job != null) {
            if (job.task != null) job.task.cancel();
            player.hideBossBar(job.bossBar);
            finalizeJournalToUndo(job, false);
            player.sendMessage(Component.text("[Airport] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Construction cancelled! Use /aircraft airport undo to restore all modified blocks.", NamedTextColor.YELLOW)));
            return true;
        }
        player.sendMessage(Component.text("[Airport] No active airport preview or build to cancel.", NamedTextColor.GRAY));
        return false;
    }

    // =========================================================================
    // 3. Undo & Redo (Full Block Recovery + Runway Registry Sync)
    // =========================================================================

    public boolean undoLastAirport(Player player) {
        UUID uuid = player.getUniqueId();
        if (activeReplays.containsKey(uuid)) {
            player.sendMessage(Component.text("[Airport Undo] An undo/redo is already running!", NamedTextColor.YELLOW));
            return false;
        }
        // If a build is currently active, stop it first and undo everything placed so far
        BuildJob running = activeBuilds.remove(uuid);
        if (running != null) {
            if (running.task != null) running.task.cancel();
            player.hideBossBar(running.bossBar);
            finalizeJournalToUndo(running, false);
        }

        Deque<AirportHistoryStore.HistoryEntry> stack = undoStacks.get(uuid);
        AirportHistoryStore.HistoryEntry entry = (stack != null) ? stack.pollFirst() : null;
        if (entry == null) {
            player.sendMessage(Component.text("[Airport Undo] No built airport found to undo!", NamedTextColor.YELLOW));
            return false;
        }
        return startReplay(player, entry, true);
    }

    public boolean redoLastAirport(Player player) {
        UUID uuid = player.getUniqueId();
        if (hasActiveJob(uuid)) {
            player.sendMessage(Component.text("[Airport Redo] Wait for your current airport operation to finish!", NamedTextColor.YELLOW));
            return false;
        }
        Deque<AirportHistoryStore.HistoryEntry> stack = redoStacks.get(uuid);
        AirportHistoryStore.HistoryEntry entry = (stack != null) ? stack.pollFirst() : null;
        if (entry == null) {
            player.sendMessage(Component.text("[Airport Redo] Nothing to redo!", NamedTextColor.YELLOW));
            return false;
        }
        return startReplay(player, entry, false);
    }

    private boolean startReplay(Player player, AirportHistoryStore.HistoryEntry entry, boolean isUndo) {
        World world = Bukkit.getWorld(entry.worldName());
        if (world == null) {
            player.sendMessage(Component.text("[Airport] World '" + entry.worldName() + "' is not loaded.", NamedTextColor.RED));
            return false;
        }
        AirportHistoryStore.JournalReader reader;
        try {
            reader = new AirportHistoryStore.JournalReader(entry.journalFile());
        } catch (IOException ex) {
            player.sendMessage(Component.text("[Airport] Failed to open history journal: " + ex.getMessage(), NamedTextColor.RED));
            return false;
        }
        BlockData[] palette = AirportHistoryStore.compilePalette(entry.paletteStrings());
        String verb = isUndo ? "Undoing" : "Redoing";
        BossBar bar = BossBar.bossBar(
                Component.text(verb + " Airport: " + entry.airportName() + " (0%)",
                        isUndo ? NamedTextColor.GOLD : NamedTextColor.GREEN, TextDecoration.BOLD),
                0.0f, isUndo ? BossBar.Color.YELLOW : BossBar.Color.GREEN, BossBar.Overlay.NOTCHED_10
        );
        player.showBossBar(bar);

        ReplayJob rjob = new ReplayJob(player.getUniqueId(), world, entry, reader, palette, isUndo, bar);
        activeReplays.put(player.getUniqueId(), rjob);

        player.sendMessage(Component.text("[Airport " + (isUndo ? "Undo" : "Redo") + "] ",
                        isUndo ? NamedTextColor.GOLD : NamedTextColor.GREEN, TextDecoration.BOLD)
                .append(Component.text(String.format("%s '%s' (%,d blocks)...", verb, entry.airportName(), entry.blockCount()), NamedTextColor.AQUA)));

        rjob.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickReplayJob(rjob), 1L, 1L);
        return true;
    }

    private void tickReplayJob(ReplayJob job) {
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        try {
            while (System.nanoTime() < deadline) {
                AirportHistoryStore.BlockChange ch = job.reader.next();
                if (ch == null) {
                    finishReplayJob(job);
                    return;
                }
                int id = job.isUndo ? ch.beforeId() : ch.afterId();
                if (id >= 0 && id < job.palette.length) {
                    job.world.getBlockAt(ch.x(), ch.y(), ch.z()).setBlockData(job.palette[id], false);
                }
                job.processed++;
            }
            float progress = job.entry.blockCount() > 0
                    ? Math.min(1.0f, (float) job.processed / (float) job.entry.blockCount())
                    : 1.0f;
            job.bossBar.progress(progress);
            job.bossBar.name(Component.text(String.format("%s Airport %s — %.0f%% (%,d / %,d blocks)",
                    job.isUndo ? "Undoing" : "Redoing", job.entry.airportName(),
                    progress * 100.0, job.processed, job.entry.blockCount()),
                    job.isUndo ? NamedTextColor.GOLD : NamedTextColor.GREEN, TextDecoration.BOLD));
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Airport replay error", ex);
            finishReplayJob(job);
        }
    }

    private void finishReplayJob(ReplayJob job) {
        if (job.task != null) job.task.cancel();
        activeReplays.remove(job.playerId);
        try { job.reader.close(); } catch (IOException ignored) {}

        if (job.isUndo) {
            // Unregister the 3 airport runways & push onto Redo stack
            for (AirportLayout.AirportRunwaySpec r : job.entry.runways()) {
                runwayRegistry.deleteRunway(r.registeredName());
            }
            pushEntry(redoStacks, job.playerId, job.entry);
        } else {
            // Re-register the 3 airport runways & push back onto Undo stack
            registerAirportRunways(job.entry.worldName(), job.entry.runways());
            pushEntry(undoStacks, job.playerId, job.entry);
        }

        Player p = Bukkit.getPlayer(job.playerId);
        if (p != null && p.isOnline()) {
            p.hideBossBar(job.bossBar);
            p.sendMessage(Component.text("[Airport " + (job.isUndo ? "Undo" : "Redo") + "] ",
                            NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text(String.format("%s '%s' complete! Restored %,d blocks and %s 3 runways.",
                            job.isUndo ? "Undo of" : "Redo of", job.entry.airportName(), job.processed,
                            job.isUndo ? "removed" : "re-registered"), NamedTextColor.WHITE)));
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, job.isUndo ? 0.9f : 1.15f);
        }
    }

    public void shutdown() {
        for (BuildJob job : activeBuilds.values()) {
            if (job.task != null) job.task.cancel();
            try { job.writer.close(); } catch (IOException ignored) {}
            Player p = Bukkit.getPlayer(job.playerId);
            if (p != null) p.hideBossBar(job.bossBar);
        }
        activeBuilds.clear();
        for (ReplayJob rj : activeReplays.values()) {
            if (rj.task != null) rj.task.cancel();
            try { rj.reader.close(); } catch (IOException ignored) {}
            Player p = Bukkit.getPlayer(rj.playerId);
            if (p != null) p.hideBossBar(rj.bossBar);
        }
        activeReplays.clear();
        pendingPreviews.clear();
    }

    // =========================================================================
    // 4. Airport Construction State Machine (6 Clean Phases)
    // =========================================================================

    private enum BuildStage {
        RUNWAY_1("Runway 1/3 (4km Main L)", 0.00f, 0.24f),
        RUNWAY_2("Runway 2/3 (4km Main R)", 0.24f, 0.48f),
        RUNWAY_3("Runway 3/3 (4km Crosswind)", 0.48f, 0.72f),
        TAXIWAYS("Taxiway Network", 0.72f, 0.84f),
        APRON_AND_SERVICES("Apron, Fuel Farm & Fire Station", 0.84f, 0.92f),
        TERMINAL_TOWER_HANGARS("Terminal, 48m ATC Tower & Hangars", 0.92f, 1.00f);

        final String label;
        final float basePct;
        final float endPct;

        BuildStage(String label, float basePct, float endPct) {
            this.label = label;
            this.basePct = basePct;
            this.endPct = endPct;
        }
    }

    private static final class BuildJob {
        final UUID playerId;
        final World world;
        final AirportLayout layout;
        final AirportHistoryStore.JournalWriter writer;
        final BossBar bossBar;
        BuildStage stage = BuildStage.RUNWAY_1;
        int cursor = 0;
        BukkitTask task;

        BuildJob(UUID playerId, World world, AirportLayout layout,
                 AirportHistoryStore.JournalWriter writer, BossBar bossBar) {
            this.playerId = playerId;
            this.world = world;
            this.layout = layout;
            this.writer = writer;
            this.bossBar = bossBar;
        }
    }

    private static final class ReplayJob {
        final UUID playerId;
        final World world;
        final AirportHistoryStore.HistoryEntry entry;
        final AirportHistoryStore.JournalReader reader;
        final BlockData[] palette;
        final boolean isUndo;
        final BossBar bossBar;
        long processed = 0;
        BukkitTask task;

        ReplayJob(UUID playerId, World world, AirportHistoryStore.HistoryEntry entry,
                  AirportHistoryStore.JournalReader reader, BlockData[] palette, boolean isUndo, BossBar bossBar) {
            this.playerId = playerId;
            this.world = world;
            this.entry = entry;
            this.reader = reader;
            this.palette = palette;
            this.isUndo = isUndo;
            this.bossBar = bossBar;
        }
    }

    private void tickBuildJob(BuildJob job) {
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        try {
            while (System.nanoTime() < deadline) {
                boolean stageDone = switch (job.stage) {
                    case RUNWAY_1 -> stepRunway(job, AirportLayout.RWY1_LAT, job.layout.getHeading(), false);
                    case RUNWAY_2 -> stepRunway(job, AirportLayout.RWY2_LAT, job.layout.getHeading(), false);
                    case RUNWAY_3 -> stepRunway(job, AirportLayout.RWY3_ALONG, job.layout.getCrossHeading(), true);
                    case TAXIWAYS -> stepTaxiways(job);
                    case APRON_AND_SERVICES -> stepApronAndServices(job);
                    case TERMINAL_TOWER_HANGARS -> stepBuildings(job);
                };
                if (stageDone) {
                    BuildStage[] stages = BuildStage.values();
                    int nextIdx = job.stage.ordinal() + 1;
                    if (nextIdx >= stages.length) {
                        finishBuildJob(job);
                        return;
                    }
                    job.stage = stages[nextIdx];
                    job.cursor = 0;
                }
            }
            updateBuildProgress(job);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Airport construction journal I/O error", ex);
            if (job.task != null) job.task.cancel();
            activeBuilds.remove(job.playerId);
            Player p = Bukkit.getPlayer(job.playerId);
            if (p != null) {
                p.hideBossBar(job.bossBar);
                p.sendMessage(Component.text("[Airport] Build aborted due to I/O error: " + ex.getMessage(), NamedTextColor.RED));
            }
        }
    }

    private void updateBuildProgress(BuildJob job) {
        float stageLen = switch (job.stage) {
            case RUNWAY_1, RUNWAY_2, RUNWAY_3 -> AirportLayout.RUNWAY_LENGTH;
            case TAXIWAYS -> 4120;
            case APRON_AND_SERVICES -> (AirportLayout.APRON_MAX_ALONG - AirportLayout.APRON_MIN_ALONG + 1);
            case TERMINAL_TOWER_HANGARS -> 5; // 5 building sub-steps
        };
        float localRatio = Math.min(1.0f, job.cursor / Math.max(1.0f, stageLen));
        float total = job.stage.basePct + (job.stage.endPct - job.stage.basePct) * localRatio;
        job.bossBar.progress(Math.max(0.0f, Math.min(1.0f, total)));
        job.bossBar.name(Component.text(String.format("✈ Building %s — %s (%.0f%%)",
                job.layout.getAirportName(), job.stage.label, total * 100.0), NamedTextColor.AQUA, TextDecoration.BOLD));
    }

    private void finishBuildJob(BuildJob job) {
        if (job.task != null) job.task.cancel();
        activeBuilds.remove(job.playerId);
        finalizeJournalToUndo(job, true);

        Player p = Bukkit.getPlayer(job.playerId);
        if (p != null && p.isOnline()) {
            p.hideBossBar(job.bossBar);
            p.sendMessage(Component.text("✈ [Airport Complete!] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text(job.layout.getAirportName(), NamedTextColor.GOLD, TextDecoration.BOLD))
                    .append(Component.text(String.format(" built (%,d blocks modified) with 3× 4km runways registered!", job.writer.getCount()), NamedTextColor.WHITE)));
            for (AirportLayout.AirportRunwaySpec r : job.layout.getRunways()) {
                p.sendMessage(Component.text("  ✓ Registered: ", NamedTextColor.GREEN)
                        .append(Component.text(r.registeredName(), NamedTextColor.AQUA, TextDecoration.BOLD)));
            }
            p.sendMessage(Component.text("  Tip: ", NamedTextColor.GRAY)
                    .append(Component.text("Use /aircraft airport undo (and redo) anytime to restore original terrain!", NamedTextColor.YELLOW)));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.0f);
        }
    }

    private void finalizeJournalToUndo(BuildJob job, boolean registerRunways) {
        try {
            job.writer.close();
        } catch (IOException ignored) {}
        if (registerRunways) {
            registerAirportRunways(job.layout.getWorldName(), job.layout.getRunways());
        }
        if (job.writer.getCount() > 0) {
            AirportHistoryStore.HistoryEntry entry = new AirportHistoryStore.HistoryEntry(
                    job.layout.getAirportName(),
                    job.layout.getWorldName(),
                    job.writer.getFile(),
                    job.layout.getRunways(),
                    job.writer.getCount(),
                    job.writer.getPaletteSnapshot()
            );
            pushEntry(undoStacks, job.playerId, entry);
        } else {
            AirportHistoryStore.deleteQuietly(job.writer.getFile());
        }
    }

    private void registerAirportRunways(String worldName, List<AirportLayout.AirportRunwaySpec> specs) {
        for (AirportLayout.AirportRunwaySpec spec : specs) {
            SavedRunway saved = spec.toSavedRunway(worldName);
            runwayRegistry.registerCompleteRunway(saved);
        }
    }

    // =========================================================================
    // 5. Phase Builders (Runways, Taxiways, Apron, Terminal, Tower, Hangars, Services)
    // =========================================================================

    private boolean stepRunway(BuildJob job, int axisOffset, RunwayPattern.CardinalHeading rwyHeading, boolean crosswind) throws IOException {
        int along = job.cursor;
        if (along >= AirportLayout.RUNWAY_LENGTH) return true;

        int deckY = job.layout.getDeckY();
        int totalHalf = AirportLayout.RUNWAY_HALF_WIDTH + RunwayPattern.SHOULDER_WIDTH;
        boolean pillarSlice = (along % PILLAR_INTERVAL == 0);
        int minY = job.world.getMinHeight() + 1;

        for (int lat = -totalHalf; lat <= totalHalf; lat++) {
            int wx = crosswind
                    ? job.layout.toWorldX(axisOffset + lat, AirportLayout.RWY3_LAT_START + along)
                    : job.layout.toWorldX(along, axisOffset + lat);
            int wz = crosswind
                    ? job.layout.toWorldZ(axisOffset + lat, AirportLayout.RWY3_LAT_START + along)
                    : job.layout.toWorldZ(along, axisOffset + lat);

            Material surf = RunwayPattern.surfaceMaterialAt(along, lat, AirportLayout.RUNWAY_LENGTH, AirportLayout.RUNWAY_HALF_WIDTH, rwyHeading);
            setTracked(job, wx, deckY, wz, surf);
            setTracked(job, wx, deckY - 1, wz, Material.STONE);
            setTracked(job, wx, deckY - 2, wz, Material.COBBLESTONE);

            clearColumnAbove(job, wx, deckY + 1, wz, RunwayPattern.CLEAR_HEIGHT);

            if (pillarSlice && (lat == -totalHalf || lat == 0 || lat == totalHalf)) {
                int py = deckY - 3;
                int depth = 0;
                while (py > minY && depth < MAX_PILLAR_DEPTH) {
                    Block b = job.world.getBlockAt(wx, py, wz);
                    Material m = b.getType();
                    if (m.isSolid() && m != Material.WATER && m != Material.LAVA) break;
                    setTracked(job, wx, py, wz, Material.STONE_BRICKS);
                    py--;
                    depth++;
                }
            }
        }
        job.cursor++;
        return job.cursor >= AirportLayout.RUNWAY_LENGTH;
    }

    private boolean stepTaxiways(BuildJob job) throws IOException {
        int along = job.cursor;
        if (along >= 4120) return true;
        int deckY = job.layout.getDeckY();

        // Parallel North & South taxiways from along=0..4090 (connecting all the way to Crosswind Runway 3!)
        if (along <= 4090) {
            for (int taxiCenterLat : new int[]{AirportLayout.TAXI_NORTH_LAT, AirportLayout.TAXI_SOUTH_LAT}) {
                for (int d = -AirportLayout.TAXI_HALF_WIDTH; d <= AirportLayout.TAXI_HALF_WIDTH; d++) {
                    int lat = taxiCenterLat + d;
                    int wx = job.layout.toWorldX(along, lat);
                    int wz = job.layout.toWorldZ(along, lat);
                    Material mat = (d == 0) ? Material.YELLOW_CONCRETE
                            : (Math.abs(d) == AirportLayout.TAXI_HALF_WIDTH && along % 16 == 0) ? Material.BLUE_CONCRETE
                            : Material.GRAY_CONCRETE;
                    setTracked(job, wx, deckY, wz, mat);
                    setTracked(job, wx, deckY - 1, wz, Material.STONE);
                    clearColumnAbove(job, wx, deckY + 1, wz, 10);
                }
            }
        }

        // Cross-connector taxiways linking Parallel Taxiways to RWY 1 (lat -130) & RWY 2 (lat +130)
        for (int station : AirportLayout.CONNECTOR_ALONGS) {
            if (Math.abs(along - station) <= 6) {
                int rel = along - station;
                // North connector (-110 .. -88) and South connector (+88 .. +110)
                for (int lat = -110; lat <= -88; lat++) {
                    placeTaxiBlock(job, along, lat, deckY, rel == 0);
                }
                for (int lat = 88; lat <= 110; lat++) {
                    placeTaxiBlock(job, along, lat, deckY, rel == 0);
                }
            }
        }

        job.cursor++;
        return job.cursor >= 4120;
    }

    private void placeTaxiBlock(BuildJob job, int along, int lat, int deckY, boolean centerline) throws IOException {
        int wx = job.layout.toWorldX(along, lat);
        int wz = job.layout.toWorldZ(along, lat);
        setTracked(job, wx, deckY, wz, centerline ? Material.YELLOW_CONCRETE : Material.GRAY_CONCRETE);
        setTracked(job, wx, deckY - 1, wz, Material.STONE);
        clearColumnAbove(job, wx, deckY + 1, wz, 10);
    }

    private boolean stepApronAndServices(BuildJob job) throws IOException {
        int along = AirportLayout.APRON_MIN_ALONG + job.cursor;
        if (along > AirportLayout.APRON_MAX_ALONG) return true;
        int deckY = job.layout.getDeckY();

        for (int lat = AirportLayout.APRON_MIN_LAT; lat <= AirportLayout.APRON_MAX_LAT; lat++) {
            int wx = job.layout.toWorldX(along, lat);
            int wz = job.layout.toWorldZ(along, lat);

            Material mat = Material.LIGHT_GRAY_CONCRETE;
            // Painted apron gate lead-in lines & red safety boxes at the 6 gate stations (1890, 2000, 2110)
            boolean atGateLine = (along == 1890 || along == 2000 || along == 2110);
            if (atGateLine && (Math.abs(lat) >= 42 && Math.abs(lat) <= 82)) {
                mat = Material.YELLOW_CONCRETE;
            } else if ((Math.abs(lat) == 85 || along == AirportLayout.APRON_MIN_ALONG || along == AirportLayout.APRON_MAX_ALONG)) {
                mat = Material.YELLOW_CONCRETE;
            } else if ((along % 20 == 0 && Math.abs(lat) % 20 == 0)) {
                mat = Material.SEA_LANTERN;
            } else if (Math.abs(lat) == 44 && (Math.abs(along - 1890) <= 14 || Math.abs(along - 2000) <= 14 || Math.abs(along - 2110) <= 14)) {
                mat = Material.RED_CONCRETE;
            }

            setTracked(job, wx, deckY, wz, mat);
            setTracked(job, wx, deckY - 1, wz, Material.STONE);
            clearColumnAbove(job, wx, deckY + 1, wz, 16);
        }

        // Apron perimeter floodlight masts every 80 blocks
        if (along % 80 == 0) {
            for (int lat : new int[]{AirportLayout.APRON_MIN_LAT + 2, AirportLayout.APRON_MAX_LAT - 2}) {
                int wx = job.layout.toWorldX(along, lat);
                int wz = job.layout.toWorldZ(along, lat);
                for (int h = 1; h <= 14; h++) {
                    setTracked(job, wx, deckY + h, wz, h >= 13 ? Material.SEA_LANTERN : Material.IRON_BARS);
                }
            }
        }

        job.cursor++;
        return (AirportLayout.APRON_MIN_ALONG + job.cursor) > AirportLayout.APRON_MAX_ALONG;
    }

    private boolean stepBuildings(BuildJob job) throws IOException {
        int sub = job.cursor;
        switch (sub) {
            case 0 -> buildPassengerTerminalAndJetbridges(job);
            case 1 -> buildAtcTower(job);
            case 2 -> buildMaintenanceHangar(job, AirportLayout.HANGAR_NORTH_MIN_LAT, AirportLayout.HANGAR_NORTH_MAX_LAT);
            case 3 -> buildMaintenanceHangar(job, AirportLayout.HANGAR_SOUTH_MIN_LAT, AirportLayout.HANGAR_SOUTH_MAX_LAT);
            case 4 -> buildFuelFarmAndFireStation(job);
            default -> { return true; }
        }
        job.cursor++;
        return job.cursor >= 5;
    }

    private void buildPassengerTerminalAndJetbridges(BuildJob job) throws IOException {
        int deckY = job.layout.getDeckY();
        int a0 = AirportLayout.TERMINAL_MIN_ALONG;
        int a1 = AirportLayout.TERMINAL_MAX_ALONG;
        int l0 = AirportLayout.TERMINAL_MIN_LAT;
        int l1 = AirportLayout.TERMINAL_MAX_LAT;
        int H = AirportLayout.TERMINAL_HEIGHT;

        for (int a = a0; a <= a1; a++) {
            for (int l = l0; l <= l1; l++) {
                int wx = job.layout.toWorldX(a, l);
                int wz = job.layout.toWorldZ(a, l);
                clearColumnAbove(job, wx, deckY + 1, wz, H + 8);

                // Polished quartz & dark-slate terminal floor
                setTracked(job, wx, deckY, wz, ((a + l) % 6 == 0) ? Material.POLISHED_ANDESITE : Material.SMOOTH_QUARTZ);

                boolean edgeA = (a == a0 || a == a1);
                boolean edgeL = (l == l0 || l == l1);
                boolean pillar = (a % 16 == 0 && edgeL) || (l % 16 == 0 && edgeA);

                for (int y = 1; y <= H; y++) {
                    if (y == H) {
                        // Sleek vaulted white roof with cyan skylight strips & ceiling lights
                        Material roof = (Math.abs(l) <= 8 && a % 8 < 5) ? Material.LIGHT_BLUE_STAINED_GLASS
                                : (a % 12 == 0) ? Material.SEA_LANTERN : Material.QUARTZ_BLOCK;
                        setTracked(job, wx, deckY + y, wz, roof);
                    } else if (y == 9 && (Math.abs(l) >= 18)) {
                        // Second-floor departure mezzanine gallery along both sides
                        setTracked(job, wx, deckY + y, wz, Material.SMOOTH_QUARTZ);
                    } else if (edgeA || edgeL) {
                        // Curtain wall: concrete base, cyan glass windows, structural quartz pillars, entrance doors
                        boolean entranceDoor = (a == a0 && Math.abs(l) <= 6 && y <= 5);
                        if (entranceDoor) {
                            setTracked(job, wx, deckY + y, wz, Material.AIR);
                        } else if (pillar || y == 1 || y == 9 || y == H - 1) {
                            setTracked(job, wx, deckY + y, wz, Material.WHITE_CONCRETE);
                        } else {
                            setTracked(job, wx, deckY + y, wz, Material.CYAN_STAINED_GLASS);
                        }
                    } else if (y == 1 && (a == a0 + 28 && Math.abs(l) <= 22 && l % 6 != 0)) {
                        // Check-in counters
                        setTracked(job, wx, deckY + y, wz, Material.QUARTZ_PILLAR);
                    } else if (y == 1 && (a % 24 == 10 && Math.abs(l) >= 10 && Math.abs(l) <= 24 && l % 3 != 0)) {
                        // Departure lounge seating rows
                        setTracked(job, wx, deckY + y, wz, Material.BLUE_CONCRETE);
                    }
                }
            }
        }

        // 6 Enclosed Glass Boarding Jetbridges extending from Terminal to the 6 aircraft gates
        for (int gateAlong : new int[]{1890, 2000, 2110}) {
            for (int side : new int[]{-1, +1}) {
                int startLat = side * (AirportLayout.TERMINAL_MAX_LAT + 1);
                int endLat = side * (AirportLayout.TERMINAL_MAX_LAT + 18);
                int step = side;
                for (int l = startLat; side > 0 ? l <= endLat : l >= endLat; l += step) {
                    for (int da = -2; da <= 2; da++) {
                        int wx = job.layout.toWorldX(gateAlong + da, l);
                        int wz = job.layout.toWorldZ(gateAlong + da, l);
                        // Elevated jetbridge corridor at Y+4..Y+7
                        setTracked(job, wx, deckY + 4, wz, Material.LIGHT_GRAY_CONCRETE);
                        setTracked(job, wx, deckY + 7, wz, Material.WHITE_CONCRETE);
                        if (Math.abs(da) == 2) {
                            setTracked(job, wx, deckY + 5, wz, Material.CYAN_STAINED_GLASS);
                            setTracked(job, wx, deckY + 6, wz, Material.CYAN_STAINED_GLASS);
                        } else {
                            setTracked(job, wx, deckY + 5, wz, Material.AIR);
                            setTracked(job, wx, deckY + 6, wz, Material.AIR);
                        }
                    }
                    // Support column at midpoint
                    if (Math.abs(l) == AirportLayout.TERMINAL_MAX_LAT + 10) {
                        int wx = job.layout.toWorldX(gateAlong, l);
                        int wz = job.layout.toWorldZ(gateAlong, l);
                        for (int y = 1; y <= 3; y++) {
                            setTracked(job, wx, deckY + y, wz, Material.GRAY_CONCRETE);
                        }
                    }
                }
            }
        }
    }

    private void buildAtcTower(BuildJob job) throws IOException {
        int deckY = job.layout.getDeckY();
        int ca = (AirportLayout.TOWER_MIN_ALONG + AirportLayout.TOWER_MAX_ALONG) / 2;
        int cl = (AirportLayout.TOWER_MIN_LAT + AirportLayout.TOWER_MAX_LAT) / 2;

        // Clear full vertical shaft up to Y+54 (or mountains above if clearAbove)
        for (int da = -10; da <= 10; da++) {
            for (int dl = -10; dl <= 10; dl++) {
                clearColumnAbove(job, job.layout.toWorldX(ca + da, cl + dl), deckY + 1, job.layout.toWorldZ(ca + da, cl + dl), 54);
            }
        }

        // Tapered shaft (Y+1..Y+34)
        for (int y = 1; y <= 34; y++) {
            int r = (y <= 6) ? 6 : 4;
            for (int da = -r; da <= r; da++) {
                for (int dl = -r; dl <= r; dl++) {
                    if (Math.abs(da) == r && Math.abs(dl) == r) continue;
                    int wx = job.layout.toWorldX(ca + da, cl + dl);
                    int wz = job.layout.toWorldZ(ca + da, cl + dl);
                    boolean wall = Math.abs(da) == r || Math.abs(dl) == r;
                    if (wall) {
                        Material m = (y % 6 == 0) ? Material.LIGHT_GRAY_CONCRETE
                                : ((da == 0 || dl == 0) && y % 2 == 0) ? Material.CYAN_STAINED_GLASS : Material.WHITE_CONCRETE;
                        setTracked(job, wx, deckY + y, wz, m);
                    } else if (da == 0 && dl == 0) {
                        setTracked(job, wx, deckY + y, wz, Material.SEA_LANTERN);
                    }
                }
            }
        }

        // Flared Panoramic Glass Control Cab (Y+35..Y+43)
        for (int y = 35; y <= 43; y++) {
            int r = (y == 35) ? 6 : (y <= 41 ? 8 : 7);
            for (int da = -r; da <= r; da++) {
                for (int dl = -r; dl <= r; dl++) {
                    if (Math.abs(da) + Math.abs(dl) > r * 2 - 2) continue;
                    int wx = job.layout.toWorldX(ca + da, cl + dl);
                    int wz = job.layout.toWorldZ(ca + da, cl + dl);
                    boolean rim = Math.abs(da) == r || Math.abs(dl) == r || (Math.abs(da) + Math.abs(dl) == r * 2 - 2);
                    if (y == 35 || y == 36 || y == 42 || y == 43) {
                        setTracked(job, wx, deckY + y, wz, y == 43 ? Material.GRAY_CONCRETE : Material.WHITE_CONCRETE);
                    } else if (rim) {
                        setTracked(job, wx, deckY + y, wz, Material.CYAN_STAINED_GLASS);
                    } else if (y == 37 && (Math.abs(da) == 5 || Math.abs(dl) == 5)) {
                        // ATC radar consoles
                        setTracked(job, wx, deckY + y, wz, Material.BLACK_CONCRETE);
                    }
                }
            }
        }

        // Rooftop Radar Dome & Red Aviation Obstruction Beacon (Y+44..Y+48)
        for (int y = 44; y <= 47; y++) {
            int r = (y == 47) ? 1 : 2;
            for (int da = -r; da <= r; da++) {
                for (int dl = -r; dl <= r; dl++) {
                    setTracked(job, job.layout.toWorldX(ca + da, cl + dl), deckY + y, job.layout.toWorldZ(ca + da, cl + dl), Material.WHITE_CONCRETE);
                }
            }
        }
        setTracked(job, job.layout.toWorldX(ca, cl), deckY + 48, job.layout.toWorldZ(ca, cl), Material.REDSTONE_BLOCK);
    }

    private void buildMaintenanceHangar(BuildJob job, int l0, int l1) throws IOException {
        int deckY = job.layout.getDeckY();
        int a0 = AirportLayout.HANGAR_MIN_ALONG;
        int a1 = AirportLayout.HANGAR_MAX_ALONG;
        int H = AirportLayout.HANGAR_HEIGHT;
        int halfSpan = (l1 - l0) / 2;
        int midL = (l0 + l1) / 2;

        for (int a = a0; a <= a1; a++) {
            for (int l = l0; l <= l1; l++) {
                int wx = job.layout.toWorldX(a, l);
                int wz = job.layout.toWorldZ(a, l);
                clearColumnAbove(job, wx, deckY + 1, wz, H + 4);
                setTracked(job, wx, deckY, wz, Material.SMOOTH_STONE);

                // Arched steel roof height profile across lateral span
                double norm = (l - midL) / Math.max(1.0, (double) halfSpan);
                int archY = (int) Math.round(H - 6.0 * norm * norm);
                boolean backWall = (a == a1);
                boolean sideWall = (l == l0 || l == l1);
                boolean frontDoor = (a == a0);

                for (int y = 1; y <= archY; y++) {
                    if (y == archY) {
                        setTracked(job, wx, deckY + y, wz, (a % 10 == 0) ? Material.SEA_LANTERN : Material.LIGHT_GRAY_CONCRETE);
                    } else if (backWall || sideWall) {
                        setTracked(job, wx, deckY + y, wz, (y % 5 == 0) ? Material.GRAY_CONCRETE : Material.WHITE_CONCRETE);
                    } else if (frontDoor && (y >= archY - 3 || Math.abs(l - midL) >= halfSpan - 4)) {
                        // Wide open Boeing 787 bay doorway facing the apron!
                        setTracked(job, wx, deckY + y, wz, Material.GRAY_CONCRETE);
                    }
                }
            }
        }
    }

    private void buildFuelFarmAndFireStation(BuildJob job) throws IOException {
        int deckY = job.layout.getDeckY();
        int a0 = AirportLayout.SERVICE_MIN_ALONG;
        int a1 = AirportLayout.SERVICE_MAX_ALONG;

        // 1. Aviation Fuel Farm: 4 cylindrical white Jet-A1 tanks with yellow/black hazard stripe
        int[] tankAlongs = {a0 + 12, a0 + 32};
        int[] tankLats = {AirportLayout.FUEL_FARM_MIN_LAT + 11, AirportLayout.FUEL_FARM_MAX_LAT - 11};
        for (int ta : tankAlongs) {
            for (int tl : tankLats) {
                for (int da = -6; da <= 6; da++) {
                    for (int dl = -6; dl <= 6; dl++) {
                        int d2 = da * da + dl * dl;
                        if (d2 > 36) continue;
                        int wx = job.layout.toWorldX(ta + da, tl + dl);
                        int wz = job.layout.toWorldZ(ta + da, tl + dl);
                        clearColumnAbove(job, wx, deckY + 1, wz, 14);
                        for (int y = 1; y <= 10; y++) {
                            boolean shell = d2 >= 25 || y == 10;
                            if (shell) {
                                Material m = (y == 5) ? Material.YELLOW_CONCRETE
                                        : (y == 6) ? Material.BLACK_CONCRETE : Material.WHITE_CONCRETE;
                                setTracked(job, wx, deckY + y, wz, m);
                            }
                        }
                    }
                }
            }
        }

        // 2. ARFF Fire & Rescue Station (red & white emergency garage with 3 open truck bays)
        int fl0 = AirportLayout.FIRE_STATION_MIN_LAT;
        int fl1 = AirportLayout.FIRE_STATION_MAX_LAT;
        for (int a = a0 + 6; a <= a1 - 6; a++) {
            for (int l = fl0 + 4; l <= fl1 - 4; l++) {
                int wx = job.layout.toWorldX(a, l);
                int wz = job.layout.toWorldZ(a, l);
                clearColumnAbove(job, wx, deckY + 1, wz, 12);
                boolean edgeA = (a == a0 + 6 || a == a1 - 6);
                boolean edgeL = (l == fl0 + 4 || l == fl1 - 4);
                for (int y = 1; y <= 9; y++) {
                    if (y == 9) {
                        setTracked(job, wx, deckY + y, wz, Material.RED_CONCRETE);
                    } else if (a == a1 - 6 && y <= 5 && ((l - fl0) % 10 >= 2 && (l - fl0) % 10 <= 7)) {
                        // Open emergency fire truck bays facing apron
                        setTracked(job, wx, deckY + y, wz, Material.AIR);
                    } else if (edgeA || edgeL) {
                        setTracked(job, wx, deckY + y, wz, (y == 4 || y == 8) ? Material.RED_CONCRETE : Material.WHITE_CONCRETE);
                    }
                }
            }
        }
    }

    private void clearColumnAbove(BuildJob job, int wx, int startY, int wz, int minClearHeight) throws IOException {
        int maxClearY = Math.min(job.world.getMaxHeight() - 1, startY + minClearHeight - 1);
        if (job.layout.isClearAbove()) {
            int highest = job.world.getHighestBlockYAt(wx, wz);
            if (highest > maxClearY) {
                maxClearY = Math.min(job.world.getMaxHeight() - 1, highest);
            }
        }
        for (int y = startY; y <= maxClearY; y++) {
            Block b = job.world.getBlockAt(wx, y, wz);
            if (!b.getType().isAir()) {
                setTracked(job, wx, y, wz, Material.AIR);
            }
        }
    }

    private void setTracked(BuildJob job, int x, int y, int z, Material target) throws IOException {
        Block block = job.world.getBlockAt(x, y, z);
        if (block.getType() == target) return;
        BlockData before = block.getBlockData();
        BlockData after = bd(target);
        job.writer.record(x, y, z, before, after);
        block.setBlockData(after, false);
    }

    private void pushEntry(Map<UUID, Deque<AirportHistoryStore.HistoryEntry>> map, UUID uuid, AirportHistoryStore.HistoryEntry entry) {
        Deque<AirportHistoryStore.HistoryEntry> stack = map.computeIfAbsent(uuid, k -> new ArrayDeque<>());
        stack.addFirst(entry);
        while (stack.size() > MAX_HISTORY_PER_PLAYER) {
            AirportHistoryStore.HistoryEntry evicted = stack.pollLast();
            if (evicted != null) {
                AirportHistoryStore.deleteQuietly(evicted.journalFile());
            }
        }
    }

    private void clearRedoStack(UUID uuid) {
        Deque<AirportHistoryStore.HistoryEntry> stack = redoStacks.remove(uuid);
        if (stack != null) {
            for (AirportHistoryStore.HistoryEntry e : stack) {
                AirportHistoryStore.deleteQuietly(e.journalFile());
            }
        }
    }
}
