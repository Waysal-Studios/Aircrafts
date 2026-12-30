package dev.aircrafts.flight;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.cockpit.PilotInventoryManager;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.hud.AircraftHud;
import dev.aircrafts.hud.CockpitScoreboardHud;
import dev.aircrafts.hud.RouteNavigationRenderer;
import dev.aircrafts.model.AircraftSeatLayout;
import dev.aircrafts.model.AircraftStorage;
import dev.aircrafts.model.Boeing787Aircraft;
import dev.aircrafts.runway.RunwayRegistry;
import dev.aircrafts.runway.SavedRunway;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Core simulation & fleet manager for all spawned Boeing 787 Dreamliner aircraft.
 *
 * <p>Drives every aircraft's independent 3D rigid-body physics at 20Hz without requiring
 * players to fly with Elytra — handling cockpit boarding/hotbar swap, 10 passenger seats,
 * ~1500m takeoff rolls, airborne aerodynamics + banking roll, Y=500 autopilot + 1400m
 * straight-in terrain-checked ILS autoland + flare, ~1750m landing rollouts, post-landing
 * taxi, 25,000-rocket fuel consumption, ground/wall crash fireballs, and GPWS alerts.</p>
 */
public final class AircraftManager {

    private static final double STRAIGHT_IN_FAF_DISTANCE = 1400.0;
    private static final double STRAIGHT_IN_FAF_HEIGHT = 240.0;

    private final AircraftsPlugin plugin;
    private final PilotInventoryManager pilotInventoryManager;
    private final RunwayRegistry runwayRegistry;
    private final CockpitScoreboardHud scoreboardHud = new CockpitScoreboardHud();
    private final File aircraftsFile;
    private final Map<UUID, Boeing787Aircraft> aircraftById = new ConcurrentHashMap<>();
    private final Map<UUID, AircraftStorage.SavedAircraftRecord> pendingWorldAircrafts = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> playerToAircraft = new ConcurrentHashMap<>();
    private final AtomicInteger callsignSeq = new AtomicInteger(780);
    private final Random random = new Random();

    private BukkitTask simulationTask;
    private long currentTick = 0L;

    public AircraftManager(AircraftsPlugin plugin, PilotInventoryManager pilotInventoryManager,
                           RunwayRegistry runwayRegistry) {
        this.plugin = plugin;
        this.pilotInventoryManager = pilotInventoryManager;
        this.runwayRegistry = runwayRegistry;
        this.aircraftsFile = new File(plugin.getDataFolder(), "aircrafts.yml");
    }

    /**
     * Sweeps any orphaned aircraft display/interaction entities left by a hard crash,
     * then restores all saved Boeing 787s from {@code plugins/Aircrafts/aircrafts.yml}.
     */
    public void loadSavedAircrafts() {
        for (World w : Bukkit.getWorlds()) {
            cleanupOrphanEntitiesInWorld(w);
        }
        List<AircraftStorage.SavedAircraftRecord> saved = AircraftStorage.readAll(aircraftsFile);
        int restored = 0;
        for (AircraftStorage.SavedAircraftRecord rec : saved) {
            World world = Bukkit.getWorld(rec.worldName());
            if (world == null) {
                pendingWorldAircrafts.put(rec.aircraftId(), rec);
                continue;
            }
            spawnFromSavedRecord(rec, world);
            restored++;
        }
        if (restored > 0) {
            plugin.getLogger().info("Restored " + restored + " persisted Boeing 787 aircraft(s) across restart.");
        }
    }

    /**
     * Called when a custom world finishes loading after startup so saved planes in that world respawn cleanly.
     */
    public void onWorldLoaded(World world) {
        if (world == null) return;
        cleanupOrphanEntitiesInWorld(world);
        String name = world.getName();
        for (AircraftStorage.SavedAircraftRecord rec : new ArrayList<>(pendingWorldAircrafts.values())) {
            if (name.equals(rec.worldName())) {
                pendingWorldAircrafts.remove(rec.aircraftId());
                spawnFromSavedRecord(rec, world);
            }
        }
    }

    private void cleanupOrphanEntitiesInWorld(World world) {
        for (Entity e : world.getEntities()) {
            String idStr = e.getPersistentDataContainer().get(plugin.getAircraftIdKey(), PersistentDataType.STRING);
            if (idStr != null) {
                try {
                    UUID id = UUID.fromString(idStr);
                    if (!aircraftById.containsKey(id)) {
                        e.remove();
                    }
                } catch (IllegalArgumentException ignored) {
                    e.remove();
                }
            }
        }
    }

    private void spawnFromSavedRecord(AircraftStorage.SavedAircraftRecord rec, World world) {
        AircraftsConfig config = plugin.getPluginConfig();
        Location loc = new Location(world, rec.x(), rec.y(), rec.z(), rec.yaw(), 0f);
        world.getChunkAt(loc);
        Boeing787Aircraft ac = new Boeing787Aircraft(
                rec.aircraftId(), rec.callsign(), rec.ownerId(), rec.ownerName(),
                loc, Math.min(config.getFuelMaxCapacity(), rec.fuelCount()));
        ac.setRouteRingsEnabled(rec.routeRingsEnabled());
        if (rec.selectedTakeoffRunwayName() != null) {
            ac.setSelectedTakeoffRunway(rec.selectedTakeoffRunwayName(), rec.selectedTakeoffRunwayReverse());
        }
        if (rec.destinationRunwayName() != null) {
            ac.setDestinationRunway(rec.destinationRunwayName(), rec.destinationRunwayReverse());
        }
        if (rec.autopilotTargetSet()) {
            ac.setAutopilotTarget(rec.autopilotTargetX(), rec.autopilotTargetY(), rec.autopilotTargetZ());
        }
        ac.setLastOccupiedTick(currentTick);
        ac.spawnEntities(plugin, config);
        aircraftById.put(ac.getAircraftId(), ac);
    }

    /**
     * Persists all live (and pending unloaded-world) Boeing 787 aircraft to {@code plugins/Aircrafts/aircrafts.yml}.
     */
    public void saveAllAircrafts() {
        List<AircraftStorage.SavedAircraftRecord> records = new ArrayList<>();
        for (Boeing787Aircraft ac : aircraftById.values()) {
            records.add(AircraftStorage.SavedAircraftRecord.fromLive(ac));
        }
        records.addAll(pendingWorldAircrafts.values());
        AircraftStorage.writeAll(aircraftsFile, records);
    }

    public void start() {
        stop();
        this.simulationTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAll, 1L, 1L);
    }

    public void stop() {
        if (simulationTask != null) {
            simulationTask.cancel();
            simulationTask = null;
        }
    }

    public void despawnAll() {
        scoreboardHud.clearAll();
        for (Boeing787Aircraft ac : new ArrayList<>(aircraftById.values())) {
            for (Player occ : ac.getAllOccupants()) {
                if (ac.isPilot(occ)) {
                    pilotInventoryManager.restoreInventory(occ);
                }
                playerToAircraft.remove(occ.getUniqueId());
            }
            ac.despawnEntities();
        }
        aircraftById.clear();
        playerToAircraft.clear();
    }

    public CockpitScoreboardHud getScoreboardHud() {
        return scoreboardHud;
    }

    public boolean toggleCockpitHud(Player player) {
        boolean enabled = scoreboardHud.toggleHudFor(player);
        player.sendMessage(Component.text("[Cockpit HUD] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Real-time Glass Cockpit Scoreboard HUD "
                        + (enabled ? "ENABLED" : "DISABLED") + ".", enabled ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
        return enabled;
    }

    // -------------------------------------------------------------------------
    // Spawning, Lookup & Removal
    // -------------------------------------------------------------------------

    public Boeing787Aircraft spawnBoeing787(Player owner, String customCallsign) {
        AircraftsConfig config = plugin.getPluginConfig();
        if (!owner.hasPermission("aircrafts.admin")) {
            long owned = aircraftById.values().stream()
                    .filter(a -> a.getOwnerId().equals(owner.getUniqueId()))
                    .count();
            if (owned >= config.getMaxPerPlayer()) {
                owner.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("You already have " + owned + "/" + config.getMaxPerPlayer()
                                + " Boeing 787 aircraft spawned. Remove one with /aircraft remove.", NamedTextColor.RED)));
                return null;
            }
        }

        Location loc = owner.getLocation().clone();
        // Snap cleanly to the supporting ground surface right beneath the player
        RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(loc, config);
        if (surf.validRunwaySurface()) {
            loc.setY(surf.surfaceY());
        }
        loc.setPitch(0f);

        String callsign = (customCallsign != null && !customCallsign.isBlank())
                ? customCallsign.trim()
                : "B787-" + callsignSeq.incrementAndGet();

        UUID id = UUID.randomUUID();
        Boeing787Aircraft ac = new Boeing787Aircraft(
                id, callsign, owner.getUniqueId(), owner.getName(), loc, config.getFuelDefaultSpawnFuel());
        ac.setLastOccupiedTick(currentTick);
        ac.spawnEntities(plugin, config);
        aircraftById.put(id, ac);
        saveAllAircrafts();

        owner.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Spawned Short Boeing 787 ", NamedTextColor.GREEN))
                .append(Component.text(callsign, NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text(" (1 Cockpit + 10 Passenger Seats, Fuel " + ac.getFuelCount()
                        + "/" + config.getFuelMaxCapacity() + ").", NamedTextColor.GRAY)));
        owner.sendMessage(Component.text(" Right-click the front Cockpit Area to pilot (swaps hotbar to flight controls), or mid-cabin to sit as a passenger!", NamedTextColor.YELLOW));
        if (config.isSoundsEnabled()) {
            owner.playSound(loc, Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f);
        }
        return ac;
    }

    public boolean removeAircraft(Boeing787Aircraft ac, Player actor) {
        if (ac == null) return false;
        if (actor != null && !actor.hasPermission("aircrafts.admin") && !ac.getOwnerId().equals(actor.getUniqueId())) {
            actor.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Only the aircraft owner or an admin can remove " + ac.getCallsign() + ".", NamedTextColor.RED)));
            return false;
        }
        for (Player occ : ac.getAllOccupants()) {
            boolean wasPilot = ac.isPilot(occ);
            ac.ejectPlayer(occ);
            playerToAircraft.remove(occ.getUniqueId());
            scoreboardHud.hideFor(occ);
            if (wasPilot) {
                pilotInventoryManager.restoreInventory(occ);
            }
            occ.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Boeing 787 " + ac.getCallsign() + " was removed.", NamedTextColor.YELLOW)));
        }
        ac.despawnEntities();
        aircraftById.remove(ac.getAircraftId());
        saveAllAircrafts();
        if (actor != null) {
            actor.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Removed Boeing 787 " + ac.getCallsign() + ".", NamedTextColor.GREEN)));
        }
        return true;
    }

    public Collection<Boeing787Aircraft> getAllAircraft() {
        return aircraftById.values();
    }

    /**
     * Reveals the Bedrock ArmorStand 3D mirrors of all loaded aircraft to a joining Bedrock (Geyser) player.
     */
    public void syncBedrockVisibilityFor(Player player) {
        if (player == null || !player.isOnline()) return;
        for (Boeing787Aircraft ac : aircraftById.values()) {
            ac.showBedrockMirrorTo(plugin, player);
        }
    }

    public Boeing787Aircraft getAircraft(UUID aircraftId) {
        return aircraftId == null ? null : aircraftById.get(aircraftId);
    }

    public Boeing787Aircraft getAircraftForPlayer(Player player) {
        if (player == null) return null;
        UUID id = playerToAircraft.get(player.getUniqueId());
        if (id != null) {
            Boeing787Aircraft ac = aircraftById.get(id);
            if (ac != null && ac.isOccupant(player)) {
                return ac;
            }
            playerToAircraft.remove(player.getUniqueId());
        }
        return null;
    }

    public Boeing787Aircraft getPilotedAircraft(Player player) {
        Boeing787Aircraft ac = getAircraftForPlayer(player);
        return (ac != null && ac.isPilot(player)) ? ac : null;
    }

    public Boeing787Aircraft findNearestAircraft(Location loc, double maxRadius) {
        if (loc == null || loc.getWorld() == null) return null;
        Boeing787Aircraft best = null;
        double bestDistSq = maxRadius * maxRadius;
        for (Boeing787Aircraft ac : aircraftById.values()) {
            if (ac.getWorld() == null || !ac.getWorld().equals(loc.getWorld())) continue;
            double dx = ac.getX() - loc.getX();
            double dy = ac.getY() - loc.getY();
            double dz = ac.getZ() - loc.getZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = ac;
            }
        }
        return best;
    }

    // -------------------------------------------------------------------------
    // Boarding Cockpit (with Temporary Inventory Swap) & 10 Passenger Seats
    // -------------------------------------------------------------------------

    public boolean boardCockpit(Player player, Boeing787Aircraft ac) {
        if (ac == null) return false;
        AircraftsConfig config = plugin.getPluginConfig();
        if (!ac.areAllEntitiesValid()) {
            ac.ensureEntitiesAlive(plugin, config);
        }
        if (!ac.areAllEntitiesValid()) return false;
        if (ac.isPilot(player)) {
            return true;
        }
        Player currentPilot = ac.getPilot();
        if (currentPilot != null && !currentPilot.getUniqueId().equals(player.getUniqueId())) {
            player.sendMessage(Component.text("[Cockpit] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cockpit is already occupied by " + currentPilot.getName()
                            + ". Right-click the middle fuselage to sit in the 10-seat passenger cabin!", NamedTextColor.YELLOW)));
            return false;
        }

        // Leave any previous aircraft first
        exitAircraft(player, true);

        if (!ac.seatPilot(player)) {
            return false;
        }
        // Face pilot forward out the cockpit windshield ONCE on boarding (free-look afterwards!)
        player.setRotation(ac.getYaw(), 0f);
        playerToAircraft.put(player.getUniqueId(), ac.getAircraftId());
        ac.setLastOccupiedTick(currentTick);

        // Temporarily back up & clear player's inventory and install the 9 flight control items (Slot 4 = Cockpit Menu)
        pilotInventoryManager.enterCockpitHotbar(player);

        player.sendMessage(Component.text("[Cockpit] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Entered Boeing 787 " + ac.getCallsign() + " cockpit! ", NamedTextColor.GREEN))
                .append(Component.text("W/S = Pitch Up/Down, A/D = Steer, Hotbar = Throttle / Gear Lever / Cockpit / Real Inventory / Leave.", NamedTextColor.YELLOW)));
        if (!ac.isAnyEngineRunning()) {
            player.sendMessage(Component.text("[Engines] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                    .append(Component.text("Both GEnx engines are OFF — open Cockpit -> Engines (or /aircraft engine start) to start Left & Right engines!", NamedTextColor.YELLOW)));
        }
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            player.playSound(player.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.8f, 1.2f);
        }
        return true;
    }

    public boolean boardPassenger(Player player, Boeing787Aircraft ac) {
        if (ac == null) return false;
        AircraftsConfig config = plugin.getPluginConfig();
        if (!ac.areAllEntitiesValid()) {
            ac.ensureEntitiesAlive(plugin, config);
        }
        if (!ac.areAllEntitiesValid()) return false;
        if (ac.isOccupant(player)) {
            if (ac.isPilot(player)) {
                player.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.YELLOW)
                        .append(Component.text("You are currently piloting in the cockpit. Exit first to switch to a passenger seat.", NamedTextColor.YELLOW)));
            }
            return true;
        }
        exitAircraft(player, true);

        String seatCode = ac.seatPassenger(player);
        if (seatCode == null) {
            player.sendMessage(Component.text("[Cabin] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("All " + AircraftSeatLayout.PASSENGER_SEAT_COUNT + " passenger seats are full!", NamedTextColor.RED)));
            return false;
        }
        playerToAircraft.put(player.getUniqueId(), ac.getAircraftId());
        ac.setLastOccupiedTick(currentTick);

        player.sendMessage(Component.text("[Cabin] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Seated in Boeing 787 " + ac.getCallsign() + " — Seat ", NamedTextColor.GREEN))
                .append(Component.text(seatCode, NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(Component.text(" (" + ac.getPassengerCount() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT
                        + " passengers). Use /aircraft exit to disembark.", NamedTextColor.GRAY)));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
        }
        return true;
    }

    public boolean exitAircraft(Player player, boolean force) {
        Boeing787Aircraft ac = getAircraftForPlayer(player);
        if (ac == null) {
            // Still ensure inventory isn't stuck in pilot hotbar mode
            if (pilotInventoryManager.isInPilotHotbarMode(player.getUniqueId())) {
                pilotInventoryManager.restoreInventory(player);
            }
            return false;
        }

        boolean wasPilot = ac.isPilot(player);
        boolean inFlightOrMoving = ac.getPhase() == FlightPhase.AIRBORNE
                || ac.getPhase() == FlightPhase.ROTATING
                || (ac.getPhase() != FlightPhase.PARKED && ac.getCurrentSpeedBps() > 4.0);
        if (!force && inFlightOrMoving) {
            player.sendMessage(Component.text(wasPilot ? "[Cockpit] " : "[Cabin] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot exit while aircraft is flying or in motion! Land and come to a stop first.", NamedTextColor.YELLOW)));
            return false;
        }

        ac.ejectPlayer(player);
        playerToAircraft.remove(player.getUniqueId());
        scoreboardHud.hideFor(player);

        if (wasPilot) {
            pilotInventoryManager.restoreInventory(player);
            // If left on ground rolling slowly, bring to safe park
            if (ac.getPhase() == FlightPhase.TAXIING || (ac.getPhase() == FlightPhase.TAKEOFF_ROLL && !ac.isAutopilotEnabled())) {
                ac.resetToParked(currentTick);
            }
            saveAllAircrafts();
        }

        if (player.isOnline() && !player.isDead()) {
            Location safeExit = ac.getSafeExitLocation();
            player.teleport(safeExit);
            player.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                    .append(Component.text(wasPilot
                            ? "Exited cockpit of " + ac.getCallsign() + ". Original inventory restored!"
                            : "Disembarked from Boeing 787 " + ac.getCallsign() + ".", NamedTextColor.GREEN)));
        }
        return true;
    }

    /**
     * Handles unexpected dismount (quit/death/manual shift when parked).
     */
    public void handleForcedCleanup(Player player) {
        Boeing787Aircraft ac = getAircraftForPlayer(player);
        boolean wasPilot = (ac != null && ac.isPilot(player))
                || pilotInventoryManager.isInPilotHotbarMode(player.getUniqueId());
        if (ac != null) {
            ac.ejectPlayer(player);
        }
        playerToAircraft.remove(player.getUniqueId());
        scoreboardHud.hideFor(player);
        if (wasPilot) {
            pilotInventoryManager.restoreInventory(player);
        }
    }

    // -------------------------------------------------------------------------
    // Pilot Flight Actions (Takeoff, Land, Abort, Throttle, Pitch, Autopilot)
    // -------------------------------------------------------------------------

    public void startTakeoffRoll(Player pilot) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("You must be inside a Boeing 787 cockpit to start takeoff!", NamedTextColor.RED)));
            return;
        }
        AircraftsConfig config = plugin.getPluginConfig();
        if (ac.getPhase() == FlightPhase.AIRBORNE) {
            pilot.sendMessage(Component.text("[Takeoff] ", NamedTextColor.YELLOW)
                    .append(Component.text("Aircraft is already airborne!", NamedTextColor.YELLOW)));
            return;
        }
        if (config.isFuelEnabled() && config.isFuelRequireForTakeoff() && ac.getFuelCount() <= 0) {
            pilot.sendMessage(Component.text("[Fuel] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Fuel tank is EMPTY (0/" + config.getFuelMaxCapacity()
                            + ")! Open the Cockpit Menu -> Fuel Tank to load Aviation Oil Fuel.", NamedTextColor.RED)));
            return;
        }
        if (!ac.isAnyEngineRunning()) {
            pilot.sendMessage(Component.text("[Engines] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot start takeoff — both engines are OFF! Open Cockpit -> Engines or run /aircraft engine start.", NamedTextColor.YELLOW)));
            if (config.isSoundsEnabled()) {
                pilot.playSound(pilot.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.6f);
            }
            return;
        }
        if (!ac.isLandingGearDeployed()) {
            pilot.sendMessage(Component.text("[Gear] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Landing gear must be locked DOWN before takeoff!", NamedTextColor.YELLOW)));
            return;
        }

        RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(ac.getLocation(), config);
        if (!surf.validRunwaySurface()) {
            pilot.sendMessage(Component.text("[Takeoff] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Cannot start takeoff here (" + surf.failureReason()
                            + "). Position the Boeing 787 on a flat runway!", NamedTextColor.RED)));
            return;
        }

        // Check selected takeoff runway or auto-detect nearby saved runway
        SavedRunway takeoffRwy = null;
        boolean reverse = false;
        if (ac.getSelectedTakeoffRunwayName() != null) {
            Optional<SavedRunway> sel = runwayRegistry.getRunway(ac.getSelectedTakeoffRunwayName());
            if (sel.isPresent() && sel.get().isComplete() && sel.get().allowsTakeoff()
                    && runwayRegistry.isAtRunwayTakeoffZone(ac.getLocation(), sel.get(), ac.isSelectedTakeoffRunwayReverse())) {
                takeoffRwy = sel.get();
                reverse = ac.isSelectedTakeoffRunwayReverse();
            }
        }
        if (takeoffRwy == null) {
            Optional<RunwayRegistry.NearbyRunwayMatch> near = runwayRegistry.findTakeoffRunwayAt(ac.getLocation());
            if (near.isPresent()) {
                takeoffRwy = near.get().runway();
                reverse = near.get().reverse();
            }
        }

        if (takeoffRwy != null) {
            float rwyYaw = takeoffRwy.getHeadingYaw(reverse);
            ac.setYaw(rwyYaw);
            ac.initRunwayOrigin(takeoffRwy.getEntryX(reverse), surf.surfaceY(), takeoffRwy.getEntryZ(reverse), rwyYaw);
            ac.setTakeoffRunwayName(takeoffRwy.getName());
            ac.setAutoTakeoffActive(ac.isAutopilotEnabled() || ac.isAutopilotTargetSet());
        } else {
            ac.initRunwayOrigin(ac.getX(), surf.surfaceY(), ac.getZ(), ac.getYaw());
            ac.setTakeoffRunwayName(null);
            ac.setAutoTakeoffActive(false);
        }

        ac.setPosition(ac.getX(), surf.surfaceY(), ac.getZ());
        ac.setPitch(0f);
        ac.setRoll(0f);
        ac.setCurrentSpeedBps(config.getTakeoffInitialSpeedBps());
        ac.setThrottlePercent(100.0);
        ac.setAirbrakeActive(false);
        ac.setApproachMode(false);
        ac.setLandingGearDeployed(true);
        ac.setPhase(FlightPhase.TAKEOFF_ROLL, currentTick);

        String rwyDesc = takeoffRwy != null
                ? (" on Runway " + takeoffRwy.getName() + " (" + takeoffRwy.getDesignation(reverse) + ")")
                : "";
        broadcastOccupants(ac, Component.text("[Takeoff] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                .append(Component.text("Boeing 787 " + ac.getCallsign() + " spooling GEnx engines for takeoff" + rwyDesc
                        + " (~" + (int) config.getTakeoffMinRunwayDistance() + "m roll)!", NamedTextColor.WHITE)));
        if (config.isSoundsEnabled()) {
            playOccupantsSound(ac, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.5f, 1.5f);
        }
    }

    public void startLandingApproach(Player pilot) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.RED)
                    .append(Component.text("You must be inside a Boeing 787 cockpit!", NamedTextColor.RED)));
            return;
        }
        if (ac.getPhase() != FlightPhase.AIRBORNE) {
            pilot.sendMessage(Component.text("[Landing] ", NamedTextColor.YELLOW)
                    .append(Component.text("Landing approach can only be engaged while airborne.", NamedTextColor.YELLOW)));
            return;
        }
        ac.setApproachMode(true);
        if (!ac.isLandingGearDeployed()) {
            if (ac.isLandingGearBroken()) {
                broadcastOccupants(ac, Component.text("[GEAR FAULT] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("Landing gear hydraulic system is BROKEN — gear jammed UP! Fix in Cockpit -> Errors!", NamedTextColor.YELLOW)));
            } else {
                ac.startGearTransit(true, currentTick);
            }
        }
        ac.setThrottlePercent(Math.min(ac.getThrottlePercent(), 35.0));
        if (!ac.isAutopilotEnabled()) {
            ac.setAirbrakeActive(true);
        }
        broadcastOccupants(ac, Component.text("[Approach] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text((ac.isLandingGearBroken() && !ac.isLandingGearDeployed()
                        ? "Approach flaps deployed (WARNING: Landing Gear JAMMED UP!). "
                        : "Deploying landing gear & approach flaps! ")
                        + "Line up with a ~"
                        + (int) plugin.getPluginConfig().getLandingTargetRolloutDistance() + "m flat runway.", NamedTextColor.YELLOW)));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            playOccupantsSound(ac, Sound.BLOCK_PISTON_EXTEND, 0.8f, 0.8f);
        }
    }

    // -------------------------------------------------------------------------
    // Landing Gear Controls, Dual Left/Right Engine Controls & System Errors
    // -------------------------------------------------------------------------

    public boolean setLandingGear(Player pilot, Boolean targetDeploy) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Gear] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("You must be seated in the Boeing 787 cockpit!", NamedTextColor.RED)));
            return false;
        }
        boolean wantDeploy = (targetDeploy != null)
                ? targetDeploy
                : (ac.getGearState() == Boeing787Aircraft.LandingGearState.UP
                || ac.getGearState() == Boeing787Aircraft.LandingGearState.RETRACTING);

        if (ac.isLandingGearBroken()) {
            broadcastOccupants(ac, Component.text("[GEAR FAULT] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Landing gear hydraulics BROKEN — jammed "
                            + (ac.isLandingGearDeployed() ? "DOWN" : "UP") + "! Repair in Cockpit -> Errors.", NamedTextColor.YELLOW)));
            if (plugin.getPluginConfig().isSoundsEnabled()) {
                playOccupantsSound(ac, Sound.BLOCK_ANVIL_LAND, 0.6f, 0.5f);
            }
            return false;
        }

        // Weight-on-wheels interlock: cannot retract gear while on ground!
        if (!wantDeploy && ac.getPhase() != FlightPhase.AIRBORNE && ac.getPhase() != FlightPhase.ROTATING) {
            pilot.sendMessage(Component.text("[Gear] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Weight-on-wheels lock — cannot retract landing gear while on the ground!", NamedTextColor.YELLOW)));
            if (plugin.getPluginConfig().isSoundsEnabled()) {
                pilot.playSound(pilot.getLocation(), Sound.BLOCK_LEVER_CLICK, 0.7f, 0.6f);
            }
            return false;
        }

        if (!ac.startGearTransit(wantDeploy, currentTick)) {
            pilot.sendMessage(Component.text("[Gear] ", NamedTextColor.GRAY)
                    .append(Component.text("Landing gear is already " + (wantDeploy ? "DOWN / deploying." : "UP / retracting."), NamedTextColor.GRAY)));
            return false;
        }

        broadcastOccupants(ac, Component.text("[Gear] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text(wantDeploy
                        ? "Lowering landing gear (2.5s hydraulic transit)..."
                        : "Retracting landing gear (2.5s hydraulic transit)...", NamedTextColor.YELLOW)));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            playOccupantsSound(ac, wantDeploy ? Sound.BLOCK_PISTON_EXTEND : Sound.BLOCK_PISTON_CONTRACT, 0.85f, wantDeploy ? 0.75f : 1.05f);
        }
        return true;
    }

    public boolean toggleLandingGear(Player pilot) {
        return setLandingGear(pilot, null);
    }

    public boolean controlEngine(Player pilot, String side, String action) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Engines] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("You must be seated in the Boeing 787 cockpit!", NamedTextColor.RED)));
            return false;
        }
        boolean doLeft = side.equalsIgnoreCase("left") || side.equalsIgnoreCase("1") || side.equalsIgnoreCase("all") || side.equalsIgnoreCase("both");
        boolean doRight = side.equalsIgnoreCase("right") || side.equalsIgnoreCase("2") || side.equalsIgnoreCase("all") || side.equalsIgnoreCase("both");
        if (!doLeft && !doRight) {
            pilot.sendMessage(Component.text("[Engines] Usage: /aircraft engine <start|stop|toggle|fail> [left|right|all]", NamedTextColor.YELLOW));
            return false;
        }

        AircraftsConfig config = plugin.getPluginConfig();
        boolean changed = false;
        String act = action.toLowerCase();

        if (doLeft) {
            changed |= applySingleEngineAction(ac, true, act, config);
        }
        if (doRight) {
            changed |= applySingleEngineAction(ac, false, act, config);
        }
        return changed;
    }

    private boolean applySingleEngineAction(Boeing787Aircraft ac, boolean isLeft, String act, AircraftsConfig config) {
        String label = isLeft ? "Left Engine (ENG 1)" : "Right Engine (ENG 2)";
        Boeing787Aircraft.EngineState state = isLeft ? ac.getLeftEngineState() : ac.getRightEngineState();
        boolean onFire = isLeft ? ac.isLeftEngineOnFire() : ac.isRightEngineOnFire();

        boolean wantStart = act.equals("start") || act.equals("on")
                || (act.equals("toggle") && (state == Boeing787Aircraft.EngineState.OFF || state == Boeing787Aircraft.EngineState.FAILED));
        boolean wantStop = act.equals("stop") || act.equals("off") || act.equals("shutdown")
                || (act.equals("toggle") && (state == Boeing787Aircraft.EngineState.RUNNING || state == Boeing787Aircraft.EngineState.STARTING));
        boolean wantFail = act.equals("fail") || act.equals("break");

        if (wantFail) {
            if (isLeft) ac.failLeftEngine();
            else ac.failRightEngine();
            broadcastOccupants(ac, Component.text("[ENGINE FAILURE] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text(label + " FAILED! Thrust reduced — use A/D rudder trim or repair in Cockpit -> Errors.", NamedTextColor.YELLOW)));
            if (config.isSoundsEnabled()) {
                playOccupantsSound(ac, Sound.ENTITY_GENERIC_EXPLODE, 0.55f, 0.7f);
            }
            return true;
        }

        if (wantStart) {
            if (onFire) {
                broadcastOccupants(ac, Component.text("[ENGINE FIRE] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(label + " is ON FIRE! Extinguish fire in Cockpit -> Errors before restarting.", NamedTextColor.YELLOW)));
                return false;
            }
            if (state == Boeing787Aircraft.EngineState.FAILED) {
                broadcastOccupants(ac, Component.text("[ENGINE FAULT] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(label + " is DAMAGED/FAILED! Repair in Cockpit -> Errors first.", NamedTextColor.YELLOW)));
                return false;
            }
            if (config.isFuelEnabled() && ac.getFuelCount() <= 0) {
                broadcastOccupants(ac, Component.text("[Fuel] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("Cannot start " + label + " — fuel tank is EMPTY!", NamedTextColor.RED)));
                return false;
            }
            boolean ok = isLeft ? ac.startLeftEngine(currentTick) : ac.startRightEngine(currentTick);
            if (ok) {
                broadcastOccupants(ac, Component.text("[Engines] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Starting " + label + " (3s GEnx spool-up)...", NamedTextColor.AQUA)));
                if (config.isSoundsEnabled()) {
                    playOccupantsSound(ac, Sound.BLOCK_BEACON_ACTIVATE, 0.75f, 1.35f);
                }
            }
            return ok;
        }

        if (wantStop) {
            boolean ok = isLeft ? ac.shutdownLeftEngine() : ac.shutdownRightEngine();
            if (ok) {
                broadcastOccupants(ac, Component.text("[Engines] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text("Shut down " + label + ".", NamedTextColor.YELLOW)));
                if (config.isSoundsEnabled()) {
                    playOccupantsSound(ac, Sound.BLOCK_BEACON_DEACTIVATE, 0.7f, 0.8f);
                }
            }
            return ok;
        }
        return false;
    }

    public boolean triggerSystemError(Player pilot, String errorType) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Errors] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("You must be seated in the Boeing 787 cockpit!", NamedTextColor.RED)));
            return false;
        }
        AircraftsConfig config = plugin.getPluginConfig();
        switch (errorType.toLowerCase()) {
            case "leftfire", "eng1fire", "left_fire" -> {
                boolean next = !ac.isLeftEngineOnFire();
                ac.setLeftEngineOnFire(next);
                if (next) {
                    broadcastOccupants(ac, Component.text("[MASTER WARNING — FIRE] ", NamedTextColor.RED, TextDecoration.BOLD)
                            .append(Component.text("LEFT ENGINE (ENG 1) FIRE! Engine lost, flames & heavy smoke trailing!", NamedTextColor.YELLOW)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.ENTITY_BLAZE_SHOOT, 1.0f, 0.6f);
                } else {
                    broadcastOccupants(ac, Component.text("[Fire Bottle] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Left Engine (ENG 1) fire extinguished!", NamedTextColor.GREEN)));
                }
                return true;
            }
            case "rightfire", "eng2fire", "right_fire" -> {
                boolean next = !ac.isRightEngineOnFire();
                ac.setRightEngineOnFire(next);
                if (next) {
                    broadcastOccupants(ac, Component.text("[MASTER WARNING — FIRE] ", NamedTextColor.RED, TextDecoration.BOLD)
                            .append(Component.text("RIGHT ENGINE (ENG 2) FIRE! Engine lost, flames & heavy smoke trailing!", NamedTextColor.YELLOW)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.ENTITY_BLAZE_SHOOT, 1.0f, 0.6f);
                } else {
                    broadcastOccupants(ac, Component.text("[Fire Bottle] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Right Engine (ENG 2) fire extinguished!", NamedTextColor.GREEN)));
                }
                return true;
            }
            case "leftfail", "eng1fail", "left_fail" -> {
                if (ac.getLeftEngineState() == Boeing787Aircraft.EngineState.FAILED) {
                    ac.setLeftEngineOnFire(false);
                    ac.shutdownLeftEngine();
                    broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Left Engine (ENG 1) repaired (ready to restart).", NamedTextColor.GREEN)));
                } else {
                    applySingleEngineAction(ac, true, "fail", config);
                }
                return true;
            }
            case "rightfail", "eng2fail", "right_fail" -> {
                if (ac.getRightEngineState() == Boeing787Aircraft.EngineState.FAILED) {
                    ac.setRightEngineOnFire(false);
                    ac.shutdownRightEngine();
                    broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Right Engine (ENG 2) repaired (ready to restart).", NamedTextColor.GREEN)));
                } else {
                    applySingleEngineAction(ac, false, "fail", config);
                }
                return true;
            }
            case "gear", "gearbroken", "gear_broken" -> {
                boolean next = !ac.isLandingGearBroken();
                ac.setLandingGearBroken(next);
                if (next) {
                    broadcastOccupants(ac, Component.text("[MASTER CAUTION — GEAR] ", NamedTextColor.RED, TextDecoration.BOLD)
                            .append(Component.text("LANDING GEAR HYDRAULICS BROKEN! Gear is jammed "
                                    + (ac.isLandingGearDeployed() ? "DOWN" : "UP") + "!", NamedTextColor.YELLOW)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_ANVIL_LAND, 0.8f, 0.55f);
                } else {
                    broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Landing gear hydraulic system repaired!", NamedTextColor.GREEN)));
                }
                return true;
            }
            case "fuelleak", "fuel", "leak", "fuel_leak" -> {
                boolean next = !ac.isFuelLeakActive();
                ac.setFuelLeakActive(next);
                if (next) {
                    broadcastOccupants(ac, Component.text("[MASTER CAUTION — FUEL] ", NamedTextColor.RED, TextDecoration.BOLD)
                            .append(Component.text("FUEL TANK LEAK DETECTED! Fuel draining rapidly (6x burn rate)!", NamedTextColor.YELLOW)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_LAVA_EXTINGUISH, 0.9f, 0.8f);
                } else {
                    broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Fuel tank leak sealed!", NamedTextColor.GREEN)));
                }
                return true;
            }
            case "ap", "autopilot", "ap_fault" -> {
                boolean next = !ac.isAutopilotBroken();
                ac.setAutopilotBroken(next);
                if (next) {
                    broadcastOccupants(ac, Component.text("[MASTER CAUTION — AP] ", NamedTextColor.RED, TextDecoration.BOLD)
                            .append(Component.text("AUTOPILOT COMPUTER FAILED! Hand-fly the Boeing 787 manually!", NamedTextColor.YELLOW)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 0.5f);
                } else {
                    broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                            .append(Component.text("Autopilot flight computer restored online!", NamedTextColor.GREEN)));
                }
                return true;
            }
            case "fix", "reset", "clear", "repair" -> {
                ac.clearAllSystemErrors();
                if (ac.getPhase() == FlightPhase.AIRBORNE || ac.getPhase() == FlightPhase.ROTATING) {
                    ac.startLeftEngine(currentTick);
                    ac.startRightEngine(currentTick);
                }
                broadcastOccupants(ac, Component.text("[Maintenance] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("All aircraft errors repaired, fires extinguished, and systems restored!", NamedTextColor.GREEN)));
                if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
                return true;
            }
            default -> {
                pilot.sendMessage(Component.text("[Errors] Options: leftfire, rightfire, leftfail, rightfail, gear, fuelleak, ap, fix", NamedTextColor.YELLOW));
                return false;
            }
        }
    }

    public record RunwayOtherSideTarget(
            String runwayName,
            String sideLabel,
            String designation,
            double targetX,
            double targetY,
            double targetZ,
            double distanceBlocks,
            float arrivalYaw
    ) {}

    /**
     * Finds the complete saved runway the aircraft is currently on, closest to, or has selected
     * in its flight plan (same world).
     */
    public Optional<SavedRunway> findRelevantRunwayForTaxi(Boeing787Aircraft ac) {
        if (ac == null || ac.getWorld() == null) return Optional.empty();
        String worldName = ac.getWorld().getName();

        SavedRunway chosen = null;
        double bestEdgeDist = Double.MAX_VALUE;

        // 1. Prefer the runway the aircraft is physically closest to (if within 120m of corridor or 250m of an end)
        for (SavedRunway rwy : runwayRegistry.getCompleteRunwaysInWorld(worldName)) {
            double dStart = Math.hypot(rwy.getStartX() - ac.getX(), rwy.getStartZ() - ac.getZ());
            double dEnd = Math.hypot(rwy.getEndX() - ac.getX(), rwy.getEndZ() - ac.getZ());
            double minEndDist = Math.min(dStart, dEnd);
            double along = FlightMath.alongTrackDistance(
                    rwy.getStartX(), rwy.getStartZ(), rwy.getHeadingYaw(false), ac.getX(), ac.getZ());
            double lateral = FlightMath.lateralCenterlineDrift(
                    rwy.getStartX(), rwy.getStartZ(), rwy.getHeadingYaw(false), ac.getX(), ac.getZ());
            boolean onCorridor = along >= -120.0 && along <= rwy.getLength() + 120.0 && lateral <= 120.0;
            double score = onCorridor ? lateral : (minEndDist + 500.0);
            if (score < bestEdgeDist && (onCorridor || minEndDist <= 250.0)) {
                bestEdgeDist = score;
                chosen = rwy;
            }
        }

        // 2. Fallback to selected takeoff or destination runway in the same world
        if (chosen == null && ac.getSelectedTakeoffRunwayName() != null) {
            SavedRunway rwy = runwayRegistry.getRunway(ac.getSelectedTakeoffRunwayName()).orElse(null);
            if (rwy != null && rwy.isComplete() && worldName.equals(rwy.getWorldName())) {
                chosen = rwy;
            }
        }
        if (chosen == null && ac.getDestinationRunwayName() != null) {
            SavedRunway rwy = runwayRegistry.getRunway(ac.getDestinationRunwayName()).orElse(null);
            if (rwy != null && rwy.isComplete() && worldName.equals(rwy.getWorldName())) {
                chosen = rwy;
            }
        }

        return Optional.ofNullable(chosen);
    }

    /**
     * Resolves the opposite (farther) end of the runway the aircraft is currently on or closest to.
     */
    public Optional<RunwayOtherSideTarget> findOtherSideOfRunway(Boeing787Aircraft ac) {
        return findRelevantRunwayForTaxi(ac).map(rwy -> computeOtherSideTarget(rwy, ac.getX(), ac.getZ()));
    }

    /**
     * Computes a taxi target for a specific side of a saved runway:
     * {@code toEndSide = false} targets the Start side (lined up Start -> End);
     * {@code toEndSide = true} targets the End/Stop side (lined up End -> Start).
     */
    public static RunwayOtherSideTarget computeRunwaySideTarget(SavedRunway rwy, boolean toEndSide, double curX, double curZ) {
        double tx = toEndSide ? rwy.getEndX() : rwy.getStartX();
        double ty = toEndSide ? rwy.getEndY() : rwy.getStartY();
        double tz = toEndSide ? rwy.getEndZ() : rwy.getStartZ();
        double dist = Math.hypot(tx - curX, tz - curZ);
        float arrivalYaw = rwy.getHeadingYaw(toEndSide);
        String designation = rwy.getDesignation(toEndSide);
        String sideLabel = toEndSide ? "End/Stop Side" : "Start Side";
        return new RunwayOtherSideTarget(rwy.getName(), sideLabel, designation, tx, ty, tz, dist, arrivalYaw);
    }

    public static RunwayOtherSideTarget computeOtherSideTarget(SavedRunway rwy, double curX, double curZ) {
        double dStart = Math.hypot(rwy.getStartX() - curX, rwy.getStartZ() - curZ);
        double dEnd = Math.hypot(rwy.getEndX() - curX, rwy.getEndZ() - curZ);
        // Go to whichever end is farther away (the opposite side of the runway!)
        boolean targetIsEnd = dEnd >= dStart;
        return computeRunwaySideTarget(rwy, targetIsEnd, curX, curZ);
    }

    public boolean startAutoTaxiToOtherSide(Player pilot) {
        return startAutoTaxiToRunwaySide(pilot, null);
    }

    /**
     * Starts auto-taxiing to a chosen side of the current/selected runway:
     * {@code targetEndSide = false} -> Start Side, {@code true} -> End/Stop Side, {@code null} -> Other (farther) Side.
     */
    public boolean startAutoTaxiToRunwaySide(Player pilot, Boolean targetEndSide) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Taxi] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("You must be seated in the Boeing 787 cockpit to auto-taxi!", NamedTextColor.RED)));
            return false;
        }
        if (ac.getPhase() != FlightPhase.PARKED && ac.getPhase() != FlightPhase.TAXIING) {
            pilot.sendMessage(Component.text("[Taxi] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Auto-taxi can only be started while parked or taxiing on the ground!", NamedTextColor.RED)));
            return false;
        }

        Optional<SavedRunway> rwyOpt = findRelevantRunwayForTaxi(ac);
        if (rwyOpt.isEmpty()) {
            pilot.sendMessage(Component.text("[Taxi] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("No saved runway found nearby! Place Start & End blocks (/aircraft block <name>) or select a runway in Autopilot.", NamedTextColor.YELLOW)));
            return false;
        }

        SavedRunway rwy = rwyOpt.get();
        RunwayOtherSideTarget target = (targetEndSide == null)
                ? computeOtherSideTarget(rwy, ac.getX(), ac.getZ())
                : computeRunwaySideTarget(rwy, targetEndSide, ac.getX(), ac.getZ());

        if (target.distanceBlocks() < 6.0) {
            ac.setYaw(target.arrivalYaw());
            pilot.sendMessage(Component.text("[Taxi] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Already at " + target.runwayName() + " " + target.sideLabel()
                            + " (RWY " + target.designation() + ") — lined up for takeoff!", NamedTextColor.GREEN)));
            return false;
        }

        String label = target.runwayName() + " " + target.sideLabel() + " (RWY " + target.designation() + ")";
        ac.setTaxiTarget(target.targetX(), target.targetY(), target.targetZ(), label, target.arrivalYaw());
        ac.setPhase(FlightPhase.TAXIING, currentTick);
        ac.setAutopilotEnabled(false);
        ac.setAutolandRolloutActive(false);
        ac.setAirbrakeActive(false);
        ac.setLandingGearDeployed(true);

        broadcastOccupants(ac, Component.text("[Auto-Taxi] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(String.format("Taxiing %.0fm to %s... (Press S or click Abort to stop)",
                        target.distanceBlocks(), label), NamedTextColor.AQUA)));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            playOccupantsSound(ac, Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 1.35f);
        }
        return true;
    }

    public void abortFlightOperation(Player pilot) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) {
            pilot.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.RED)
                    .append(Component.text("You must be inside a Boeing 787 cockpit!", NamedTextColor.RED)));
            return;
        }
        if (ac.getPhase() == FlightPhase.TAKEOFF_ROLL || ac.getPhase() == FlightPhase.TAXIING) {
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Abort] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Ground roll aborted — brakes applied, aircraft parked.", NamedTextColor.YELLOW)));
        } else if (ac.getPhase() == FlightPhase.AIRBORNE) {
            ac.setAutopilotEnabled(false);
            ac.setAutolandFinalActive(false);
            ac.setAutoTakeoffActive(false);
            ac.setThrottlePercent(20.0);
            ac.setAirbrakeActive(true);
            pilot.sendMessage(Component.text("[Abort] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Autopilot disengaged, throttle cut to 20%, airbrakes deployed.", NamedTextColor.YELLOW)));
        } else {
            ac.setAutopilotEnabled(false);
            pilot.sendMessage(Component.text("[Abort] ", NamedTextColor.GRAY)
                    .append(Component.text("Autopilot disengaged.", NamedTextColor.GRAY)));
        }
    }

    public void recordShiftBrake(Boeing787Aircraft ac) {
        if (ac != null) {
            ac.markShiftBrake(currentTick);
        }
    }

    public void adjustThrottle(Player pilot, double deltaPercent) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        ac.setThrottlePercent(ac.getThrottlePercent() + deltaPercent);
        pilot.sendActionBar(Component.text(String.format("[Throttle] %.0f%%", ac.getThrottlePercent()),
                NamedTextColor.YELLOW, TextDecoration.BOLD));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            pilot.playSound(pilot.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, deltaPercent > 0 ? 1.3f : 0.9f);
        }
    }

    public void setThrottle(Player pilot, double percent) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        ac.setThrottlePercent(percent);
    }

    public void adjustManualPitch(Player pilot, float deltaMcPitch) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        if (ac.getPhase() != FlightPhase.AIRBORNE) {
            pilot.sendActionBar(Component.text("[Pitch] Aircraft must be airborne to adjust pitch.", NamedTextColor.GRAY));
            return;
        }
        if (ac.isAutopilotEnabled()) {
            ac.setAutopilotEnabled(false);
            pilot.sendMessage(Component.text("[Autopilot] ", NamedTextColor.YELLOW)
                    .append(Component.text("Manual pitch input disengaged Autopilot.", NamedTextColor.YELLOW)));
        }
        float next = Math.max(-35.0f, Math.min(35.0f, ac.getPitch() + deltaMcPitch));
        ac.setPitch(next);
        pilot.sendActionBar(Component.text(String.format("[Pitch] %+.0f° (%s)",
                FlightMath.toAviationPitchDeg(next), next < 0 ? "NOSE UP" : (next > 0 ? "NOSE DOWN" : "LEVEL")),
                NamedTextColor.AQUA, TextDecoration.BOLD));
    }

    public void toggleAirbrakes(Player pilot) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        ac.setAirbrakeActive(!ac.isAirbrakeActive());
        pilot.sendActionBar(Component.text("[Brakes] " + (ac.isAirbrakeActive() ? "ENGAGED" : "RELEASED"),
                ac.isAirbrakeActive() ? NamedTextColor.GOLD : NamedTextColor.GREEN, TextDecoration.BOLD));
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            pilot.playSound(pilot.getLocation(), Sound.BLOCK_LEVER_CLICK, 0.7f, ac.isAirbrakeActive() ? 0.8f : 1.2f);
        }
    }

    public void setAutopilotDestinationXyz(Player pilot, double x, double y, double z, boolean enableNow) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        ac.setAutopilotTarget(x, y, z);
        ac.setDestinationRunway(null, false);
        ac.setAutolandFinalActive(false);
        if (enableNow) {
            ac.setAutopilotEnabled(true);
        }
        pilot.sendMessage(Component.text("[Autopilot] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text(String.format("Destination set to (%.0f, %.0f, %.0f) | AP: %s",
                        x, y, z, ac.isAutopilotEnabled() ? "ON" : "STANDBY"), NamedTextColor.WHITE)));
    }

    public void selectTakeoffRunway(Player pilot, SavedRunway rwy, boolean reverse) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null || rwy == null) return;
        ac.setSelectedTakeoffRunway(rwy.getName(), reverse);
        pilot.sendMessage(Component.text("[Flight Plan] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                .append(Component.text("Takeoff runway set to " + rwy.getName()
                        + " (RWY " + rwy.getDesignation(reverse) + (reverse ? " / Reverse" : " / Normal") + ").", NamedTextColor.WHITE)));
    }

    public void selectLandingRunway(Player pilot, SavedRunway rwy, boolean reverse, boolean enableAp) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null || rwy == null) return;
        ac.setDestinationRunway(rwy.getName(), reverse);
        ac.setAutopilotTarget(rwy.getEntryX(reverse), rwy.getEntryY(reverse), rwy.getEntryZ(reverse));
        ac.setAutolandFinalActive(false);
        if (enableAp) {
            ac.setAutopilotEnabled(true);
        }
        pilot.sendMessage(Component.text("[Flight Plan] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Landing runway set to " + rwy.getName()
                        + " (RWY " + rwy.getDesignation(reverse) + (reverse ? " / Reverse" : " / Normal")
                        + ") | AP: " + (ac.isAutopilotEnabled() ? "ON" : "STANDBY"), NamedTextColor.WHITE)));
    }

    public void toggleAutopilot(Player pilot) {
        Boeing787Aircraft ac = getPilotedAircraft(pilot);
        if (ac == null) return;
        if (!ac.isAutopilotEnabled()) {
            if (ac.isAutopilotBroken()) {
                pilot.sendMessage(Component.text("[AP FAULT] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("Autopilot computer is FAILED! Repair it in Cockpit -> Errors first.", NamedTextColor.YELLOW)));
                return;
            }
            if (!ac.isAutopilotTargetSet()) {
                pilot.sendMessage(Component.text("[Autopilot] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text("Set a destination XYZ or Landing Runway first!", NamedTextColor.RED)));
                return;
            }
            ac.setAutopilotEnabled(true);
            pilot.sendMessage(Component.text("[Autopilot] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Autopilot ENGAGED (Cruise ~Y" + (int) plugin.getPluginConfig().getAutopilotCruiseAltitudeY() + ").", NamedTextColor.GREEN)));
        } else {
            ac.setAutopilotEnabled(false);
            ac.setAutolandFinalActive(false);
            pilot.sendMessage(Component.text("[Autopilot] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Autopilot DISENGAGED — manual control.", NamedTextColor.YELLOW)));
        }
    }

    // -------------------------------------------------------------------------
    // Main 20Hz Physics Simulation Tick (No Player Elytra Needed!)
    // -------------------------------------------------------------------------

    private void tickAll() {
        currentTick++;
        AircraftsConfig config = plugin.getPluginConfig();
        List<Boeing787Aircraft> snapshot = new ArrayList<>(aircraftById.values());

        for (Boeing787Aircraft ac : snapshot) {
            if (ac.getWorld() == null) {
                aircraftById.remove(ac.getAircraftId());
                continue;
            }
            if (ac.getPhase() == FlightPhase.PARKED) {
                if (!ac.areAllEntitiesValid()) {
                    ac.ensureEntitiesAlive(plugin, config);
                    if (!ac.areFlightCoreEntitiesValid()) {
                        continue;
                    }
                }
            } else {
                // During flight, ONLY require core entities (cockpitSeat + bodyDisplay) so
                // parked hitboxes/labels never interrupt or stop flight!
                if (!ac.areFlightCoreEntitiesValid()) {
                    ac.ensureEntitiesAlive(plugin, config);
                    if (!ac.areFlightCoreEntitiesValid()) {
                        continue;
                    }
                }
            }

            if (ac.isOccupied()) {
                ac.setLastOccupiedTick(currentTick);
            } else if (config.getIdleDespawnMinutes() > 0 && ac.getPhase() == FlightPhase.PARKED) {
                long idleTicks = currentTick - ac.getLastOccupiedTick();
                if (idleTicks >= config.getIdleDespawnMinutes() * 60L * 20L) {
                    removeAircraft(ac, null);
                    continue;
                }
            }

            String runwayWarning = null;
            RunwayAnalyzer.GpwsThreat gpwsThreat = RunwayAnalyzer.GpwsThreat.CLEAR;

            // Tick hydraulic landing gear transit & dual Left/Right GEnx engines
            if (ac.tickLandingGear(currentTick)) {
                boolean nowDown = ac.isLandingGearDeployed();
                broadcastOccupants(ac, Component.text("[Gear] ", nowDown ? NamedTextColor.GREEN : NamedTextColor.AQUA, TextDecoration.BOLD)
                        .append(Component.text(nowDown ? "Landing gear DOWN & LOCKED (3 Green)!" : "Landing gear UP & LOCKED!", NamedTextColor.WHITE)));
                if (config.isSoundsEnabled()) {
                    playOccupantsSound(ac, Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 0.75f, nowDown ? 0.9f : 1.25f);
                }
            }
            boolean hasFuelNow = !config.isFuelEnabled() || ac.getFuelCount() > 0;
            int engineStartedMask = ac.tickEngines(currentTick, hasFuelNow);
            if ((engineStartedMask & 1) != 0) {
                broadcastOccupants(ac, Component.text("[ENG 1] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Left GEnx engine STABILIZED at IDLE!", NamedTextColor.WHITE)));
                if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.3f);
            }
            if ((engineStartedMask & 2) != 0) {
                broadcastOccupants(ac, Component.text("[ENG 2] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Right GEnx engine STABILIZED at IDLE!", NamedTextColor.WHITE)));
                if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.45f);
            }

            // Fuel leak drains onboard fuel even when parked or coasting!
            if (ac.isFuelLeakActive() && ac.getFuelCount() > 0) {
                burnFuelTick(ac, config, 5.0);
            }

            // Periodic master warning fire bell while an engine is on fire
            if ((ac.isLeftEngineOnFire() || ac.isRightEngineOnFire()) && ac.isOccupied()
                    && (currentTick - ac.getLastErrorAlarmTick() >= 45L)) {
                ac.setLastErrorAlarmTick(currentTick);
                if (config.isSoundsEnabled()) {
                    playOccupantsSound(ac, Sound.BLOCK_BELL_USE, 0.9f, 1.5f);
                }
            }

            switch (ac.getPhase()) {
                case PARKED -> tickParked(ac, config);
                case TAKEOFF_ROLL -> runwayWarning = tickTakeoffRoll(ac, config);
                case ROTATING -> tickRotating(ac, config);
                case AIRBORNE -> gpwsThreat = tickAirborne(ac, config);
                case LANDING_ROLL -> runwayWarning = tickLandingRoll(ac, config);
                case TAXIING -> tickTaxiing(ac, config);
            }

            // Always sync the 3D Boeing 787 body, pilot seat, 10 passenger seats & hitboxes
            ac.syncEntities(config);

            // Jet engine contrails, thrust flames, engine fire flames/smoke & fuel leak trail
            if (config.isParticlesEnabled() && (ac.getPhase() != FlightPhase.PARKED || ac.isAnyEngineRunning()
                    || ac.hasEngineFailure() || ac.isLeftEngineOnFire() || ac.isRightEngineOnFire() || ac.isFuelLeakActive())) {
                spawnEngineEffects(ac, config);
            }

            // 3D holographic navigation route circles every 4 ticks (5Hz)
            if (ac.isOccupied() && currentTick % 4L == 0L
                    && (ac.isAutopilotTargetSet() || ac.isTaxiTargetSet())) {
                SavedRunway destRwy = ac.getDestinationRunwayName() != null
                        ? runwayRegistry.getRunway(ac.getDestinationRunwayName()).orElse(null)
                        : null;
                RouteNavigationRenderer.renderForAircraft(ac, destRwy, config);
            }

            // Cockpit & Cabin HUD (ActionBar + Right-Side Glass Cockpit Scoreboard) every 2 ticks (10Hz)
            if (ac.isOccupied() && (currentTick - ac.getLastHudTick() >= 2L)) {
                ac.setLastHudTick(currentTick);
                AircraftHud.sendCockpitTelemetry(ac, config, runwayWarning, gpwsThreat);
                scoreboardHud.updateForAircraft(ac, config, runwayWarning, gpwsThreat);
            }
        }

        // Periodically clean up scoreboards for any players no longer inside an aircraft
        if (currentTick % 10L == 0L) {
            scoreboardHud.cleanupNonOccupants(playerToAircraft.keySet());
        }
    }

    private void tickParked(Boeing787Aircraft ac, AircraftsConfig config) {
        ac.setCurrentSpeedBps(0.0);
        ac.setVelocityBpt(new Vector(0, 0, 0));
        ac.setPitch(0f);
        ac.setRoll(0f);
        ac.setLandingGearDeployed(true);

        // On ground: W = taxi forward, S = pushback/reverse backward, A/D = nose-wheel steer!
        Player pilot = ac.getPilot();
        if (pilot != null) {
            Input in = pilot.getCurrentInput();
            if (in.isLeft()) {
                ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() - 2.5f));
            } else if (in.isRight()) {
                ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() + 2.5f));
            }

            double moveSign = 0.0;
            if (in.isForward() && !in.isBackward()) {
                moveSign = 1.0;
            } else if (in.isBackward() && !in.isForward()) {
                moveSign = -1.0;
            }

            if (moveSign != 0.0) {
                double taxiSpeed = moveSign > 0.0
                        ? Math.max(6.0, config.getLandingTaxiSpeedBps())
                        : Math.max(4.0, config.getLandingTaxiSpeedBps() * 0.65);
                double stepBpt = taxiSpeed / FlightMath.TICKS_PER_SECOND;
                Vector dir = FlightMath.horizontalDirectionFromYaw(ac.getYaw()).multiply(moveSign);
                float checkYaw = moveSign > 0.0 ? ac.getYaw() : FlightMath.wrapDegrees(ac.getYaw() + 180.0f);

                double nx = ac.getX() + dir.getX() * stepBpt;
                double nz = ac.getZ() + dir.getZ() * stepBpt;
                Location nextLoc = new Location(ac.getWorld(), nx, ac.getY(), nz, ac.getYaw(), 0f);
                RunwayAnalyzer.SurfaceCheck sc = RunwayAnalyzer.checkSurfaceUnder(nextLoc, config);
                if (sc.validRunwaySurface() && !RunwayAnalyzer.hasImmediateObstacleAhead(nextLoc, checkYaw)) {
                    ac.setPosition(nx, sc.surfaceY(), nz);
                    ac.setVelocityBpt(dir.multiply(stepBpt));
                    ac.setCurrentSpeedBps(taxiSpeed);
                }
            }
        }
    }

    private String tickTakeoffRoll(Boeing787Aircraft ac, AircraftsConfig config) {
        Player pilot = ac.getPilot();
        Input in = pilot != null ? pilot.getCurrentInput() : null;

        // Fuel consumption during takeoff roll
        if (!burnFuelTick(ac, config, config.getFuelBoostBurnMultiplier())) {
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Fuel] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("Fuel exhausted! Takeoff roll aborted.", NamedTextColor.RED)));
            return null;
        }

        // Steering: Auto-Takeoff tracks centerline automatically; manual uses A/D
        if (ac.isAutoTakeoffActive()) {
            float steerYaw = FlightMath.computeCenterlineSteerYaw(
                    ac.getRunwayStartX(), ac.getRunwayStartZ(), ac.getRunwayHeadingYaw(),
                    ac.getX(), ac.getZ());
            ac.setYaw(steerYaw);
        } else if (in != null) {
            if (in.isLeft()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() - 1.6f));
            if (in.isRight()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() + 1.6f));
        }

        double engineMult = ac.getEngineThrustMultiplier();
        boolean braking = ac.isAirbrakeActive() || ac.getThrottlePercent() <= 10.0;
        boolean accelerating = !braking && engineMult > 0.0 && (ac.isAutoTakeoffActive() || ac.getThrottlePercent() >= 50.0);

        double baseTakeoffAccel = config.isTakeoffAutoScaleAccel()
                ? FlightMath.computeTakeoffAccelerationForDistance(
                        config.getTakeoffInitialSpeedBps(),
                        config.getTakeoffLiftoffSpeedBps(),
                        config.getTakeoffMinRunwayDistance())
                : config.getTakeoffAccelBps2();
        double effectiveTakeoffAccel = baseTakeoffAccel * Math.max(0.1, engineMult);

        double nextSpeed = FlightMath.updateTakeoffSpeed(
                ac.getCurrentSpeedBps(), accelerating, braking,
                effectiveTakeoffAccel, config.getTakeoffCoastDecelBps2(),
                config.getTakeoffLiftoffSpeedBps(), FlightMath.TICK_DT);
        ac.setCurrentSpeedBps(nextSpeed);

        Vector dir = FlightMath.horizontalDirectionFromYaw(ac.getYaw());
        double stepBpt = nextSpeed / FlightMath.TICKS_PER_SECOND;
        double nx = ac.getX() + dir.getX() * stepBpt;
        double nz = ac.getZ() + dir.getZ() * stepBpt;
        int ncx = ((int) Math.floor(nx)) >> 4;
        int ncz = ((int) Math.floor(nz)) >> 4;
        if (!ac.getWorld().isChunkLoaded(ncx, ncz)) {
            ac.getWorld().getChunkAtAsync(ncx, ncz);
            return "LOADING CHUNK AHEAD...";
        }
        Location probe = new Location(ac.getWorld(), nx, ac.getY(), nz, ac.getYaw(), 0f);

        // Wall / building impact check during high-speed takeoff roll
        if (RunwayAnalyzer.hasImmediateObstacleAhead(probe, ac.getYaw())) {
            if (nextSpeed >= config.getFuelWallCrashMinSpeedBps()) {
                triggerCrashExplosion(ac, config, "Runway Obstacle / Building Impact", nextSpeed);
                return null;
            }
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Takeoff] ", NamedTextColor.RED)
                    .append(Component.text("Obstacle ahead — takeoff roll stopped.", NamedTextColor.RED)));
            return null;
        }

        RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(probe, config);
        if (!surf.validRunwaySurface() || !FlightMath.isFlatElevation(ac.getRunwayStartY(), surf.surfaceY(), config.getTakeoffFlatnessToleranceY())) {
            if (nextSpeed >= config.getLandingOverrunCrashSpeedBps()) {
                triggerCrashExplosion(ac, config, "Runway Excursion / Rough Terrain", nextSpeed);
                return null;
            }
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Takeoff] ", NamedTextColor.RED)
                    .append(Component.text("Left flat runway surface — takeoff aborted.", NamedTextColor.RED)));
            return null;
        }

        // Heading & centerline drift check
        if (!FlightMath.isHeadingAligned(ac.getRunwayHeadingYaw(), ac.getYaw(), config.getTakeoffMaxHeadingDevDeg())
                || FlightMath.lateralCenterlineDrift(ac.getRunwayStartX(), ac.getRunwayStartZ(), ac.getRunwayHeadingYaw(), nx, nz)
                > config.getTakeoffMaxCenterlineDrift()) {
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Takeoff] ", NamedTextColor.RED)
                    .append(Component.text("Veered off runway centerline — takeoff aborted!", NamedTextColor.RED)));
            return null;
        }

        ac.setPosition(nx, surf.surfaceY(), nz);
        ac.setVelocityBpt(dir.clone().multiply(stepBpt));

        double dist = Math.max(ac.getRunwayDistanceTraveled() + stepBpt,
                FlightMath.alongTrackDistance(ac.getRunwayStartX(), ac.getRunwayStartZ(), ac.getRunwayHeadingYaw(), nx, nz));
        ac.setRunwayDistanceTraveled(dist);

        // Rotate automatically once liftoff speed VR AND ~1500m runway distance are reached!
        if (FlightMath.isTakeoffReady(nextSpeed, config.getTakeoffLiftoffSpeedBps(), dist, config.getTakeoffMinRunwayDistance())) {
            ac.setPhase(FlightPhase.ROTATING, currentTick);
            broadcastOccupants(ac, Component.text("[V1 / ROTATE] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Liftoff! Boeing 787 " + ac.getCallsign() + " rotating off the runway!", NamedTextColor.AQUA)));
            if (config.isSoundsEnabled()) {
                playOccupantsSound(ac, Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 0.75f);
            }
            return null;
        }

        RunwayAnalyzer.AheadScanResult scan = RunwayAnalyzer.scanRunwayAhead(
                probe, ac.getYaw(), ac.getRunwayStartY(),
                config.getTakeoffFlatnessToleranceY(), config.getTakeoffLookaheadScanBlocks(), config);
        return scan.clear() ? null : scan.warning();
    }

    private void tickRotating(Boeing787Aircraft ac, AircraftsConfig config) {
        // Smoothly pitch nose up over ~1.5 seconds (30 ticks) into climb
        float targetMcPitch = (float) (-config.getTakeoffLiftoffClimbPitchDeg());
        float nextPitch = ac.getPitch() + (targetMcPitch - ac.getPitch()) * 0.14f;
        ac.setPitch(nextPitch);

        double speedBpt = Math.max(config.getTakeoffLiftoffSpeedBps(), ac.getCurrentSpeedBps()) / FlightMath.TICKS_PER_SECOND;
        double yawRad = Math.toRadians(ac.getYaw());
        double pitchRad = Math.toRadians(nextPitch);
        Vector vel = new Vector(
                -Math.sin(yawRad) * Math.cos(pitchRad) * speedBpt,
                -Math.sin(pitchRad) * speedBpt,
                Math.cos(yawRad) * Math.cos(pitchRad) * speedBpt
        );

        ac.setPreviousVelocityBpt(ac.getVelocityBpt());
        ac.setVelocityBpt(vel);
        ac.setPosition(ac.getX() + vel.getX(), ac.getY() + vel.getY(), ac.getZ() + vel.getZ());
        ac.setCurrentSpeedBps(vel.length() * FlightMath.TICKS_PER_SECOND);

        if (currentTick - ac.getPhaseStartTick() >= 30L) {
            ac.setPhase(FlightPhase.AIRBORNE, currentTick);
            ac.setAutoTakeoffActive(false);
            // Autopilot automatically retracts gear on positive climb (manual pilots use Gear Lever / Cockpit!)
            if (ac.isAutopilotEnabled() && !ac.isLandingGearBroken()) {
                ac.startGearTransit(false, currentTick);
            }
            if (ac.isAutopilotTargetSet() && ac.isAutopilotEnabled()) {
                broadcastOccupants(ac, Component.text("[Autopilot] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                        .append(Component.text("Gear UP — climbing to cruise altitude Y"
                                + (int) config.getAutopilotCruiseAltitudeY() + "!", NamedTextColor.WHITE)));
            }
        }
    }

    private RunwayAnalyzer.GpwsThreat tickAirborne(Boeing787Aircraft ac, AircraftsConfig config) {
        Player pilot = ac.getPilot();
        Input in = pilot != null ? pilot.getCurrentInput() : null;

        // Fuel consumption (scaled by running engines: 2 engines=1.0x, 1 engine=0.55x, 0 engines=0.0x)
        double engineBurnFactor = ac.getEngineThrustMultiplier();
        boolean hasFuel = engineBurnFactor <= 0.0
                || burnFuelTick(ac, config, engineBurnFactor * (ac.getThrottlePercent() > 80.0 ? config.getFuelBoostBurnMultiplier() : 1.0));
        if (!hasFuel && ac.getThrottlePercent() > 0.0) {
            ac.setThrottlePercent(0.0);
            ac.flameoutBothEngines();
            broadcastOccupants(ac, Component.text("[Fuel] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text("OUT OF FUEL! Both GEnx engines flamed out — glide to a flat runway!", NamedTextColor.RED)));
        }

        float prevYaw = ac.getYaw();
        Vector nextVel;

        if (ac.isAutopilotEnabled() && ac.isAutopilotTargetSet()) {
            nextVel = stepAutopilotAirborne(ac, config);
        } else {
            nextVel = stepManualAirborne(ac, config, in, hasFuel);
        }

        // Smooth banking roll into turns!
        double yawDeltaDeg = FlightMath.normalizeAngleDelta(prevYaw, ac.getYaw());
        float targetRoll = (float) Math.max(-config.getMaxBankRollDeg(),
                Math.min(config.getMaxBankRollDeg(), yawDeltaDeg * 10.0));
        ac.setRoll(ac.getRoll() + (targetRoll - ac.getRoll()) * 0.16f);

        ac.setPreviousVelocityBpt(ac.getVelocityBpt());
        ac.setVelocityBpt(nextVel);
        ac.setCurrentSpeedBps(nextVel.length() * FlightMath.TICKS_PER_SECOND);

        // Next 3D position — never stop dead in mid-air; pre-fetched chunks keep ahead loaded!
        double nx = ac.getX() + nextVel.getX();
        double ny = ac.getY() + nextVel.getY();
        double nz = ac.getZ() + nextVel.getZ();
        Location nextLoc = new Location(ac.getWorld(), nx, ny, nz, ac.getYaw(), ac.getPitch());

        // 1. Building / Wall collision check
        double horizSpeedBps = Math.hypot(nextVel.getX(), nextVel.getZ()) * FlightMath.TICKS_PER_SECOND;
        if (horizSpeedBps >= config.getFuelWallCrashMinSpeedBps()
                && RunwayAnalyzer.hasAirborneWallCollision(ac.getLocation(), nextVel)) {
            triggerCrashExplosion(ac, config, "Building / Wall Collision", ac.getCurrentSpeedBps());
            return RunwayAnalyzer.GpwsThreat.CLEAR;
        }

        // 2. Ground / Water / Touchdown check (only inspect when chunk is loaded — never stall cruise!)
        int ncx = ((int) Math.floor(nx)) >> 4;
        int ncz = ((int) Math.floor(nz)) >> 4;
        double agl = 100.0;
        if (ac.getWorld().isChunkLoaded(ncx, ncz)) {
            RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(nextLoc, config);
            agl = RunwayAnalyzer.heightAboveGround(nextLoc, 4.0);
            if (ny <= surf.surfaceY() + 0.15 && agl <= 0.35) {
                double descentBps = Math.max(0.0, -nextVel.getY() * FlightMath.TICKS_PER_SECOND);
                // Belly landing crash if landing gear is NOT locked DOWN!
                if (!ac.isLandingGearDeployed()) {
                    triggerCrashExplosion(ac, config, "Belly Landing (Landing Gear UP!)",
                            Math.max(ac.getCurrentSpeedBps(), 25.0));
                    return RunwayAnalyzer.GpwsThreat.CLEAR;
                }
                // Check water / lava / hard crash vs safe runway touchdown
                if (!surf.validRunwaySurface() || descentBps > config.getLandingMaxSafeDescentBps()) {
                    triggerCrashExplosion(ac, config,
                            !surf.validRunwaySurface() ? ("Impact on " + surf.failureReason()) : "Hard Crash Landing",
                            Math.max(ac.getCurrentSpeedBps(), descentBps * 2.0));
                    return RunwayAnalyzer.GpwsThreat.CLEAR;
                }

                // Safe runway touchdown -> enter Landing Rollout!
                beginLandingRollout(ac, config, surf.surfaceY(), horizSpeedBps);
                return RunwayAnalyzer.GpwsThreat.CLEAR;
            }
        }

        // Low-altitude "TOO LOW — GEAR!" caution alert when descending below 45m AGL with gear UP
        if (!ac.isLandingGearDeployed() && nextVel.getY() < -0.04) {
            double warnAgl = RunwayAnalyzer.heightAboveGround(nextLoc, 48.0);
            if (warnAgl <= 45.0 && (currentTick - ac.getLastGearWarnTick() >= 50L)) {
                ac.setLastGearWarnTick(currentTick);
                if (config.isSoundsEnabled()) {
                    playOccupantsSound(ac, Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 0.65f);
                }
                broadcastOccupants(ac, Component.text("[TOO LOW — GEAR!] ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(ac.isLandingGearBroken()
                                ? "Landing gear JAMMED UP! Repair in Cockpit -> Errors before touching down!"
                                : "Deploy landing gear (Hotbar Gear Lever / /aircraft gear down) before landing!", NamedTextColor.YELLOW)));
            }
        }

        // Apply position update
        ac.setPosition(nx, ny, nz);

        // 3. GPWS Terrain / Water / Lava Pull-Up Scan
        if (config.isGpwsEnabled() && ac.getCurrentSpeedBps() >= config.getGpwsMinAlertSpeedBps()) {
            boolean safeLandingDir = ac.isAutolandFlaring()
                    || ac.isAutolandFinalActive()
                    || (ac.isApproachMode() && ac.getPitch() > -10f && ac.getPitch() < 16f)
                    || RunwayAnalyzer.isSafeLandingDescent(
                            nextLoc, nextVel, ac.getPitch(), config.getLandingMaxSafeDescentBps(), config);
            Vector lookDir = directionFromYawPitch(ac.getYaw(), ac.getPitch());
            RunwayAnalyzer.GpwsThreat threat = RunwayAnalyzer.checkGpwsThreat(
                    nextLoc, nextVel, lookDir,
                    config.getGpwsForwardLookaheadSeconds(),
                    config.getGpwsLowAltitudeBlocks(),
                    config.getGpwsLavaWarningExtraBlocks(),
                    safeLandingDir
            );
            ac.setLastGpwsHazard(threat.hazard());
            if (threat.isDanger()) {
                AircraftHud.triggerGpwsAlert(ac, config, threat, currentTick);
            }
            return threat;
        }
        return RunwayAnalyzer.GpwsThreat.CLEAR;
    }

    private Vector stepManualAirborne(Boeing787Aircraft ac, AircraftsConfig config, Input in, boolean hasFuel) {
        if (in != null) {
            double yawStep = config.getManualYawRateDegPerSec() * FlightMath.TICK_DT;
            if (in.isLeft()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() - (float) yawStep));
            if (in.isRight()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() + (float) yawStep));

            // W = Point Nose UP (climb), S = Point Nose DOWN (descend); throttle uses hotbar icons!
            float pitchStep = (float) (config.getManualPitchRateDegPerSec() * FlightMath.TICK_DT);
            if (in.isForward()) {
                ac.setPitch(Math.max(-35.0f, ac.getPitch() - pitchStep));
            } else if (in.isBackward()) {
                ac.setPitch(Math.min(35.0f, ac.getPitch() + pitchStep));
            }
        }

        // Deploy airbrakes smoothly while holding Shift in manual flight
        boolean shiftAirbrake = (in != null && in.isSneak()) || ac.isShiftBrakeHeld(currentTick);
        if (!ac.isAutopilotEnabled()) {
            ac.setAirbrakeActive(shiftAirbrake);
        }

        // Asymmetric single-engine yaw pull when only Left or Right engine is running
        double asymDir = ac.getAsymmetricYawDirection();
        if (asymDir != 0.0 && hasFuel && ac.getThrottlePercent() > 15.0) {
            double yawPullDeg = asymDir * (ac.getThrottlePercent() / 100.0) * 8.0 * FlightMath.TICK_DT;
            ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() + (float) yawPullDeg));
        }

        // Gentle pitch self-stabilization when approach mode or level flight
        double yawRad = Math.toRadians(ac.getYaw());
        double pitchRad = Math.toRadians(ac.getPitch());
        Vector forward = new Vector(
                -Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad),
                Math.cos(yawRad) * Math.cos(pitchRad)
        ).normalize();

        double curSpeedBps = Math.max(6.0, ac.getCurrentSpeedBps());
        double engineMult = ac.getEngineThrustMultiplier();
        boolean enginesActive = hasFuel && engineMult > 0.0;
        double throttleFrac = enginesActive ? (ac.getThrottlePercent() / 100.0) * engineMult : 0.0;
        // Extended or transiting landing gear adds aerodynamic drag (~18% max speed reduction)
        double gearSpeedFactor = ac.isLandingGearLockedUp() ? 1.0 : 0.82;
        double effectiveMaxSpeed = config.getFlightMaxSpeedBps() * gearSpeedFactor;
        double targetSpeedBps = ac.isApproachMode()
                ? config.getFlightApproachTargetSpeedBps()
                : (config.getFlightStallSpeedBps() * 0.9
                + (effectiveMaxSpeed - config.getFlightStallSpeedBps() * 0.9) * throttleFrac);

        // Gravity / climb energy exchange + gear aerodynamic drag
        double aviationPitchDeg = FlightMath.toAviationPitchDeg(ac.getPitch());
        double gravityAccelBps2 = -Math.sin(Math.toRadians(aviationPitchDeg)) * 6.5;
        double engineAccelBps2 = (targetSpeedBps - curSpeedBps) * (enginesActive ? (0.55 * engineMult) : 0.14);
        double brakeDecelBps2 = (ac.isAirbrakeActive() ? config.getFlightAirbrakeDecelBps2() : 0.0)
                + (ac.isLandingGearLockedUp() ? 0.0 : 1.4);

        double nextSpeedBps = curSpeedBps + (engineAccelBps2 + gravityAccelBps2 - brakeDecelBps2) * FlightMath.TICK_DT;
        nextSpeedBps = Math.max(4.0, Math.min(config.getFlightOverspeedBps() * 1.15, nextSpeedBps));

        Vector baseVel = forward.multiply(nextSpeedBps / FlightMath.TICKS_PER_SECOND);
        FlightMath.AirbornePhysicsResult phys = FlightMath.computeAirbornePhysics(
                baseVel, ac.getPreviousVelocityBpt(), forward, ac.getPitch(),
                ac.getThrottlePercent(), false, ac.isAirbrakeActive(), ac.isApproachMode(),
                config.getFlightStallSpeedBps(), config.getFlightHighPitchClimbDeg(),
                config.getFlightCruiseSpeedBps(), config.getFlightOverspeedBps(),
                config.getFlightTurnInertia(), config.getFlightLevelLiftAssist(),
                config.getFlightAirbrakeDecelBps2(), config.getFlightApproachTargetSpeedBps()
        );
        ac.setStallWarning(phys.stallWarning());
        ac.setOverspeedWarning(phys.overspeedWarning());
        return phys.adjustedVelocity();
    }

    private Vector stepAutopilotAirborne(Boeing787Aircraft ac, AircraftsConfig config) {
        if (ac.isAutopilotBroken() || !ac.isAnyEngineRunning()) {
            ac.setAutopilotEnabled(false);
            ac.setAutolandFinalActive(false);
            broadcastOccupants(ac, Component.text("[Autopilot] ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text(ac.isAutopilotBroken()
                            ? "Autopilot computer failed — hand-fly manually!"
                            : "Autopilot disengaged — no engines running!", NamedTextColor.YELLOW)));
            return stepManualAirborne(ac, config, null, ac.getFuelCount() > 0);
        }

        // Autopilot automatic landing gear management (retract when flying high; deploy early when soon to land!)
        if (!ac.isLandingGearBroken()) {
            double distToTarget = Math.hypot(ac.getAutopilotTargetX() - ac.getX(), ac.getAutopilotTargetZ() - ac.getZ());
            double agl = RunwayAnalyzer.heightAboveGround(ac.getLocation(), 120.0);
            boolean soonLanding = ac.isAutolandFinalActive()
                    || (ac.isAutopilotDescending() && (distToTarget <= 500.0 || agl <= 80.0));
            if (soonLanding) {
                if (ac.getGearState() == Boeing787Aircraft.LandingGearState.UP
                        || ac.getGearState() == Boeing787Aircraft.LandingGearState.RETRACTING) {
                    if (ac.startGearTransit(true, currentTick)) {
                        broadcastOccupants(ac, Component.text("[Autopilot] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                                .append(Component.text("Preparing to land — lowering landing gear (Gear DOWN)!", NamedTextColor.GREEN)));
                        if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_PISTON_EXTEND, 0.85f, 0.75f);
                    }
                }
            } else if (agl > 50.0 && ac.getGearState() == Boeing787Aircraft.LandingGearState.DOWN) {
                if (ac.startGearTransit(false, currentTick)) {
                    broadcastOccupants(ac, Component.text("[Autopilot] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text("Airborne — retracting landing gear (Gear UP)!", NamedTextColor.WHITE)));
                    if (config.isSoundsEnabled()) playOccupantsSound(ac, Sound.BLOCK_PISTON_CONTRACT, 0.85f, 1.05f);
                }
            }
        }

        // Check if heading for a saved Landing Runway -> Straight-In Terrain-Checked ILS Autoland!
        SavedRunway destRwy = ac.getDestinationRunwayName() != null
                ? runwayRegistry.getRunway(ac.getDestinationRunwayName()).orElse(null)
                : null;

        if (destRwy != null && destRwy.isComplete()) {
            boolean rev = ac.isDestinationRunwayReverse();
            double entryX = destRwy.getEntryX(rev);
            double entryY = destRwy.getEntryY(rev);
            double entryZ = destRwy.getEntryZ(rev);
            float rwyYaw = destRwy.getHeadingYaw(rev);

            if (!ac.isAutolandFinalActive()) {
                Vector faf = FlightMath.computeApproachFix(entryX, entryY, entryZ, rwyYaw,
                        STRAIGHT_IN_FAF_DISTANCE, STRAIGHT_IN_FAF_HEIGHT);
                FlightMath.AutopilotStepResult step = FlightMath.computeAutopilotStep(
                        ac.getX(), ac.getY(), ac.getZ(), ac.getYaw(), ac.getPitch(), ac.getVelocityBpt(),
                        faf.getX(), faf.getY(), faf.getZ(),
                        config.getAutopilotCruiseSpeedBps(), config.getAutopilotCruiseAltitudeY(),
                        config.getAutopilotDescentStartDistance(), config.getAutopilotTurnRateDegPerSec(),
                        config.getAutopilotMaxClimbPitchDeg(), config.getAutopilotMaxDescentPitchDeg(),
                        Math.max(40.0, config.getAutopilotArrivalRadius())
                );
                ac.setYaw(step.newYaw());
                ac.setPitch(step.newPitch());
                ac.setAutopilotCommandedAltitudeY(step.targetAltitudeY());
                ac.setAutopilotDescending(step.descending());
                ac.setThrottlePercent(step.descending() ? 55.0 : 85.0);

                if (step.arrived()) {
                    ac.setAutolandFinalActive(true);
                    ac.setApproachMode(true);
                    if (!ac.isLandingGearBroken()) {
                        ac.startGearTransit(true, currentTick);
                    }
                    broadcastOccupants(ac, Component.text("[ILS Autoland] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text("Established on 1400m straight-in final for Runway "
                                    + destRwy.getName() + " (RWY " + destRwy.getDesignation(rev) + ") — "
                                    + (ac.isLandingGearBroken() ? "WARNING: Gear JAMMED!" : "Gear DOWN!"),
                                    ac.isLandingGearBroken() ? NamedTextColor.RED : NamedTextColor.GREEN)));
                }
                return step.velocity();
            }

            // Straight-In ILS Final + Clear-Land Terrain Clearance + Butter Flare
            RunwayAnalyzer.ApproachTerrainScan tScan = RunwayAnalyzer.scanForwardApproachTerrain(
                    ac.getLocation(), rwyYaw, 240.0, entryY);
            FlightMath.AutolandStepResult ils = FlightMath.computeAutolandFinalStep(
                    ac.getX(), ac.getY(), ac.getZ(), ac.getYaw(), ac.getPitch(), ac.getVelocityBpt(),
                    entryX, entryY, entryZ, rwyYaw, destRwy.getLength(),
                    config.getFlightApproachTargetSpeedBps(), config.getAutopilotTurnRateDegPerSec(),
                    tScan.maxObstacleY()
            );

            ac.setYaw(ils.newYaw());
            ac.setPitch(ils.newPitch());
            ac.setAutopilotCommandedAltitudeY(ils.commandedAltitudeY());
            ac.setAutolandTerrainHold(ils.terrainClearanceHold());
            ac.setAutolandFlaring(ils.flaring());
            ac.setThrottlePercent(ils.flaring() ? 15.0 : 40.0);

            if (ils.missedApproach()) {
                ac.setAutolandFinalActive(false);
                ac.setAutolandFlaring(false);
                broadcastOccupants(ac, Component.text("[Go-Around] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text("Too high over runway — climbing straight back to 1400m approach fix!", NamedTextColor.YELLOW)));
                return ils.velocity();
            }

            if (ils.readyForTouchdown()) {
                if (!ac.isLandingGearDeployed()) {
                    triggerCrashExplosion(ac, config, "Belly Landing (Landing Gear UP!)",
                            config.getFlightApproachTargetSpeedBps());
                } else {
                    beginLandingRollout(ac, config, entryY, config.getFlightApproachTargetSpeedBps());
                }
            }
            return ils.velocity();
        }

        // Standard XYZ Waypoint Autopilot (~Y=500 cruise + smooth Top-of-Descent)
        FlightMath.AutopilotStepResult step = FlightMath.computeAutopilotStep(
                ac.getX(), ac.getY(), ac.getZ(), ac.getYaw(), ac.getPitch(), ac.getVelocityBpt(),
                ac.getAutopilotTargetX(), ac.getAutopilotTargetY(), ac.getAutopilotTargetZ(),
                config.getAutopilotCruiseSpeedBps(), config.getAutopilotCruiseAltitudeY(),
                config.getAutopilotDescentStartDistance(), config.getAutopilotTurnRateDegPerSec(),
                config.getAutopilotMaxClimbPitchDeg(), config.getAutopilotMaxDescentPitchDeg(),
                config.getAutopilotArrivalRadius()
        );
        ac.setYaw(step.newYaw());
        ac.setPitch(step.newPitch());
        ac.setAutopilotCommandedAltitudeY(step.targetAltitudeY());
        ac.setAutopilotDescending(step.descending());
        ac.setThrottlePercent(step.descending() ? 55.0 : 85.0);

        if (step.arrived()) {
            ac.setAutopilotEnabled(false);
            if (config.isAutopilotEngageApproachOnArrival()) {
                ac.setApproachMode(true);
                if (!ac.isLandingGearBroken()) {
                    ac.startGearTransit(true, currentTick);
                }
            }
            broadcastOccupants(ac, Component.text("[Autopilot] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Arrived at destination! Landing gear deploying — manual control active.", NamedTextColor.AQUA)));
        }
        return step.velocity();
    }

    private void beginLandingRollout(Boeing787Aircraft ac, AircraftsConfig config, double surfaceY, double touchdownSpeedBps) {
        double effSpeed = Math.max(config.getLandingMinRolloutSpeedBps(), touchdownSpeedBps);
        double brakeDecel = FlightMath.computeLandingBrakeDecel(
                effSpeed, config.getLandingReferenceTouchdownSpeedBps(),
                config.getLandingStopSpeedBps(), config.getLandingTargetRolloutDistance());
        double coastDecel = brakeDecel * config.getLandingCoastDecelMultiplier();

        ac.setPosition(ac.getX(), surfaceY, ac.getZ());
        ac.setPitch(0f);
        ac.setRoll(0f);
        ac.setLandingGearDeployed(true);
        ac.setTouchdownSpeedBps(effSpeed);
        ac.setCurrentSpeedBps(effSpeed);
        ac.setActiveLandingDecels(brakeDecel, coastDecel);
        ac.initRunwayOrigin(ac.getX(), surfaceY, ac.getZ(), ac.getYaw());
        ac.setAutolandRolloutActive(ac.isAutolandFinalActive() || ac.isAutopilotEnabled());
        ac.setAutolandFinalActive(false);
        ac.setAutolandFlaring(false);
        ac.setApproachMode(false);
        ac.setThrottlePercent(0.0);
        ac.setAirbrakeActive(ac.isAutolandRolloutActive());
        ac.setPhase(FlightPhase.LANDING_ROLL, currentTick);

        broadcastOccupants(ac, Component.text("[Touchdown] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text(String.format("Boeing 787 %s touched down! %s (~%.0fm braking distance).",
                        ac.getCallsign(),
                        ac.isAutolandRolloutActive() ? "Autobrakes engaged" : "Hold SHIFT for wheel brakes",
                        FlightMath.estimateStoppingDistance(effSpeed, config.getLandingStopSpeedBps(), brakeDecel)),
                        NamedTextColor.YELLOW)));
        if (config.isSoundsEnabled()) {
            playOccupantsSound(ac, Sound.ENTITY_IRON_GOLEM_STEP, 1.0f, 0.7f);
        }
    }

    private String tickLandingRoll(Boeing787Aircraft ac, AircraftsConfig config) {
        Player pilot = ac.getPilot();
        Input in = pilot != null ? pilot.getCurrentInput() : null;

        if (ac.isAutolandRolloutActive()) {
            float steerYaw = FlightMath.computeCenterlineSteerYaw(
                    ac.getRunwayStartX(), ac.getRunwayStartZ(), ac.getRunwayHeadingYaw(), ac.getX(), ac.getZ());
            ac.setYaw(steerYaw);
        } else if (in != null) {
            if (in.isLeft()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() - 1.5f));
            if (in.isRight()) ac.setYaw(FlightMath.wrapDegrees(ac.getYaw() + 1.5f));
        }

        boolean shiftHeld = (in != null && in.isSneak()) || ac.isShiftBrakeHeld(currentTick);
        boolean braking = ac.isAutolandRolloutActive() || shiftHeld;
        ac.setAirbrakeActive(braking);
        double nextSpeed = FlightMath.updateLandingRollSpeed(
                ac.getCurrentSpeedBps(), braking,
                ac.getActiveCoastDecelBps2(), ac.getActiveBrakeDecelBps2(), FlightMath.TICK_DT);
        ac.setCurrentSpeedBps(nextSpeed);

        if (nextSpeed <= config.getLandingStopSpeedBps()) {
            finishLandingRollout(ac, config);
            return null;
        }

        Vector dir = FlightMath.horizontalDirectionFromYaw(ac.getYaw());
        double stepBpt = nextSpeed / FlightMath.TICKS_PER_SECOND;
        double nx = ac.getX() + dir.getX() * stepBpt;
        double nz = ac.getZ() + dir.getZ() * stepBpt;
        int ncx = ((int) Math.floor(nx)) >> 4;
        int ncz = ((int) Math.floor(nz)) >> 4;
        if (!ac.getWorld().isChunkLoaded(ncx, ncz)) {
            ac.getWorld().getChunkAtAsync(ncx, ncz);
            return "LOADING CHUNK AHEAD...";
        }
        Location probe = new Location(ac.getWorld(), nx, ac.getY(), nz, ac.getYaw(), 0f);

        if (RunwayAnalyzer.hasImmediateObstacleAhead(probe, ac.getYaw())) {
            if (nextSpeed >= config.getLandingOverrunCrashSpeedBps()) {
                triggerCrashExplosion(ac, config, "Runway Overrun Wall Impact", nextSpeed);
                return null;
            }
            finishLandingRollout(ac, config);
            return null;
        }

        RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(probe, config);
        if (!surf.validRunwaySurface()
                || !FlightMath.isFlatElevation(ac.getRunwayStartY(), surf.surfaceY(), config.getLandingFlatnessToleranceY())) {
            if (nextSpeed >= config.getLandingOverrunCrashSpeedBps()) {
                triggerCrashExplosion(ac, config, "Runway Overrun onto Rough Terrain", nextSpeed);
                return null;
            }
            finishLandingRollout(ac, config);
            return null;
        }

        ac.setPosition(nx, surf.surfaceY(), nz);
        ac.setVelocityBpt(dir.clone().multiply(stepBpt));
        ac.setRunwayDistanceTraveled(ac.getRunwayDistanceTraveled() + stepBpt);

        RunwayAnalyzer.AheadScanResult scan = RunwayAnalyzer.scanRunwayAhead(
                probe, ac.getYaw(), ac.getRunwayStartY(), config.getLandingFlatnessToleranceY(), 20, config);
        return scan.clear() ? null : scan.warning();
    }

    private void finishLandingRollout(Boeing787Aircraft ac, AircraftsConfig config) {
        // Post-landing auto-taxi to destination runway exit block!
        if (config.isLandingAutoTaxiToRunwayBlock() && ac.getDestinationRunwayName() != null) {
            Optional<SavedRunway> destOpt = runwayRegistry.getRunway(ac.getDestinationRunwayName());
            if (destOpt.isPresent() && destOpt.get().isComplete()) {
                SavedRunway rwy = destOpt.get();
                boolean rev = ac.isDestinationRunwayReverse();
                double tx = rwy.getExitX(rev);
                double ty = rwy.getExitY(rev);
                double tz = rwy.getExitZ(rev);
                double dist = Math.hypot(tx - ac.getX(), tz - ac.getZ());
                if (dist > 6.0 && dist < rwy.getLength() + 400.0) {
                    ac.setTaxiTarget(tx, ty, tz, rwy.getName() + " End Block");
                    ac.setPhase(FlightPhase.TAXIING, currentTick);
                    ac.setAutopilotEnabled(false);
                    ac.setAutolandRolloutActive(false);
                    ac.setAirbrakeActive(false);
                    broadcastOccupants(ac, Component.text("[Taxi] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                            .append(Component.text(String.format("Landing complete! Taxiing %.0fm to %s...",
                                    dist, ac.getTaxiTargetLabel()), NamedTextColor.AQUA)));
                    return;
                }
            }
        }

        ac.resetToParked(currentTick);
        saveAllAircrafts();
        broadcastOccupants(ac, Component.text("[Landed] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                .append(Component.text("Boeing 787 " + ac.getCallsign() + " came to a safe stop! You may now disembark.", NamedTextColor.GREEN)));
        if (config.isSoundsEnabled()) {
            playOccupantsSound(ac, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
        }
    }

    private void tickTaxiing(Boeing787Aircraft ac, AircraftsConfig config) {
        if (!ac.isTaxiTargetSet()) {
            ac.resetToParked(currentTick);
            return;
        }

        // Allow pilot to stop auto-taxi cleanly by pressing S (reverse/brake)
        Player pilot = ac.getPilot();
        if (pilot != null && pilot.getCurrentInput().isBackward()) {
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Auto-Taxi] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Auto-taxi stopped by pilot.", NamedTextColor.YELLOW)));
            return;
        }

        double distRemaining = Math.hypot(ac.getTaxiTargetX() - ac.getX(), ac.getTaxiTargetZ() - ac.getZ());
        // Brisk runway-reposition taxi speed for long stretches, slowing cleanly for final alignment
        double baseTaxiSpeed = config.getLandingTaxiSpeedBps();
        double effectiveTaxiSpeed = distRemaining > 45.0
                ? Math.max(baseTaxiSpeed, 24.0)
                : Math.max(baseTaxiSpeed, baseTaxiSpeed + (distRemaining / 45.0) * Math.max(0.0, 24.0 - baseTaxiSpeed));

        FlightMath.TaxiStepResult step = FlightMath.computeTaxiStep(
                ac.getX(), ac.getZ(), ac.getYaw(),
                ac.getTaxiTargetX(), ac.getTaxiTargetZ(),
                effectiveTaxiSpeed, 3.5
        );
        if (step.arrived()) {
            String label = ac.getTaxiTargetLabel();
            Float arrivalYaw = ac.getTaxiArrivalYaw();
            if (arrivalYaw != null) {
                ac.setYaw(arrivalYaw);
            }
            ac.resetToParked(currentTick);
            saveAllAircrafts();
            broadcastOccupants(ac, Component.text("[Parked] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Arrived & lined up at " + (label != null ? label : "destination runway block") + "!", NamedTextColor.GREEN)));
            if (config.isSoundsEnabled()) {
                playOccupantsSound(ac, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
            }
            return;
        }

        ac.setYaw(step.steerYaw());
        ac.setCurrentSpeedBps(step.speedBps());
        double nx = ac.getX() + step.horizontalVelocity().getX();
        double nz = ac.getZ() + step.horizontalVelocity().getZ();
        int ncx = ((int) Math.floor(nx)) >> 4;
        int ncz = ((int) Math.floor(nz)) >> 4;
        if (!ac.getWorld().isChunkLoaded(ncx, ncz)) {
            ac.getWorld().getChunkAtAsync(ncx, ncz);
            return;
        }
        Location probe = new Location(ac.getWorld(), nx, ac.getY(), nz, ac.getYaw(), 0f);
        RunwayAnalyzer.SurfaceCheck surf = RunwayAnalyzer.checkSurfaceUnder(probe, config);
        if (surf.validRunwaySurface() && !RunwayAnalyzer.hasImmediateObstacleAhead(probe, ac.getYaw())) {
            ac.setPosition(nx, surf.surfaceY(), nz);
            ac.setVelocityBpt(step.horizontalVelocity());
        } else {
            ac.resetToParked(currentTick);
            broadcastOccupants(ac, Component.text("[Taxi] ", NamedTextColor.YELLOW)
                    .append(Component.text("Taxi stopped due to obstacle/terrain edge.", NamedTextColor.YELLOW)));
        }
    }

    // -------------------------------------------------------------------------
    // Fuel Burn & Crash Explosions (Ground + Buildings/Walls)
    // -------------------------------------------------------------------------

    private boolean burnFuelTick(Boeing787Aircraft ac, AircraftsConfig config, double burnMultiplier) {
        if (!config.isFuelEnabled()) return true;
        if (ac.getFuelCount() <= 0) return false;
        double throttleScale = Math.max(0.20, ac.getThrottlePercent() / 100.0);
        ac.addFuelBurnAccumulatorSec(FlightMath.TICK_DT * throttleScale * burnMultiplier);
        if (ac.getFuelBurnAccumulatorSec() >= config.getFuelConsumeIntervalSeconds()) {
            ac.setFuelBurnAccumulatorSec(ac.getFuelBurnAccumulatorSec() - config.getFuelConsumeIntervalSeconds());
            return ac.consumeOneFuel();
        }
        return true;
    }

    private void triggerCrashExplosion(Boeing787Aircraft ac, AircraftsConfig config, String reason, double impactSpeedBps) {
        World world = ac.getWorld();
        Location crashLoc = ac.getLocation();
        int remainingFuel = ac.getFuelCount();

        broadcastOccupants(ac, Component.text("[MAYDAY — CRASH] ", NamedTextColor.RED, TextDecoration.BOLD)
                .append(Component.text(reason + String.format(" at %.0f %s! (Fuel onboard: %d)",
                        FlightMath.convertSpeed(impactSpeedBps, config.getSpeedUnit()),
                        FlightMath.unitLabel(config.getSpeedUnit()), remainingFuel), NamedTextColor.YELLOW)));

        // Eject & restore pilot inventory safely before explosion damage
        List<Player> occupants = ac.getAllOccupants();
        for (Player occ : occupants) {
            boolean wasPilot = ac.isPilot(occ);
            ac.ejectPlayer(occ);
            playerToAircraft.remove(occ.getUniqueId());
            scoreboardHud.hideFor(occ);
            if (wasPilot) {
                pilotInventoryManager.restoreInventory(occ);
            }
            double dmg = FlightMath.computeCrashDamage(impactSpeedBps, config.getLandingOverrunCrashSpeedBps() * 0.7, config.getLandingMaxCrashDamage());
            if (dmg > 0.0 && !occ.isDead()) {
                if (config.isLandingNonLethalCrashes()) {
                    occ.damage(Math.min(dmg, Math.max(0.0, occ.getHealth() - 1.0)));
                } else {
                    occ.damage(dmg);
                }
            }
        }

        // Fuel-scaled explosion & fire patches
        if (world != null && config.isFuelEnabled()) {
            float power = remainingFuel > 0
                    ? Math.min(config.getFuelCrashExplosionMaxPower(),
                    config.getFuelCrashExplosionBasePower() + remainingFuel * config.getFuelCrashExplosionPowerPerRocket())
                    : config.getFuelWallCrashExplosionPower();
            ac.setFuelCount(0, config.getFuelMaxCapacity());

            if (power > 0.1f) {
                world.createExplosion(crashLoc, power, true, config.isFuelCrashExplosionBreakBlocks());
            }
            // Ignite extra fire patches around the wreckage
            int patches = remainingFuel > 0 ? config.getFuelCrashFirePatches() : Math.min(4, config.getFuelCrashFirePatches());
            for (int i = 0; i < patches; i++) {
                int fx = crashLoc.getBlockX() + random.nextInt(9) - 4;
                int fz = crashLoc.getBlockZ() + random.nextInt(9) - 4;
                int fy = world.getHighestBlockYAt(fx, fz) + 1;
                if (Math.abs(fy - crashLoc.getBlockY()) <= 6) {
                    Block b = world.getBlockAt(fx, fy, fz);
                    if (b.getType().isAir()) {
                        b.setType(Material.FIRE, false);
                    }
                }
            }
        }

        // Permanently destroy & disappear the crashed Boeing 787!
        ac.despawnEntities();
        aircraftById.remove(ac.getAircraftId());
        saveAllAircrafts();
    }

    private void spawnEngineEffects(Boeing787Aircraft ac, AircraftsConfig config) {
        World world = ac.getWorld();
        if (world == null || currentTick % 2 != 0) return;

        double pivotY = ac.getY() + config.getPivotHeightBlocks();
        Quaternionf rot = AircraftSeatLayout.buildRotation(ac.getYaw(), ac.getPitch(), ac.getRoll());

        Vector3f left = AircraftSeatLayout.rotateLocal(rot,
                AircraftSeatLayout.LEFT_ENGINE_EXHAUST_OFFSET.x,
                AircraftSeatLayout.LEFT_ENGINE_EXHAUST_OFFSET.y,
                AircraftSeatLayout.LEFT_ENGINE_EXHAUST_OFFSET.z);
        Vector3f right = AircraftSeatLayout.rotateLocal(rot,
                AircraftSeatLayout.RIGHT_ENGINE_EXHAUST_OFFSET.x,
                AircraftSeatLayout.RIGHT_ENGINE_EXHAUST_OFFSET.y,
                AircraftSeatLayout.RIGHT_ENGINE_EXHAUST_OFFSET.z);

        Particle normalP = (ac.getPhase() == FlightPhase.AIRBORNE && ac.getY() > 180)
                ? Particle.CLOUD
                : (ac.getThrottlePercent() > 75.0 ? Particle.FLAME : Particle.SMOKE);

        spawnSingleEngineParticles(world, ac.getX() + left.x, pivotY + left.y, ac.getZ() + left.z,
                ac.getLeftEngineState(), ac.isLeftEngineOnFire(), normalP);
        spawnSingleEngineParticles(world, ac.getX() + right.x, pivotY + right.y, ac.getZ() + right.z,
                ac.getRightEngineState(), ac.isRightEngineOnFire(), normalP);

        if (ac.isFuelLeakActive() && ac.getFuelCount() > 0) {
            world.spawnParticle(Particle.FALLING_WATER, ac.getX(), pivotY - 1.4, ac.getZ(), 4, 0.35, 0.15, 0.35, 0.02);
            world.spawnParticle(Particle.CLOUD, ac.getX(), pivotY - 1.5, ac.getZ(), 1, 0.15, 0.1, 0.15, 0.01);
        }
    }

    private static void spawnSingleEngineParticles(World world, double px, double py, double pz,
                                                   Boeing787Aircraft.EngineState state, boolean onFire,
                                                   Particle normalParticle) {
        if (onFire) {
            world.spawnParticle(Particle.FLAME, px, py, pz, 5, 0.35, 0.35, 0.35, 0.04);
            world.spawnParticle(Particle.LARGE_SMOKE, px, py, pz, 4, 0.4, 0.4, 0.4, 0.03);
            world.spawnParticle(Particle.LAVA, px, py, pz, 1, 0.25, 0.25, 0.25, 0.02);
        } else if (state == Boeing787Aircraft.EngineState.FAILED) {
            world.spawnParticle(Particle.LARGE_SMOKE, px, py, pz, 2, 0.25, 0.25, 0.25, 0.02);
        } else if (state == Boeing787Aircraft.EngineState.STARTING) {
            world.spawnParticle(Particle.SMOKE, px, py, pz, 2, 0.15, 0.15, 0.15, 0.01);
        } else if (state == Boeing787Aircraft.EngineState.RUNNING) {
            world.spawnParticle(normalParticle, px, py, pz, 1, 0.08, 0.08, 0.08, 0.01);
        }
    }

    private static Vector directionFromYawPitch(float yawDeg, float pitchDeg) {
        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double cosP = Math.cos(pitchRad);
        return new Vector(-Math.sin(yawRad) * cosP, -Math.sin(pitchRad), Math.cos(yawRad) * cosP).normalize();
    }

    private static void broadcastOccupants(Boeing787Aircraft ac, Component message) {
        for (Player p : ac.getAllOccupants()) {
            p.sendMessage(message);
        }
    }

    private static void playOccupantsSound(Boeing787Aircraft ac, Sound sound, float vol, float pitch) {
        for (Player p : ac.getAllOccupants()) {
            p.playSound(p.getLocation(), sound, vol, pitch);
        }
    }
}
