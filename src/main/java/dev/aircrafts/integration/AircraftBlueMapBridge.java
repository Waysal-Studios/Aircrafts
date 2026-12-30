package dev.aircrafts.integration;

import com.flowpowered.math.vector.Vector2d;
import com.flowpowered.math.vector.Vector2i;
import com.flowpowered.math.vector.Vector3d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.api.markers.HtmlMarker;
import de.bluecolored.bluemap.api.markers.LineMarker;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Line;
import de.bluecolored.bluemap.api.math.Shape;
import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.airport.AirportLayout;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.AircraftManager;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.hud.AircraftHud;
import dev.aircrafts.model.AircraftSeatLayout;
import dev.aircrafts.model.Boeing787Aircraft;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Real-time 60 FPS BlueMap integration for spawned Boeing 787 aircraft.
 * Uses isolated asset paths ({@code assets/aircrafts-live.js}, {@code assets/aircrafts-live.json})
 * and marker set ID ({@code aircrafts-live-flights}) so it coexists cleanly with ElytraFly.
 */
public final class AircraftBlueMapBridge {

    public static final String MARKER_SET_ID = "aircrafts-live-flights";
    public static final String AIRPORT_PREVIEW_SET_ID = "aircrafts-airport-preview";
    public static final String LIVE_SCRIPT_PATH = "assets/aircrafts-live.js";
    public static final String LIVE_DATA_PATH = "assets/aircrafts-live.json";

    private final AircraftsPlugin plugin;
    private final AircraftManager aircraftManager;

    private volatile BlueMapAPI blueMapApi;
    private BukkitTask syncTask;
    private final AtomicBoolean writeInProgress = new AtomicBoolean(false);
    private boolean lastFeedHadFlights = true;
    private int tickCounter;

    private final Consumer<BlueMapAPI> onEnableListener;
    private final Consumer<BlueMapAPI> onDisableListener;

    public record LiveAircraftSnapshot(
            String planeId,
            String routeId,
            String destId,
            String planeLabel,
            String routeLabel,
            String destLabel,
            String destDetail,
            String html,
            double x, double y, double z,
            double vxBps, double vyBps, double vzBps,
            boolean hasDest,
            boolean showLine,
            double destX, double destY, double destZ,
            int lineR, int lineG, int lineB, float lineA
    ) {}

    public AircraftBlueMapBridge(AircraftsPlugin plugin, AircraftManager aircraftManager) {
        this.plugin = plugin;
        this.aircraftManager = aircraftManager;
        this.onEnableListener = api -> {
            this.blueMapApi = api;
            installRealtimeWebScript(api);
            this.plugin.getLogger().info("Hooked into BlueMap " + api.getBlueMapVersion()
                    + " with real-time 60 FPS Boeing 787 tracking.");
            Bukkit.getScheduler().runTask(this.plugin, this::startSyncTask);
        };
        this.onDisableListener = api -> {
            stopSyncTask();
            clearAllMarkers(api);
            writeLiveFeedAsync(api, buildLiveJson(plugin.getPluginConfig().getBlueMapMarkerSetLabel(), Map.of()));
            this.blueMapApi = null;
        };
    }

    public void register() {
        BlueMapAPI.onEnable(onEnableListener);
        BlueMapAPI.onDisable(onDisableListener);
    }

    public void unregister() {
        stopSyncTask();
        BlueMapAPI api = this.blueMapApi;
        if (api != null) {
            clearAllMarkers(api);
            writeLiveFeedSync(api, buildLiveJson(plugin.getPluginConfig().getBlueMapMarkerSetLabel(), Map.of()));
        }
        BlueMapAPI.unregisterListener(onEnableListener);
        BlueMapAPI.unregisterListener(onDisableListener);
        this.blueMapApi = null;
    }

    public void restartSyncTask() {
        if (this.blueMapApi != null) {
            startSyncTask();
        }
    }

    private void installRealtimeWebScript(BlueMapAPI api) {
        try {
            Path webRoot = api.getWebApp().getWebRoot();
            Path scriptTarget = webRoot.resolve(LIVE_SCRIPT_PATH);
            Files.createDirectories(scriptTarget.getParent());
            try (InputStream in = plugin.getResource("web/aircrafts-live.js")) {
                if (in != null) {
                    Files.copy(in, scriptTarget, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Path dataTarget = webRoot.resolve(LIVE_DATA_PATH);
            if (!Files.exists(dataTarget)) {
                Files.writeString(dataTarget,
                        buildLiveJson(plugin.getPluginConfig().getBlueMapMarkerSetLabel(), Map.of()),
                        StandardCharsets.UTF_8);
            }
            api.getWebApp().registerScript(LIVE_SCRIPT_PATH);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to install Aircrafts BlueMap script", ex);
        }
    }

    private void startSyncTask() {
        stopSyncTask();
        AircraftsConfig config = plugin.getPluginConfig();
        if (!config.isBlueMapEnabled()) {
            if (blueMapApi != null) {
                clearAllMarkers(blueMapApi);
                writeLiveFeedAsync(blueMapApi, buildLiveJson(config.getBlueMapMarkerSetLabel(), Map.of()));
            }
            return;
        }
        long period = config.getBlueMapUpdateIntervalTicks();
        this.syncTask = Bukkit.getScheduler().runTaskTimer(plugin, this::syncToBlueMap, period, period);
    }

    private void stopSyncTask() {
        if (syncTask != null) {
            syncTask.cancel();
            syncTask = null;
        }
    }

    private void clearAllMarkers(BlueMapAPI api) {
        for (BlueMapMap map : api.getMaps()) {
            map.getMarkerSets().remove(MARKER_SET_ID);
        }
    }

    public boolean isBlueMapAvailable() {
        return this.blueMapApi != null;
    }

    /**
     * Renders a full 3-runway 4km International Airport footprint preview on BlueMap using ShapeMarkers & POIs.
     * Intentionally works even when live aircraft tracking ({@code bluemap.enabled}) is disabled in config!
     */
    public boolean showAirportPreview(java.util.UUID playerId, AirportLayout layout) {
        BlueMapAPI api = this.blueMapApi;
        if (api == null || layout == null || playerId == null) return false;
        World world = Bukkit.getWorld(layout.getWorldName());
        if (world == null) return false;
        Optional<BlueMapWorld> bmWorldOpt = api.getWorld(world);
        if (bmWorldOpt.isEmpty()) return false;

        clearAirportPreview(playerId);
        String prefix = "preview-" + playerId.toString().substring(0, 8) + "-";
        List<AirportLayout.FootprintBox> boxes = layout.getPreviewFootprints();

        for (BlueMapMap map : bmWorldOpt.get().getMaps()) {
            MarkerSet set = map.getMarkerSets().computeIfAbsent(AIRPORT_PREVIEW_SET_ID, id ->
                    MarkerSet.builder()
                            .label("Airport Build Preview (Aircrafts)")
                            .toggleable(true)
                            .defaultHidden(false)
                            .build());

            for (AirportLayout.FootprintBox box : boxes) {
                Shape rect = Shape.createRect(
                        new Vector2d(box.minX(), box.minZ()),
                        new Vector2d(box.maxX() + 1, box.maxZ() + 1)
                );
                ShapeMarker shapeMarker = ShapeMarker.builder()
                        .label("[PREVIEW] " + box.label())
                        .shape(rect, (float) box.y())
                        .fillColor(new Color(box.colorR(), box.colorG(), box.colorB(), 0.28f))
                        .lineColor(new Color(box.colorR(), box.colorG(), box.colorB(), 0.95f))
                        .lineWidth(3)
                        .depthTestEnabled(false)
                        .detail(String.format("<b>Airport Preview: %s</b><br>%s<br>Y=%d | Clear Above: <b>%s</b><br><i>Confirm in-game to build!</i>",
                                escapeHtml(layout.getAirportName()), escapeHtml(box.label()),
                                layout.getDeckY(), layout.isClearAbove() ? "YES" : "NO"))
                        .build();
                set.put(prefix + "shape-" + box.id(), shapeMarker);

                POIMarker poi = POIMarker.builder()
                        .label("[PREVIEW] " + box.label())
                        .position(box.centerX(), box.y() + 2.0, box.centerZ())
                        .detail(String.format("<b>%s</b><br>Airport: %s<br>Center: %.0f, %d, %.0f",
                                escapeHtml(box.label()), escapeHtml(layout.getAirportName()),
                                box.centerX(), layout.getDeckY(), box.centerZ()))
                        .build();
                set.put(prefix + "poi-" + box.id(), poi);
            }
        }
        return true;
    }

    /**
     * Clears all BlueMap airport preview markers created by the given player.
     */
    public void clearAirportPreview(java.util.UUID playerId) {
        BlueMapAPI api = this.blueMapApi;
        if (api == null || playerId == null) return;
        String prefix = "preview-" + playerId.toString().substring(0, 8) + "-";
        for (BlueMapMap map : api.getMaps()) {
            MarkerSet set = map.getMarkerSets().get(AIRPORT_PREVIEW_SET_ID);
            if (set == null) continue;
            List<String> toRemove = new ArrayList<>();
            for (String key : set.getMarkers().keySet()) {
                if (key.startsWith(prefix)) {
                    toRemove.add(key);
                }
            }
            for (String key : toRemove) {
                set.remove(key);
            }
            if (set.getMarkers().isEmpty()) {
                map.getMarkerSets().remove(AIRPORT_PREVIEW_SET_ID);
            }
        }
    }

    private void syncToBlueMap() {
        BlueMapAPI api = this.blueMapApi;
        AircraftsConfig config = plugin.getPluginConfig();
        if (api == null || !config.isBlueMapEnabled()) return;

        tickCounter++;
        boolean updateJavaMarkers = (tickCounter % 5 == 0);

        Map<String, List<LiveAircraftSnapshot>> byMapId = new HashMap<>();
        Map<BlueMapMap, MarkerSet> markerSets = new HashMap<>();
        Map<BlueMapMap, Set<String>> validIds = new HashMap<>();

        if (updateJavaMarkers) {
            for (BlueMapMap map : api.getMaps()) {
                MarkerSet set = map.getMarkerSets().computeIfAbsent(MARKER_SET_ID, id ->
                        MarkerSet.builder()
                                .label(config.getBlueMapMarkerSetLabel())
                                .toggleable(true)
                                .defaultHidden(false)
                                .build());
                set.setLabel(config.getBlueMapMarkerSetLabel());
                markerSets.put(map, set);
                validIds.put(map, new HashSet<>());
            }
        }

        boolean anyAircraft = false;

        for (Boeing787Aircraft ac : aircraftManager.getAllAircraft()) {
            if (!ac.isValid()) continue;
            World world = ac.getWorld();
            if (world == null) continue;
            Optional<BlueMapWorld> bmWorldOpt = api.getWorld(world);
            if (bmWorldOpt.isEmpty()) continue;

            anyAircraft = true;
            Vector vel = ac.getVelocityBpt();
            double vxBps = vel.getX() * FlightMath.TICKS_PER_SECOND;
            double vyBps = vel.getY() * FlightMath.TICKS_PER_SECOND;
            double vzBps = vel.getZ() * FlightMath.TICKS_PER_SECOND;

            double speedBps = ac.getCurrentSpeedBps();
            double displaySpeed = FlightMath.convertSpeed(speedBps, config.getSpeedUnit());
            String unit = FlightMath.unitLabel(config.getSpeedUnit());
            double compassDeg = FlightMath.minecraftYawToMapCompassDeg(ac.getYaw());

            String phaseText = AircraftHud.formatPhaseLabel(ac);
            Player pilot = ac.getPilot();
            String pilotName = pilot != null ? pilot.getName() : "Parked";
            int paxCount = ac.getPassengerCount();

            boolean taxiing = ac.getPhase() == FlightPhase.TAXIING;
            boolean hasDest = taxiing || ac.isAutopilotTargetSet();
            double destX = taxiing ? ac.getTaxiTargetX() : ac.getAutopilotTargetX();
            double destY = taxiing ? ac.getTaxiTargetY() : ac.getAutopilotTargetY();
            double destZ = taxiing ? ac.getTaxiTargetZ() : ac.getAutopilotTargetZ();
            double dist = hasDest ? Math.hypot(destX - ac.getX(), destZ - ac.getZ()) : 0.0;
            double etaSec = hasDest
                    ? FlightMath.estimateEtaSeconds(dist, speedBps,
                    taxiing ? config.getLandingTaxiSpeedBps() : config.getAutopilotCruiseSpeedBps())
                    : -1.0;
            String etaStr = FlightMath.formatEta(etaSec);

            String planeId = "b787-" + ac.getAircraftId();
            String routeId = "b787-route-" + ac.getAircraftId();
            String destId = "b787-dest-" + ac.getAircraftId();

            String html = buildBoeing787MarkerHtml(
                    ac.getCallsign(), pilotName, paxCount, phaseText, compassDeg,
                    displaySpeed, unit, ac.getY(), ac.getFuelCount(), config.getFuelMaxCapacity(),
                    hasDest, ac.getDestinationRunwayName(), destX, destY, destZ, dist, etaStr
            );

            String planeLabel = String.format("%s (%s | %s | PAX %d/%d)",
                    ac.getCallsign(), pilotName, phaseText, paxCount, AircraftSeatLayout.PASSENGER_SEAT_COUNT);
            String routeLabel = ac.getCallsign() + " Route (ETA " + etaStr + ")";
            String destLabel = "Dest: " + ac.getCallsign() + " (ETA " + etaStr + ")";
            String destDetail = String.format("<b>Boeing 787 %s</b><br>Coords: %.0f, %.0f, %.0f<br>Distance: %.0fm<br>ETA: <b>%s</b>",
                    escapeHtml(ac.getCallsign()), destX, destY, destZ, dist, etaStr);

            int r = ac.isAutopilotEnabled() ? 56 : 96;
            int g = ac.isAutopilotEnabled() ? 189 : 165;
            int b = ac.isAutopilotEnabled() ? 248 : 250;
            float a = 0.85f;

            LiveAircraftSnapshot snap = new LiveAircraftSnapshot(
                    planeId, routeId, destId, planeLabel, routeLabel, destLabel, destDetail, html,
                    ac.getX(), ac.getY() + config.getPivotHeightBlocks(), ac.getZ(),
                    vxBps, vyBps, vzBps, hasDest, config.isBlueMapShowFlightPathLine(),
                    destX, destY, destZ, r, g, b, a
            );

            HtmlMarker planeMarker = null;
            LineMarker routeMarker = null;
            POIMarker destMarker = null;
            if (updateJavaMarkers) {
                planeMarker = HtmlMarker.builder()
                        .label(planeLabel)
                        .position(snap.x(), snap.y(), snap.z())
                        .anchor(new Vector2i(16, 16))
                        .html(html)
                        .build();
                if (hasDest) {
                    if (config.isBlueMapShowFlightPathLine()) {
                        routeMarker = LineMarker.builder()
                                .label(routeLabel)
                                .line(new Line(new Vector3d(snap.x(), snap.y(), snap.z()), new Vector3d(destX, destY, destZ)))
                                .lineColor(new Color(r, g, b, a))
                                .lineWidth(3)
                                .depthTestEnabled(false)
                                .build();
                    }
                    destMarker = POIMarker.builder()
                            .label(destLabel)
                            .position(destX, destY, destZ)
                            .detail(destDetail)
                            .build();
                }
            }

            for (BlueMapMap map : bmWorldOpt.get().getMaps()) {
                byMapId.computeIfAbsent(map.getId(), k -> new ArrayList<>()).add(snap);
                if (updateJavaMarkers) {
                    MarkerSet set = markerSets.get(map);
                    Set<String> keep = validIds.get(map);
                    if (set != null && keep != null) {
                        set.put(planeId, planeMarker);
                        keep.add(planeId);
                        if (routeMarker != null) {
                            set.put(routeId, routeMarker);
                            keep.add(routeId);
                        }
                        if (destMarker != null) {
                            set.put(destId, destMarker);
                            keep.add(destId);
                        }
                    }
                }
            }
        }

        if (updateJavaMarkers) {
            for (Map.Entry<BlueMapMap, MarkerSet> entry : markerSets.entrySet()) {
                Set<String> keep = validIds.getOrDefault(entry.getKey(), Set.of());
                entry.getValue().getMarkers().keySet().removeIf(id -> !keep.contains(id));
            }
        }

        if (anyAircraft || lastFeedHadFlights) {
            lastFeedHadFlights = anyAircraft;
            writeLiveFeedAsync(api, buildLiveJson(config.getBlueMapMarkerSetLabel(), byMapId));
        }
    }

    private void writeLiveFeedAsync(BlueMapAPI api, String json) {
        if (!writeInProgress.compareAndSet(false, true)) return;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                writeLiveFeedSync(api, json);
            } finally {
                writeInProgress.set(false);
            }
        });
    }

    private void writeLiveFeedSync(BlueMapAPI api, String json) {
        try {
            Path webRoot = api.getWebApp().getWebRoot();
            Path target = webRoot.resolve(LIVE_DATA_PATH);
            Path tmp = webRoot.resolve(LIVE_DATA_PATH + ".tmp");
            Files.createDirectories(target.getParent());
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            try {
                Files.writeString(api.getWebApp().getWebRoot().resolve(LIVE_DATA_PATH), json, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }
    }

    public static String buildBoeing787MarkerHtml(
            String callsign, String pilotName, int paxCount, String phaseText, double compassDeg,
            double displaySpeed, String speedUnit, double altY, int fuelCount, int fuelMax,
            boolean hasDest, String destRwy, double destX, double destY, double destZ,
            double dist, String etaStr
    ) {
        String accent = phaseText.startsWith("AP") ? "#38bdf8"
                : (phaseText.equals("PARKED") ? "#94a3b8" : "#4ade80");
        String destLine = "";
        if (hasDest) {
            String rwyPrefix = (destRwy != null && !destRwy.isBlank()) ? "RWY " + escapeHtml(destRwy) + " " : "";
            destLine = String.format(Locale.ROOT,
                    "<div style='color:#fde047;margin-top:2px;'>DST: %s%.0f, %.0f, %.0f (%.0fm) | ETA: <b>%s</b></div>",
                    rwyPrefix, destX, destY, destZ, dist, escapeHtml(etaStr));
        }
        return "<div style='display:flex;align-items:center;gap:6px;pointer-events:auto;white-space:nowrap;'>"
                + "<svg width='32' height='32' viewBox='0 0 24 24' style='transform:rotate("
                + String.format(Locale.ROOT, "%.1f", compassDeg)
                + "deg);filter:drop-shadow(0 1px 3px rgba(0,0,0,0.85));flex-shrink:0;'>"
                + "<path fill='" + accent + "' stroke='#0f172a' stroke-width='1.1' "
                + "d='M12 2L14.2 8.5L21 12.5V14.8L14.2 13L13.8 18.2L16.5 20V21.5L12 20.3L7.5 21.5V20L10.2 18.2L9.8 13L3 14.8V12.5L9.8 8.5L12 2Z'/>"
                + "</svg>"
                + "<div style='background:rgba(15,23,42,0.88);color:#f8fafc;border:1px solid " + accent
                + ";border-radius:6px;padding:3px 7px;font-family:system-ui,sans-serif;font-size:11px;line-height:1.3;'>"
                + "<div><b style='color:" + accent + ";'>" + escapeHtml(callsign) + "</b> "
                + "<span style='color:#cbd5e1;'>(" + escapeHtml(pilotName) + ") [" + escapeHtml(phaseText) + "]</span></div>"
                + "<div style='color:#e2e8f0;'>"
                + String.format(Locale.ROOT, "%.0f %s | Y%.0f | PAX %d/%d | FUEL %d/%d",
                displaySpeed, escapeHtml(speedUnit), altY, paxCount, AircraftSeatLayout.PASSENGER_SEAT_COUNT, fuelCount, fuelMax)
                + "</div>" + destLine + "</div></div>";
    }

    public static String buildLiveJson(String label, Map<String, List<LiveAircraftSnapshot>> byMap) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"label\":\"").append(escapeJson(label)).append("\",\"maps\":{");
        boolean firstMap = true;
        for (Map.Entry<String, List<LiveAircraftSnapshot>> entry : byMap.entrySet()) {
            if (!firstMap) sb.append(',');
            firstMap = false;
            sb.append('"').append(escapeJson(entry.getKey())).append("\":[");
            boolean first = true;
            for (LiveAircraftSnapshot f : entry.getValue()) {
                if (!first) sb.append(',');
                first = false;
                sb.append('{')
                        .append("\"planeId\":\"").append(escapeJson(f.planeId())).append("\",")
                        .append("\"routeId\":\"").append(escapeJson(f.routeId())).append("\",")
                        .append("\"destId\":\"").append(escapeJson(f.destId())).append("\",")
                        .append("\"planeLabel\":\"").append(escapeJson(f.planeLabel())).append("\",")
                        .append("\"routeLabel\":\"").append(escapeJson(f.routeLabel())).append("\",")
                        .append("\"destLabel\":\"").append(escapeJson(f.destLabel())).append("\",")
                        .append("\"destDetail\":\"").append(escapeJson(f.destDetail())).append("\",")
                        .append("\"html\":\"").append(escapeJson(f.html())).append("\",")
                        .append(String.format(Locale.ROOT,
                                "\"x\":%.2f,\"y\":%.2f,\"z\":%.2f,\"vx\":%.2f,\"vy\":%.2f,\"vz\":%.2f,",
                                f.x(), f.y(), f.z(), f.vxBps(), f.vyBps(), f.vzBps()))
                        .append("\"hasDest\":").append(f.hasDest()).append(',')
                        .append("\"showLine\":").append(f.showLine()).append(',')
                        .append(String.format(Locale.ROOT,
                                "\"destX\":%.2f,\"destY\":%.2f,\"destZ\":%.2f,",
                                f.destX(), f.destY(), f.destZ()))
                        .append(String.format(Locale.ROOT,
                                "\"lineColor\":{\"r\":%d,\"g\":%d,\"b\":%d,\"a\":%.2f}",
                                f.lineR(), f.lineG(), f.lineB(), f.lineA()))
                        .append('}');
            }
            sb.append(']');
        }
        sb.append("}}");
        return sb.toString();
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    public static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }
}
