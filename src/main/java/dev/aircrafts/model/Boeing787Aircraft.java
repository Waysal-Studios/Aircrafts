package dev.aircrafts.model;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.flight.RunwayAnalyzer;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.entity.TeleportFlag;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Live Boeing 787 Dreamliner aircraft instance in the world.
 *
 * <p>Flies completely on its own using 3D rigid-body physics (no Elytra or creative flight needed
 * on the player!), carrying 1 Pilot in the Cockpit + up to 10 Passengers in the cabin, with an
 * onboard fuel tank supporting up to 25,000 Firework Rockets.</p>
 */
public final class Boeing787Aircraft {

    public static final String ROLE_COCKPIT = "cockpit";
    public static final String ROLE_CABIN = "cabin";

    private final UUID aircraftId;
    private final String callsign;
    private final UUID ownerId;
    private final String ownerName;

    private World world;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private float roll;
    private Vector velocityBpt = new Vector(0, 0, 0);
    private Vector previousVelocityBpt = new Vector(0, 0, 0);

    // Flight & engine state
    private FlightPhase phase = FlightPhase.PARKED;
    private double currentSpeedBps = 0.0;
    private double throttlePercent = 0.0;
    private boolean airbrakeActive = false;
    private boolean approachMode = false;
    private boolean landingGearDeployed = true;
    private boolean stallWarning = false;
    private boolean overspeedWarning = false;
    private long phaseStartTick = 0L;
    private long lastOccupiedTick = 0L;
    private long lastHudTick = 0L;
    private long lastShiftBrakeTick = -100L;

    // Onboard Fuel Tank (0..25000)
    private int fuelCount;
    private double fuelBurnAccumulatorSec = 0.0;

    // Runway takeoff / landing rollout state
    private double runwayStartX;
    private double runwayStartY;
    private double runwayStartZ;
    private float runwayHeadingYaw;
    private double runwayDistanceTraveled;
    private double touchdownSpeedBps;
    private double activeBrakeDecelBps2;
    private double activeCoastDecelBps2;
    private String takeoffRunwayName;

    // Autopilot & Dual Takeoff/Landing Runway Flight Plan
    private boolean autopilotEnabled = false;
    private boolean autopilotTargetSet = false;
    private double autopilotTargetX;
    private double autopilotTargetY;
    private double autopilotTargetZ;
    private double autopilotCommandedAltitudeY;
    private boolean autopilotDescending = false;

    private String selectedTakeoffRunwayName;
    private boolean selectedTakeoffRunwayReverse = false;
    private String destinationRunwayName;
    private boolean destinationRunwayReverse = false;
    private boolean autoTakeoffActive = false;
    private boolean autolandFinalActive = false;
    private boolean autolandRolloutActive = false;
    private boolean autolandTerrainHold = false;
    private boolean autolandFlaring = false;

    // Post-landing taxi to destination runway block
    private double taxiTargetX;
    private double taxiTargetY;
    private double taxiTargetZ;
    private String taxiTargetLabel;
    private boolean taxiTargetSet = false;

    // GPWS & 3D Route Navigation Rings state
    private long lastGpwsAudioTick = -1000L;
    private RunwayAnalyzer.GpwsHazardType lastGpwsHazard = RunwayAnalyzer.GpwsHazardType.NONE;
    private boolean routeRingsEnabled = true;

    // Live world entities
    private ItemDisplay bodyDisplay;
    private TextDisplay cockpitSeat;
    private final TextDisplay[] passengerSeats = new TextDisplay[AircraftSeatLayout.PASSENGER_SEAT_COUNT];
    private Interaction cockpitHitbox;
    private Interaction cabinHitbox;
    private TextDisplay parkedLabel;
    private boolean spawned = false;

    // Cached transform state so stationary parked aircraft never spam ItemDisplay interpolation packets
    private boolean hasSyncedBodyOnce = false;
    private double lastBodyX;
    private double lastBodyY;
    private double lastBodyZ;
    private float lastBodyYaw;
    private float lastBodyPitch;
    private float lastBodyRoll;
    private float lastBodyScale;

    public Boeing787Aircraft(UUID aircraftId, String callsign, UUID ownerId, String ownerName,
                             Location spawnLocation, int initialFuel) {
        this.aircraftId = aircraftId;
        this.callsign = callsign;
        this.ownerId = ownerId;
        this.ownerName = ownerName;
        this.world = spawnLocation.getWorld();
        this.x = spawnLocation.getX();
        this.y = spawnLocation.getY();
        this.z = spawnLocation.getZ();
        this.yaw = spawnLocation.getYaw();
        this.pitch = 0.0f;
        this.roll = 0.0f;
        this.fuelCount = Math.max(0, initialFuel);
    }

    /**
     * Spawns the 3D Boeing 787 ItemDisplay, 1 cockpit seat, 10 passenger seats,
     * and the Cockpit + Cabin clickable Interaction hitboxes.
     */
    /**
     * Exact vertical pivot height (blocks above wheel bottom at model Y=0) matching
     * {@code modelScale * FIXED_DISPLAY_SCALE_MULTIPLIER * 0.5} (4.5 blocks at scale 6.0 x 1.5).
     */
    public static double computePivotHeight(AircraftsConfig config) {
        return config.getModelScale() * AircraftSeatLayout.FIXED_DISPLAY_SCALE_MULTIPLIER * 0.5;
    }

    public void spawnEntities(AircraftsPlugin plugin, AircraftsConfig config) {
        if (spawned || world == null) return;

        NamespacedKey idKey = plugin.getAircraftIdKey();
        NamespacedKey roleKey = plugin.getAircraftRoleKey();
        String idStr = aircraftId.toString();
        Location baseLoc = new Location(world, x, y + computePivotHeight(config), z, 0f, 0f);

        // 1. Invisible Cockpit Pilot Seat (root vehicle for both Pilot AND 3D Boeing 787 ItemDisplay!)
        this.cockpitSeat = spawnSeatEntity(world, baseLoc, idKey, idStr);

        // 2. 3D Boeing 787 Body (ItemDisplay) mounted directly on cockpitSeat so pilot + aircraft move
        // atomically in ONE packet with ZERO relative FOV shake and ZERO chunk-tracker disappearance!
        this.bodyDisplay = spawnBodyDisplayEntity(world, baseLoc, idKey, idStr, landingGearDeployed);
        this.cockpitSeat.addPassenger(this.bodyDisplay);

        // 3. 10 Invisible Passenger Seats (1A..5B)
        for (int i = 0; i < AircraftSeatLayout.PASSENGER_SEAT_COUNT; i++) {
            this.passengerSeats[i] = spawnSeatEntity(world, baseLoc, idKey, idStr);
        }

        // 4. Cockpit Area Interaction Hitbox (front, ground-reachable)
        this.cockpitHitbox = spawnHitboxEntity(world, baseLoc, idKey, idStr, roleKey, ROLE_COCKPIT, 5.0f, 5.0f);

        // 5. Passenger Cabin Interaction Hitbox (mid-fuselage, ground-reachable)
        this.cabinHitbox = spawnHitboxEntity(world, baseLoc, idKey, idStr, roleKey, ROLE_CABIN, 5.5f, 5.0f);

        // 6. Floating Parked Label above cockpit
        this.parkedLabel = spawnParkedLabelEntity(world, baseLoc, idKey, idStr);

        this.spawned = true;
        this.hasSyncedBodyOnce = false;
        syncEntities(config);
    }

    private static ItemDisplay spawnBodyDisplayEntity(World world, Location loc, NamespacedKey idKey,
                                                      String idStr, boolean gearDeployed) {
        return world.spawn(loc, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setItemStack(createModelItemStack(gearDeployed));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setTeleportDuration(1);
            d.setInterpolationDuration(1);
            d.setInterpolationDelay(0);
            d.setViewRange(64.0f);
            // 0x0 disables Minecraft Display client frustum culling (infinite AABB)
            d.setDisplayWidth(0.0f);
            d.setDisplayHeight(0.0f);
            d.setShadowRadius(3.5f);
            d.setShadowStrength(0.45f);
            d.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, idStr);
        });
    }

    private static Interaction spawnHitboxEntity(World world, Location loc, NamespacedKey idKey, String idStr,
                                                 NamespacedKey roleKey, String role, float width, float height) {
        return world.spawn(loc, Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth(width);
            inter.setInteractionHeight(height);
            inter.setResponsive(true);
            inter.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, idStr);
            inter.getPersistentDataContainer().set(roleKey, PersistentDataType.STRING, role);
        });
    }

    private static TextDisplay spawnParkedLabelEntity(World world, Location loc, NamespacedKey idKey, String idStr) {
        return world.spawn(loc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setBillboard(Display.Billboard.CENTER);
            td.setSeeThrough(false);
            td.setShadowed(true);
            td.setBackgroundColor(Color.fromARGB(165, 15, 23, 42));
            td.setTeleportDuration(1);
            td.setViewRange(2.0f);
            td.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, idStr);
        });
    }

    private static TextDisplay spawnSeatEntity(World world, Location loc, NamespacedKey idKey, String idStr) {
        return world.spawn(loc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.text(Component.empty());
            td.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            td.setTeleportDuration(1);
            td.setViewRange(64.0f);
            td.setDisplayWidth(0.0f);
            td.setDisplayHeight(0.0f);
            td.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, idStr);
        });
    }

    public static ItemStack createModelItemStack(boolean gearDeployed) {
        ItemStack stack = new ItemStack(Material.PAPER);
        String keyPath = gearDeployed
                ? AircraftResourcePackInstaller.MODEL_KEY_GROUND
                : AircraftResourcePackInstaller.MODEL_KEY_AIRBORNE;
        stack.setData(DataComponentTypes.ITEM_MODEL, Key.key("aircrafts", keyPath));
        return stack;
    }

    /**
     * Synchronizes the 3D Boeing 787 body, pilot seat, all 10 passenger seats,
     * and both interaction hitboxes with the aircraft's current position and 3D orientation.
     */
    public void syncEntities(AircraftsConfig config) {
        if (!spawned || world == null) return;

        double pivotY = y + computePivotHeight(config);
        Quaternionf rot = AircraftSeatLayout.buildRotation(yaw, pitch, roll);
        float scale = config.getModelScale();

        boolean posChanged = !hasSyncedBodyOnce
                || Math.abs(x - lastBodyX) > 1e-4
                || Math.abs(pivotY - lastBodyY) > 1e-4
                || Math.abs(z - lastBodyZ) > 1e-4;
        boolean rotChanged = !hasSyncedBodyOnce
                || Math.abs(yaw - lastBodyYaw) > 0.01f
                || Math.abs(pitch - lastBodyPitch) > 0.01f
                || Math.abs(roll - lastBodyRoll) > 0.01f
                || Math.abs(scale - lastBodyScale) > 1e-4f;
        boolean movedOrTurned = posChanged || rotChanged;

        // Compute cockpit seat world offset relative to aircraft pivot
        Vector3f pilotOff = AircraftSeatLayout.rotateLocal(rot,
                AircraftSeatLayout.PILOT_SEAT.localX(),
                AircraftSeatLayout.PILOT_SEAT.localY(),
                AircraftSeatLayout.PILOT_SEAT.localZ());
        Location cockpitLoc = new Location(world, x + pilotOff.x, pivotY + pilotOff.y, z + pilotOff.z, 0f, 0f);

        // 1. Move cockpitSeat (which carries BOTH Pilot and 3D Boeing 787 bodyDisplay atomically!)
        if (movedOrTurned && cockpitSeat != null && cockpitSeat.isValid()) {
            if (bodyDisplay != null && bodyDisplay.isValid() && !cockpitSeat.getPassengers().contains(bodyDisplay)) {
                cockpitSeat.addPassenger(bodyDisplay);
            }
            cockpitSeat.teleport(cockpitLoc, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            lastBodyX = x;
            lastBodyY = pivotY;
            lastBodyZ = z;
        }

        // 2. Update 3D Boeing 787 bodyDisplay transformation (translation = -pilotOff anchors model center at pivot!)
        if (rotChanged && bodyDisplay != null && bodyDisplay.isValid()) {
            Quaternionf leftRot = new Quaternionf(rot);
            if (leftRot.w < 0.0f) {
                leftRot.mul(-1.0f);
            }
            bodyDisplay.setInterpolationDelay(0);
            bodyDisplay.setInterpolationDuration(hasSyncedBodyOnce ? 1 : 0);
            bodyDisplay.setTransformation(new Transformation(
                    new Vector3f(-pilotOff.x, -pilotOff.y, -pilotOff.z),
                    leftRot,
                    new Vector3f(scale, scale, scale),
                    new Quaternionf()
            ));
            lastBodyYaw = yaw;
            lastBodyPitch = pitch;
            lastBodyRoll = roll;
            lastBodyScale = scale;
        }

        // 3. Move passenger seats (when parked OR when occupied) and hitboxes (anchored safely in flight)
        if (movedOrTurned) {
            boolean inFlight = (phase != FlightPhase.PARKED);
            for (int i = 0; i < AircraftSeatLayout.PASSENGER_SEAT_COUNT; i++) {
                TextDisplay seat = passengerSeats[i];
                if (seat != null && seat.isValid()) {
                    if (!inFlight || !seat.getPassengers().isEmpty()) {
                        AircraftSeatLayout.SeatSpec spec = AircraftSeatLayout.PASSENGER_SEATS.get(i);
                        Vector3f off = AircraftSeatLayout.rotateLocal(rot, spec.localX(), spec.localY(), spec.localZ());
                        Location seatLoc = new Location(world, x + off.x, pivotY + off.y, z + off.z, 0f, 0f);
                        seat.teleport(seatLoc, TeleportFlag.EntityState.RETAIN_PASSENGERS);
                    }
                }
            }

            if (!inFlight) {
                if (cockpitHitbox != null && cockpitHitbox.isValid()) {
                    Vector3f off = AircraftSeatLayout.rotateLocal(rot,
                            AircraftSeatLayout.COCKPIT_HITBOX_OFFSET.x,
                            AircraftSeatLayout.COCKPIT_HITBOX_OFFSET.y,
                            AircraftSeatLayout.COCKPIT_HITBOX_OFFSET.z);
                    cockpitHitbox.teleport(new Location(world, x + off.x, pivotY + off.y, z + off.z, 0f, 0f));
                }
                if (cabinHitbox != null && cabinHitbox.isValid()) {
                    Vector3f off = AircraftSeatLayout.rotateLocal(rot,
                            AircraftSeatLayout.CABIN_HITBOX_OFFSET.x,
                            AircraftSeatLayout.CABIN_HITBOX_OFFSET.y,
                            AircraftSeatLayout.CABIN_HITBOX_OFFSET.z);
                    cabinHitbox.teleport(new Location(world, x + off.x, pivotY + off.y, z + off.z, 0f, 0f));
                }
            }
        }
        hasSyncedBodyOnce = true;

        // Parked info banner (shown when parked, hidden while moving/flying so cockpit view stays clear)
        if (parkedLabel != null && parkedLabel.isValid()) {
            if (phase == FlightPhase.PARKED && getPilot() == null) {
                if (movedOrTurned) {
                    Vector3f off = AircraftSeatLayout.rotateLocal(rot,
                            AircraftSeatLayout.PARKED_LABEL_OFFSET.x,
                            AircraftSeatLayout.PARKED_LABEL_OFFSET.y,
                            AircraftSeatLayout.PARKED_LABEL_OFFSET.z);
                    parkedLabel.teleport(new Location(world, x + off.x, pivotY + off.y, z + off.z, 0f, 0f));
                }
                parkedLabel.text(Component.text("✈ Boeing 787 [" + callsign + "]\n", NamedTextColor.AQUA, TextDecoration.BOLD)
                        .append(Component.text("Right-Click Front = Cockpit • Mid = Cabin ("
                                + getPassengerCount() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT + ") • Fuel "
                                + fuelCount + "/" + config.getFuelMaxCapacity(), NamedTextColor.YELLOW)));
            } else {
                parkedLabel.text(Component.empty());
            }
        }
    }

    public void setLandingGearDeployed(boolean deployed) {
        if (this.landingGearDeployed == deployed) return;
        this.landingGearDeployed = deployed;
        if (bodyDisplay != null && bodyDisplay.isValid()) {
            bodyDisplay.setItemStack(createModelItemStack(deployed));
        }
    }

    public boolean isLandingGearDeployed() {
        return landingGearDeployed;
    }

    public void despawnEntities() {
        ejectAllOccupants();
        removeIfValid(bodyDisplay);
        removeIfValid(cockpitSeat);
        for (int i = 0; i < passengerSeats.length; i++) {
            removeIfValid(passengerSeats[i]);
            passengerSeats[i] = null;
        }
        removeIfValid(cockpitHitbox);
        removeIfValid(cabinHitbox);
        removeIfValid(parkedLabel);
        bodyDisplay = null;
        cockpitSeat = null;
        cockpitHitbox = null;
        cabinHitbox = null;
        parkedLabel = null;
        spawned = false;
        hasSyncedBodyOnce = false;
    }

    private static void removeIfValid(Entity entity) {
        if (entity != null && entity.isValid()) {
            entity.eject();
            entity.remove();
        }
    }

    /**
     * Core flight entities (cockpitSeat + mounted bodyDisplay) must stay alive during flight.
     */
    public boolean areFlightCoreEntitiesValid() {
        return spawned && world != null
                && cockpitSeat != null && cockpitSeat.isValid()
                && bodyDisplay != null && bodyDisplay.isValid();
    }

    /**
     * Returns true only when ALL 15 aircraft entities (body, cockpit seat, 10 passenger seats,
     * cockpit hitbox, cabin hitbox, parked label) are alive and valid in the world.
     */
    public boolean areAllEntitiesValid() {
        if (!areFlightCoreEntitiesValid()) return false;
        if (cockpitHitbox == null || !cockpitHitbox.isValid()) return false;
        if (cabinHitbox == null || !cabinHitbox.isValid()) return false;
        if (parkedLabel == null || !parkedLabel.isValid()) return false;
        for (TextDisplay seat : passengerSeats) {
            if (seat == null || !seat.isValid()) return false;
        }
        return true;
    }

    /**
     * Automatically heals/respawns ANY missing entity (body, cockpit seat, 10 passenger seats,
     * cockpit/cabin hitboxes, parked label) if a chunk unload/reload ever removed non-persistent
     * entities while no player was nearby or during fast flight.
     */
    public void ensureEntitiesAlive(AircraftsPlugin plugin, AircraftsConfig config) {
        if (!spawned || world == null) return;
        int cx = ((int) Math.floor(x)) >> 4;
        int cz = ((int) Math.floor(z)) >> 4;
        if (!world.isChunkLoaded(cx, cz)) {
            if (phase != FlightPhase.PARKED) {
                world.getChunkAtAsync(cx, cz);
            }
            return;
        }

        NamespacedKey idKey = plugin.getAircraftIdKey();
        NamespacedKey roleKey = plugin.getAircraftRoleKey();
        String idStr = aircraftId.toString();
        Location baseLoc = new Location(world, x, y + computePivotHeight(config), z, 0f, 0f);
        boolean healedAny = false;

        if (cockpitSeat == null || !cockpitSeat.isValid()) {
            this.cockpitSeat = spawnSeatEntity(world, baseLoc, idKey, idStr);
            healedAny = true;
        }
        if (bodyDisplay == null || !bodyDisplay.isValid()) {
            this.bodyDisplay = spawnBodyDisplayEntity(world, baseLoc, idKey, idStr, landingGearDeployed);
            healedAny = true;
        }
        if (!cockpitSeat.getPassengers().contains(bodyDisplay)) {
            cockpitSeat.addPassenger(bodyDisplay);
            healedAny = true;
        }

        // Only heal non-core hitboxes, empty seats, and parked label when parked so flight never stutters!
        if (phase == FlightPhase.PARKED) {
            for (int i = 0; i < AircraftSeatLayout.PASSENGER_SEAT_COUNT; i++) {
                if (passengerSeats[i] == null || !passengerSeats[i].isValid()) {
                    this.passengerSeats[i] = spawnSeatEntity(world, baseLoc, idKey, idStr);
                    healedAny = true;
                }
            }
            if (cockpitHitbox == null || !cockpitHitbox.isValid()) {
                this.cockpitHitbox = spawnHitboxEntity(world, baseLoc, idKey, idStr, roleKey, ROLE_COCKPIT, 5.0f, 5.0f);
                healedAny = true;
            }
            if (cabinHitbox == null || !cabinHitbox.isValid()) {
                this.cabinHitbox = spawnHitboxEntity(world, baseLoc, idKey, idStr, roleKey, ROLE_CABIN, 5.5f, 5.0f);
                healedAny = true;
            }
            if (parkedLabel == null || !parkedLabel.isValid()) {
                this.parkedLabel = spawnParkedLabelEntity(world, baseLoc, idKey, idStr);
                healedAny = true;
            }
        }

        if (healedAny) {
            this.hasSyncedBodyOnce = false;
            syncEntities(config);
        }
    }

    public void forceResyncAllOnPark() {
        this.hasSyncedBodyOnce = false;
    }

    public boolean isValid() {
        return areFlightCoreEntitiesValid();
    }

    // -------------------------------------------------------------------------
    // Seating (1 Cockpit Pilot + 10 Passengers)
    // -------------------------------------------------------------------------

    public Player getPilot() {
        if (cockpitSeat == null || !cockpitSeat.isValid()) return null;
        for (Entity e : cockpitSeat.getPassengers()) {
            if (e instanceof Player p && p.isOnline()) {
                return p;
            }
        }
        return null;
    }

    public List<Player> getPassengers() {
        List<Player> list = new ArrayList<>();
        for (TextDisplay seat : passengerSeats) {
            if (seat != null && seat.isValid()) {
                for (Entity e : seat.getPassengers()) {
                    if (e instanceof Player p && p.isOnline()) {
                        list.add(p);
                    }
                }
            }
        }
        return list;
    }

    public List<Player> getAllOccupants() {
        List<Player> all = new ArrayList<>();
        Player pilot = getPilot();
        if (pilot != null) all.add(pilot);
        all.addAll(getPassengers());
        return all;
    }

    public int getPassengerCount() {
        return getPassengers().size();
    }

    public boolean isOccupied() {
        return getPilot() != null || !getPassengers().isEmpty();
    }

    public boolean isPilot(Player player) {
        Player p = getPilot();
        return p != null && p.getUniqueId().equals(player.getUniqueId());
    }

    public boolean isOccupant(Player player) {
        if (isPilot(player)) return true;
        for (Player pax : getPassengers()) {
            if (pax.getUniqueId().equals(player.getUniqueId())) return true;
        }
        return false;
    }

    public boolean isSeatEntity(Entity vehicle) {
        if (vehicle == null) return false;
        if (cockpitSeat != null && cockpitSeat.getUniqueId().equals(vehicle.getUniqueId())) return true;
        for (TextDisplay seat : passengerSeats) {
            if (seat != null && seat.getUniqueId().equals(vehicle.getUniqueId())) return true;
        }
        return false;
    }

    public boolean isCockpitSeatEntity(Entity vehicle) {
        return vehicle != null && cockpitSeat != null && cockpitSeat.getUniqueId().equals(vehicle.getUniqueId());
    }

    public boolean seatPilot(Player player) {
        if (cockpitSeat == null || !cockpitSeat.isValid()) return false;
        if (getPilot() != null && !isPilot(player)) return false;
        return cockpitSeat.addPassenger(player);
    }

    /**
     * Seats a player into the first available passenger seat (1A..5B) and returns the seat code,
     * or null if all 10 passenger seats are full.
     */
    public String seatPassenger(Player player) {
        for (int i = 0; i < AircraftSeatLayout.PASSENGER_SEAT_COUNT; i++) {
            TextDisplay seat = passengerSeats[i];
            if (seat != null && seat.isValid() && seat.getPassengers().isEmpty()) {
                if (seat.addPassenger(player)) {
                    return AircraftSeatLayout.PASSENGER_SEATS.get(i).code();
                }
            }
        }
        return null;
    }

    public void ejectPlayer(Player player) {
        if (cockpitSeat != null && cockpitSeat.getPassengers().contains(player)) {
            cockpitSeat.removePassenger(player);
        }
        for (TextDisplay seat : passengerSeats) {
            if (seat != null && seat.getPassengers().contains(player)) {
                seat.removePassenger(player);
            }
        }
    }

    public void ejectAllOccupants() {
        if (cockpitSeat != null) {
            for (Entity e : new ArrayList<>(cockpitSeat.getPassengers())) {
                if (e instanceof Player) {
                    cockpitSeat.removePassenger(e);
                }
            }
        }
        for (TextDisplay seat : passengerSeats) {
            if (seat != null) seat.eject();
        }
    }

    public Location getLocation() {
        return new Location(world, x, y, z, yaw, pitch);
    }

    public Location getPivotLocation(AircraftsConfig config) {
        return new Location(world, x, y + computePivotHeight(config), z, yaw, pitch);
    }

    public Location getSafeExitLocation() {
        // Place exiting player cleanly beside the left cabin door
        Quaternionf rot = AircraftSeatLayout.buildRotation(yaw, 0f, 0f);
        Vector3f off = AircraftSeatLayout.rotateLocal(rot, 3.2f, 0.2f, 4.5f);
        return new Location(world, x + off.x, y + off.y, z + off.z, yaw, 0f);
    }

    // -------------------------------------------------------------------------
    // Fuel Tank helpers (capacity up to 25,000)
    // -------------------------------------------------------------------------

    public int getFuelCount() { return fuelCount; }

    public void setFuelCount(int fuelCount, int maxCapacity) {
        this.fuelCount = Math.max(0, Math.min(maxCapacity, fuelCount));
    }

    public int addFuel(int amount, int maxCapacity) {
        if (amount <= 0) return 0;
        int space = Math.max(0, maxCapacity - fuelCount);
        int added = Math.min(space, amount);
        this.fuelCount += added;
        return added;
    }

    public int removeFuel(int amount) {
        if (amount <= 0) return 0;
        int removed = Math.min(fuelCount, amount);
        this.fuelCount -= removed;
        return removed;
    }

    public boolean consumeOneFuel() {
        if (fuelCount <= 0) return false;
        fuelCount--;
        return true;
    }

    public double getFuelBurnAccumulatorSec() { return fuelBurnAccumulatorSec; }
    public void setFuelBurnAccumulatorSec(double v) { this.fuelBurnAccumulatorSec = v; }
    public void addFuelBurnAccumulatorSec(double dt) { this.fuelBurnAccumulatorSec += dt; }

    // -------------------------------------------------------------------------
    // Getters & Setters
    // -------------------------------------------------------------------------

    public UUID getAircraftId() { return aircraftId; }
    public String getCallsign() { return callsign; }
    public UUID getOwnerId() { return ownerId; }
    public String getOwnerName() { return ownerName; }
    public World getWorld() { return world; }
    public double getX() { return x; }
    public double getY() { return y; }
    public double getZ() { return z; }
    public void setPosition(double x, double y, double z) { this.x = x; this.y = y; this.z = z; }
    public float getYaw() { return yaw; }
    public void setYaw(float yaw) { this.yaw = yaw; }
    public float getPitch() { return pitch; }
    public void setPitch(float pitch) { this.pitch = pitch; }
    public float getRoll() { return roll; }
    public void setRoll(float roll) { this.roll = roll; }
    public Vector getVelocityBpt() { return velocityBpt; }
    public void setVelocityBpt(Vector v) { this.velocityBpt = v.clone(); }
    public Vector getPreviousVelocityBpt() { return previousVelocityBpt; }
    public void setPreviousVelocityBpt(Vector v) { this.previousVelocityBpt = v.clone(); }

    public FlightPhase getPhase() { return phase; }
    public void setPhase(FlightPhase phase, long tick) {
        this.phase = phase;
        this.phaseStartTick = tick;
    }
    public long getPhaseStartTick() { return phaseStartTick; }
    public long getLastOccupiedTick() { return lastOccupiedTick; }
    public void setLastOccupiedTick(long tick) { this.lastOccupiedTick = tick; }
    public long getLastHudTick() { return lastHudTick; }
    public void setLastHudTick(long tick) { this.lastHudTick = tick; }
    public void markShiftBrake(long tick) { this.lastShiftBrakeTick = tick; }
    public boolean isShiftBrakeHeld(long currentTick) { return (currentTick - lastShiftBrakeTick) <= 4L; }

    public double getCurrentSpeedBps() { return currentSpeedBps; }
    public void setCurrentSpeedBps(double bps) { this.currentSpeedBps = bps; }
    public double getThrottlePercent() { return throttlePercent; }
    public void setThrottlePercent(double pct) { this.throttlePercent = Math.max(0.0, Math.min(100.0, pct)); }
    public boolean isAirbrakeActive() { return airbrakeActive; }
    public void setAirbrakeActive(boolean b) { this.airbrakeActive = b; }
    public boolean isApproachMode() { return approachMode; }
    public void setApproachMode(boolean b) { this.approachMode = b; }
    public boolean isStallWarning() { return stallWarning; }
    public void setStallWarning(boolean b) { this.stallWarning = b; }
    public boolean isOverspeedWarning() { return overspeedWarning; }
    public void setOverspeedWarning(boolean b) { this.overspeedWarning = b; }

    public double getRunwayStartX() { return runwayStartX; }
    public double getRunwayStartY() { return runwayStartY; }
    public double getRunwayStartZ() { return runwayStartZ; }
    public float getRunwayHeadingYaw() { return runwayHeadingYaw; }
    public double getRunwayDistanceTraveled() { return runwayDistanceTraveled; }
    public void setRunwayDistanceTraveled(double d) { this.runwayDistanceTraveled = d; }
    public double getTouchdownSpeedBps() { return touchdownSpeedBps; }
    public void setTouchdownSpeedBps(double s) { this.touchdownSpeedBps = s; }
    public double getActiveBrakeDecelBps2() { return activeBrakeDecelBps2; }
    public double getActiveCoastDecelBps2() { return activeCoastDecelBps2; }
    public void setActiveLandingDecels(double brakeDecel, double coastDecel) {
        this.activeBrakeDecelBps2 = brakeDecel;
        this.activeCoastDecelBps2 = coastDecel;
    }

    public void initRunwayOrigin(double x, double y, double z, float yaw) {
        this.runwayStartX = x;
        this.runwayStartY = y;
        this.runwayStartZ = z;
        this.runwayHeadingYaw = yaw;
        this.runwayDistanceTraveled = 0.0;
    }

    public String getTakeoffRunwayName() { return takeoffRunwayName; }
    public void setTakeoffRunwayName(String name) { this.takeoffRunwayName = name; }

    public boolean isAutopilotEnabled() { return autopilotEnabled; }
    public void setAutopilotEnabled(boolean b) { this.autopilotEnabled = b; }
    public boolean isAutopilotTargetSet() { return autopilotTargetSet; }
    public double getAutopilotTargetX() { return autopilotTargetX; }
    public double getAutopilotTargetY() { return autopilotTargetY; }
    public double getAutopilotTargetZ() { return autopilotTargetZ; }
    public void setAutopilotTarget(double x, double y, double z) {
        this.autopilotTargetX = x;
        this.autopilotTargetY = y;
        this.autopilotTargetZ = z;
        this.autopilotTargetSet = true;
    }
    public void clearAutopilotTarget() {
        this.autopilotTargetSet = false;
        this.autopilotEnabled = false;
        this.autopilotDescending = false;
        this.destinationRunwayName = null;
        this.destinationRunwayReverse = false;
        this.autolandFinalActive = false;
        this.autolandRolloutActive = false;
        this.autolandTerrainHold = false;
        this.autolandFlaring = false;
    }
    public double getAutopilotCommandedAltitudeY() { return autopilotCommandedAltitudeY; }
    public void setAutopilotCommandedAltitudeY(double y) { this.autopilotCommandedAltitudeY = y; }
    public boolean isAutopilotDescending() { return autopilotDescending; }
    public void setAutopilotDescending(boolean b) { this.autopilotDescending = b; }

    public String getSelectedTakeoffRunwayName() { return selectedTakeoffRunwayName; }
    public boolean isSelectedTakeoffRunwayReverse() { return selectedTakeoffRunwayReverse; }
    public void setSelectedTakeoffRunway(String name, boolean reverse) {
        this.selectedTakeoffRunwayName = name;
        this.selectedTakeoffRunwayReverse = reverse;
    }
    public String getDestinationRunwayName() { return destinationRunwayName; }
    public boolean isDestinationRunwayReverse() { return destinationRunwayReverse; }
    public void setDestinationRunway(String name, boolean reverse) {
        this.destinationRunwayName = name;
        this.destinationRunwayReverse = reverse;
    }

    public boolean isAutoTakeoffActive() { return autoTakeoffActive; }
    public void setAutoTakeoffActive(boolean b) { this.autoTakeoffActive = b; }
    public boolean isAutolandFinalActive() { return autolandFinalActive; }
    public void setAutolandFinalActive(boolean b) { this.autolandFinalActive = b; }
    public boolean isAutolandRolloutActive() { return autolandRolloutActive; }
    public void setAutolandRolloutActive(boolean b) { this.autolandRolloutActive = b; }
    public boolean isAutolandTerrainHold() { return autolandTerrainHold; }
    public void setAutolandTerrainHold(boolean b) { this.autolandTerrainHold = b; }
    public boolean isAutolandFlaring() { return autolandFlaring; }
    public void setAutolandFlaring(boolean b) { this.autolandFlaring = b; }

    public void setTaxiTarget(double x, double y, double z, String label) {
        this.taxiTargetX = x;
        this.taxiTargetY = y;
        this.taxiTargetZ = z;
        this.taxiTargetLabel = label;
        this.taxiTargetSet = true;
    }
    public void clearTaxiTarget() {
        this.taxiTargetSet = false;
        this.taxiTargetLabel = null;
    }
    public boolean isTaxiTargetSet() { return taxiTargetSet; }
    public double getTaxiTargetX() { return taxiTargetX; }
    public double getTaxiTargetY() { return taxiTargetY; }
    public double getTaxiTargetZ() { return taxiTargetZ; }
    public String getTaxiTargetLabel() { return taxiTargetLabel; }

    public long getLastGpwsAudioTick() { return lastGpwsAudioTick; }
    public void setLastGpwsAudioTick(long t) { this.lastGpwsAudioTick = t; }
    public RunwayAnalyzer.GpwsHazardType getLastGpwsHazard() { return lastGpwsHazard; }
    public void setLastGpwsHazard(RunwayAnalyzer.GpwsHazardType h) { this.lastGpwsHazard = h; }
    public boolean isRouteRingsEnabled() { return routeRingsEnabled; }
    public void setRouteRingsEnabled(boolean enabled) { this.routeRingsEnabled = enabled; }

    public void resetToParked(long tick) {
        this.phase = FlightPhase.PARKED;
        this.phaseStartTick = tick;
        this.currentSpeedBps = 0.0;
        this.velocityBpt = new Vector(0, 0, 0);
        this.previousVelocityBpt = new Vector(0, 0, 0);
        this.pitch = 0.0f;
        this.roll = 0.0f;
        this.throttlePercent = 0.0;
        this.airbrakeActive = false;
        this.approachMode = false;
        this.stallWarning = false;
        this.overspeedWarning = false;
        this.autoTakeoffActive = false;
        this.autolandFinalActive = false;
        this.autolandRolloutActive = false;
        this.autolandTerrainHold = false;
        this.autolandFlaring = false;
        this.autopilotEnabled = false;
        this.lastGpwsHazard = RunwayAnalyzer.GpwsHazardType.NONE;
        this.clearTaxiTarget();
        this.hasSyncedBodyOnce = false;
        setLandingGearDeployed(true);
    }
}
