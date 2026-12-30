package dev.aircrafts;

import dev.aircrafts.cockpit.PilotInventoryManager;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.integration.AircraftBlueMapBridge;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import dev.aircrafts.model.AircraftSeatLayout;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class AircraftsTest {

    @Test
    void seatLayoutHasOneCockpitAndTenDistinctPassengerSeats() {
        assertEquals(10, AircraftSeatLayout.PASSENGER_SEAT_COUNT);
        assertEquals(11, AircraftSeatLayout.TOTAL_SEATS);
        assertEquals(10, AircraftSeatLayout.PASSENGER_SEATS.size());

        Set<String> codes = new HashSet<>();
        for (AircraftSeatLayout.SeatSpec seat : AircraftSeatLayout.PASSENGER_SEATS) {
            assertTrue(codes.add(seat.code()), "Duplicate seat code: " + seat.code());
            // All passenger seats should be behind cockpit
            assertTrue(seat.localZ() < AircraftSeatLayout.PILOT_SEAT.localZ());
        }
        assertEquals(2, PilotInventoryManager.GEAR_LEVER_SLOT);
        assertEquals(4, PilotInventoryManager.CENTER_COCKPIT_SLOT);
        assertEquals(7, PilotInventoryManager.INVENTORY_CHEST_SLOT);
        assertEquals(6, PilotInventoryManager.ControlAction.values().length,
                "Pilot hotbar should have 6 controls: Throttle Down, Throttle Up, Gear Lever, Cockpit Menu, Real Inventory Chest, Leave Cockpit");
    }

    @Test
    void quaternionRotationMatchesMinecraftYawAndPitch() {
        // Yaw = 0 -> nose (+Z) points South (0, 0, +1)
        Quaternionf qSouth = AircraftSeatLayout.buildRotation(0f, 0f, 0f);
        Vector3f vSouth = AircraftSeatLayout.rotateLocal(qSouth, 0f, 0f, 1f);
        assertEquals(0.0, vSouth.x, 1e-4);
        assertEquals(0.0, vSouth.y, 1e-4);
        assertEquals(1.0, vSouth.z, 1e-4);

        // Yaw = 90 -> West (-X)
        Quaternionf qWest = AircraftSeatLayout.buildRotation(90f, 0f, 0f);
        Vector3f vWest = AircraftSeatLayout.rotateLocal(qWest, 0f, 0f, 1f);
        assertEquals(-1.0, vWest.x, 1e-4);
        assertEquals(0.0, vWest.z, 1e-4);

        // Pitch = -30 (nose up) -> +Y > 0
        Quaternionf qClimb = AircraftSeatLayout.buildRotation(0f, -30f, 0f);
        Vector3f vClimb = AircraftSeatLayout.rotateLocal(qClimb, 0f, 0f, 1f);
        assertTrue(vClimb.y > 0.45, "Expected nose-up +Y, got " + vClimb.y);
    }

    @Test
    void configDefaultsMatchFuel25000AndRunwaySpecs() {
        var in = getClass().getClassLoader().getResourceAsStream("config.yml");
        assertNotNull(in);
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        AircraftsConfig cfg = new AircraftsConfig(yaml, null);

        assertEquals(25000, cfg.getFuelMaxCapacity());
        assertEquals(1500.0, cfg.getTakeoffMinRunwayDistance(), 0.01);
        assertEquals(1250.0, cfg.getLandingTargetRolloutDistance(), 0.01);
        assertEquals(500.0, cfg.getAutopilotCruiseAltitudeY(), 0.01);
        assertTrue(cfg.getFlightCruiseSpeedBps() >= 80.0, "Boeing 787 cruise speed should exceed Elytra cap");
        assertTrue(cfg.getFlightMaxSpeedBps() >= 100.0, "Boeing 787 max speed should reach jetliner speeds");
        assertTrue(cfg.getAutopilotCruiseSpeedBps() >= 85.0, "Autopilot cruise should fly at jetliner speed");
        assertTrue(cfg.isRpmAutoPush());
        assertTrue(cfg.isGpwsEnabled());
        assertTrue(cfg.isBlueMapEnabled());
    }

    @Test
    void pluginYmlDeclaresPaper264AndSoftDepends() {
        var in = getClass().getClassLoader().getResourceAsStream("plugin.yml");
        assertNotNull(in);
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        assertEquals("Aircrafts", yaml.getString("name"));
        assertEquals("26.4.1", yaml.getString("api-version"));
        assertTrue(yaml.getStringList("softdepend").contains("ResourcePackManager"));
        assertTrue(yaml.getStringList("softdepend").contains("BlueMap"));
        assertNotNull(yaml.getConfigurationSection("commands.aircraft"));
        assertTrue(yaml.getStringList("commands.aircraft.aliases").contains("airplane"));
    }

    @Test
    void resourcePackZipContainsValidBoeing787ModelsTextureAndGpwsAudio() throws Exception {
        byte[] zip1 = AircraftResourcePackInstaller.buildResourcePackZipBytes(getClass().getClassLoader());
        byte[] zip2 = AircraftResourcePackInstaller.buildResourcePackZipBytes(getClass().getClassLoader());
        assertEquals(AircraftResourcePackInstaller.sha256Hex(zip1),
                AircraftResourcePackInstaller.sha256Hex(zip2), "Resource pack ZIP must be deterministic");

        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip1))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }

        for (String expected : AircraftResourcePackInstaller.PACK_ENTRIES) {
            assertTrue(entries.containsKey(expected), "Missing ZIP entry: " + expected);
            assertTrue(entries.get(expected).length > 10, "Empty ZIP entry: " + expected);
        }

        // Verify valid PNG magic signature on boeing_787.png and oil_fuel.png
        byte[] png = entries.get("assets/aircrafts/textures/item/boeing_787.png");
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', (char) png[1]);
        assertEquals('N', (char) png[2]);
        assertEquals('G', (char) png[3]);

        byte[] oilPng = entries.get("assets/aircrafts/textures/item/oil_fuel.png");
        assertNotNull(oilPng);
        assertEquals((byte) 0x89, oilPng[0]);
        assertEquals('P', (char) oilPng[1]);
        assertEquals('N', (char) oilPng[2]);
        assertEquals('G', (char) oilPng[3]);

        // Verify valid OGG magic signature on GPWS audio
        byte[] ogg = entries.get("assets/aircrafts/sounds/gpws/terrain_pull_up.ogg");
        assertEquals("OggS", new String(ogg, 0, 4, StandardCharsets.US_ASCII));

        // Verify both 3D models bake the 180-degree Y forward alignment into display.fixed and head (Bedrock Geyser)
        String groundJson = new String(entries.get("assets/aircrafts/models/item/boeing_787_ground.json"), StandardCharsets.UTF_8);
        String airborneJson = new String(entries.get("assets/aircrafts/models/item/boeing_787_airborne.json"), StandardCharsets.UTF_8);
        assertTrue(groundJson.contains("\"fixed\"") && groundJson.contains("\"head\"") && groundJson.contains("180"),
                "Ground model must bake 180 deg Y fixed & head rotations");
        assertTrue(airborneJson.contains("\"fixed\"") && airborneJson.contains("\"head\"") && airborneJson.contains("180"),
                "Airborne model must bake 180 deg Y fixed & head rotations");
    }

    @Test
    void runwayYamlRoundTripMatchesElytraFlySchema() throws Exception {
        Path tmp = Files.createTempFile("elytrafly-runways-sync-", ".yml");
        try {
            dev.aircrafts.runway.SavedRunway sample = new dev.aircrafts.runway.SavedRunway(
                    "KJFK-04L", "world", dev.aircrafts.runway.RunwayType.BOTH,
                    true, 100.5, 65.0, 200.5,
                    true, 100.5, 65.0, 2200.5);
            assertTrue(dev.aircrafts.runway.RunwayRegistry.writeRunwaysToFile(tmp.toFile(), java.util.List.of(sample)));

            Map<String, dev.aircrafts.runway.SavedRunway> loaded = dev.aircrafts.runway.RunwayRegistry.readRunwaysFromFile(tmp.toFile());
            assertEquals(1, loaded.size());
            dev.aircrafts.runway.SavedRunway r = loaded.get("kjfk-04l");
            assertNotNull(r);
            assertEquals("KJFK-04L", r.getName());
            assertEquals(2000.0, r.getLength(), 0.01);
            assertTrue(r.isComplete());
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void cockpitDialogsUseNoChestMenusAndRealInventoryControlExists() throws Exception {
        Path cockpitMenuPath = Path.of("src/main/java/dev/aircrafts/cockpit/CockpitMenu.java");
        assertTrue(Files.exists(cockpitMenuPath));
        String content = Files.readString(cockpitMenuPath, StandardCharsets.UTF_8);
        assertFalse(content.contains("createInventory("),
                "CockpitMenu must use Vanilla Server Dialogs only (only PilotInventoryManager opens the real-inventory chest GUI)!");
        assertNotNull(dev.aircrafts.cockpit.PilotInventoryManager.ControlAction.valueOf("OPEN_INVENTORY"));
    }

    @Test
    void autoTaxiOtherSidePicksOppositeEndAndLinesUpForTakeoff() {
        dev.aircrafts.runway.SavedRunway rwy = new dev.aircrafts.runway.SavedRunway(
                "BoscoNation1", "world", dev.aircrafts.runway.RunwayType.BOTH,
                true, 0.0, 64.0, 0.0,
                true, 0.0, 64.0, 2000.0);

        // Parked near Start (0, 0) -> should taxi to End (0, 2000) and line up facing back toward Start (yaw=180 / RWY 36)
        var fromStart = dev.aircrafts.flight.AircraftManager.computeOtherSideTarget(rwy, 0.0, 10.0);
        assertEquals(2000.0, fromStart.targetZ(), 0.01);
        assertEquals(1990.0, fromStart.distanceBlocks(), 0.01);
        assertEquals(rwy.getHeadingYaw(true), fromStart.arrivalYaw(), 0.1f);

        // Parked near End (0, 2000) -> should taxi to Start (0, 0) and line up facing back toward End (yaw=0 / RWY 18)
        var fromEnd = dev.aircrafts.flight.AircraftManager.computeOtherSideTarget(rwy, 0.0, 1980.0);
        assertEquals(0.0, fromEnd.targetZ(), 0.01);
        assertEquals(1980.0, fromEnd.distanceBlocks(), 0.01);
        assertEquals(rwy.getHeadingYaw(false), fromEnd.arrivalYaw(), 0.1f);

        // Explicit side selection from middle of runway (Start Side vs End/Stop Side)
        var pickStart = dev.aircrafts.flight.AircraftManager.computeRunwaySideTarget(rwy, false, 0.0, 700.0);
        assertEquals(0.0, pickStart.targetZ(), 0.01);
        assertEquals("Start Side", pickStart.sideLabel());
        assertEquals(rwy.getHeadingYaw(false), pickStart.arrivalYaw(), 0.1f);

        var pickEnd = dev.aircrafts.flight.AircraftManager.computeRunwaySideTarget(rwy, true, 0.0, 700.0);
        assertEquals(2000.0, pickEnd.targetZ(), 0.01);
        assertEquals("End/Stop Side", pickEnd.sideLabel());
        assertEquals(rwy.getHeadingYaw(true), pickEnd.arrivalYaw(), 0.1f);
    }

    @Test
    void runwayBuilderDefaultsAre2500mWidebodyAndPatternValid() {
        assertEquals(2500, dev.aircrafts.runway.RunwayPattern.DEFAULT_LENGTH);
        assertEquals(35, dev.aircrafts.runway.RunwayPattern.DEFAULT_WIDTH);
        assertEquals(3, dev.aircrafts.runway.RunwayPattern.SHOULDER_WIDTH);
        int halfW = dev.aircrafts.runway.RunwayPattern.DEFAULT_WIDTH / 2;
        assertEquals(org.bukkit.Material.WHITE_CONCRETE,
                dev.aircrafts.runway.RunwayPattern.surfaceMaterialAt(500, halfW - 1, 2500, halfW,
                        dev.aircrafts.runway.RunwayPattern.CardinalHeading.NORTH));
        assertEquals(org.bukkit.Material.GRAY_CONCRETE,
                dev.aircrafts.runway.RunwayPattern.surfaceMaterialAt(500, halfW + 2, 2500, halfW,
                        dev.aircrafts.runway.RunwayPattern.CardinalHeading.NORTH));
    }

    @Test
    void cockpitHudCompassCardinalAndFuelEnduranceFormatCleanly() {
        assertEquals("N", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(0.0));
        assertEquals("NE", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(45.0));
        assertEquals("E", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(90.0));
        assertEquals("S", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(180.0));
        assertEquals("W", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(270.0));
        assertEquals("N", dev.aircrafts.hud.CockpitScoreboardHud.formatCompassCardinal(359.0));

        assertEquals("0m", dev.aircrafts.hud.CockpitScoreboardHud.formatEndurance(0.0));
        assertEquals("45s", dev.aircrafts.hud.CockpitScoreboardHud.formatEndurance(45.0));
        assertEquals("12m", dev.aircrafts.hud.CockpitScoreboardHud.formatEndurance(720.0));
        assertEquals("2h05m", dev.aircrafts.hud.CockpitScoreboardHud.formatEndurance(7500.0));
    }

    @Test
    void landingGearEnginesAndSystemErrorsStateMachineWorks() {
        var ac = new dev.aircrafts.model.Boeing787Aircraft(
                java.util.UUID.randomUUID(), "B787-TEST", java.util.UUID.randomUUID(), "Pilot",
                new org.bukkit.Location(null, 0, 64, 0, 0f, 0f), 500);

        // Gear starts DOWN, transits UP over 50 ticks
        assertTrue(ac.isLandingGearDeployed());
        assertTrue(ac.startGearTransit(false, 100L));
        assertTrue(ac.isLandingGearMoving());
        assertFalse(ac.tickLandingGear(120L));
        assertTrue(ac.tickLandingGear(150L));
        assertTrue(ac.isLandingGearLockedUp());

        // Dual Left & Right GEnx engines start OFF, spool up independently over 60 ticks
        assertEquals(0.0, ac.getEngineThrustMultiplier(), 1e-6);
        assertTrue(ac.startLeftEngine(200L));
        assertEquals(1, ac.tickEngines(260L, true));
        assertTrue(ac.isLeftEngineRunning());
        assertEquals(0.55, ac.getEngineThrustMultiplier(), 1e-6);
        assertEquals(1.0, ac.getAsymmetricYawDirection(), 1e-6);

        assertTrue(ac.startRightEngine(300L));
        assertEquals(2, ac.tickEngines(360L, true));
        assertTrue(ac.areBothEnginesRunning());
        assertEquals(1.0, ac.getEngineThrustMultiplier(), 1e-6);
        assertEquals(0.0, ac.getAsymmetricYawDirection(), 1e-6);

        // System errors: Left Engine Fire, Broken Gear, Fuel Leak, AP Fault -> Fix All
        ac.setLeftEngineOnFire(true);
        ac.setLandingGearBroken(true);
        ac.setFuelLeakActive(true);
        ac.setAutopilotBroken(true);
        assertTrue(ac.isLeftEngineOnFire());
        assertEquals(dev.aircrafts.model.Boeing787Aircraft.EngineState.FAILED, ac.getLeftEngineState());
        assertEquals(4, ac.countActiveSystemErrors());

        ac.clearAllSystemErrors();
        assertFalse(ac.hasAnySystemError());
        assertEquals(0, ac.countActiveSystemErrors());
    }

    @Test
    void landingRolloutAndAutopilotAndBlueMapMathWorkCorrectly() {
        double brakeDecel = FlightMath.computeLandingBrakeDecel(32.0, 32.0, 2.2, 1250.0);
        double estStop = FlightMath.estimateStoppingDistance(32.0, 2.2, brakeDecel);
        assertEquals(1250.0, estStop, 1.0);
        // Even a faster touchdown scales wheel brakes cleanly to the configured 1250m landing distance
        double fastBrakeDecel = FlightMath.computeLandingBrakeDecel(55.0, 32.0, 2.2, 1250.0);
        assertEquals(1250.0, FlightMath.estimateStoppingDistance(55.0, 2.2, fastBrakeDecel), 1.0);

        // Straight-in ILS autoland forward localizer never circles behind aircraft
        FlightMath.AutolandStepResult ils = FlightMath.computeAutolandFinalStep(
                0, 180, -800, 0f, 5f, new Vector(0, -0.1, 1.4),
                0, 64, 0, 0f, 2000.0, 28.0, 65.0, 64.0);
        assertFalse(ils.missedApproach());
        assertTrue(Math.abs(FlightMath.normalizeAngleDelta(0f, ils.newYaw())) <= 30.0);

        String html = AircraftBlueMapBridge.buildBoeing787MarkerHtml(
                "B787-781", "Pilot1", 6, "AP CRUISE", 180.0, 70.0, "KT",
                500.0, 24000, 25000, true, "KJFK", 1000, 64, 2000, 1500.0, "00:42");
        assertTrue(html.contains("B787-781"));
        assertTrue(html.contains("PAX 6/10"));
        assertTrue(html.contains("FUEL 24000/25000"));
    }

    @Test
    void routeNavigationCirclesArePerpendicularWithExactRadius() {
        Vector center = new Vector(100, 450, 200);
        Vector tangent = new Vector(0.6, -0.1, 0.8).normalize();
        double radius = 8.0;

        var pts = dev.aircrafts.hud.RouteNavigationRenderer.computeCirclePoints(center, tangent, radius, 24);
        assertEquals(24, pts.size());
        for (Vector pt : pts) {
            Vector offset = pt.clone().subtract(center);
            assertEquals(radius, offset.length(), 1e-4, "Every circle point must lie at exact radius");
            assertEquals(0.0, offset.dot(tangent), 1e-4, "Circle plane must be perpendicular to route tangent");
        }

        // Verify recommended rings are generated along a route to a destination
        var rings = dev.aircrafts.hud.RouteNavigationRenderer.computeRecommendedRings(
                0, 300, 0, dev.aircrafts.flight.FlightPhase.AIRBORNE,
                true, 0, 64, 2500, false,
                null, false, false, 0, 0, 0,
                500.0, 1600.0, 36.0, 90.0, 8.0, 5);
        assertFalse(rings.isEmpty(), "Should generate 3D route circles ahead along the flight path");
        assertEquals(dev.aircrafts.hud.RouteNavigationRenderer.RingStyle.NEXT_GATE, rings.get(0).style());
    }

    @Test
    void aircraftStorageRoundTripPersistsAcrossRestarts() throws Exception {
        Path tmp = Files.createTempFile("aircrafts-persist-", ".yml");
        try {
            java.util.UUID id = java.util.UUID.randomUUID();
            java.util.UUID owner = java.util.UUID.randomUUID();
            var rec = new dev.aircrafts.model.AircraftStorage.SavedAircraftRecord(
                    id, "B787-999", owner, "ItsHenryLok", "world",
                    120.5, 65.0, -450.25, 90.0f, 18500, true,
                    "BoscoNation1", false, "KJFK", true,
                    true, 1000.0, 65.0, 2000.0
            );
            assertTrue(dev.aircrafts.model.AircraftStorage.writeAll(tmp.toFile(), java.util.List.of(rec)));

            var loaded = dev.aircrafts.model.AircraftStorage.readAll(tmp.toFile());
            assertEquals(1, loaded.size());
            var r = loaded.get(0);
            assertEquals(id, r.aircraftId());
            assertEquals("B787-999", r.callsign());
            assertEquals(18500, r.fuelCount());
            assertEquals("BoscoNation1", r.selectedTakeoffRunwayName());
            assertEquals("KJFK", r.destinationRunwayName());
            assertTrue(r.destinationRunwayReverse());
            assertTrue(r.autopilotTargetSet());
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void autoScaledTakeoffAccelerationLiftsOffAtConfiguredDistance() {
        double targetDist = 1200.0;
        double v = 5.0;
        double vR = 52.0;
        double accel = FlightMath.computeTakeoffAccelerationForDistance(v, vR, targetDist);
        double dist = 0.0;
        int ticks = 0;
        while (!FlightMath.isTakeoffReady(v, vR, dist, targetDist) && ticks < 5000) {
            v = FlightMath.updateTakeoffSpeed(v, true, false, accel, 4.5, vR, FlightMath.TICK_DT);
            dist += v * FlightMath.TICK_DT;
            ticks++;
        }
        assertTrue(FlightMath.isTakeoffReady(v, vR, dist, targetDist), "Should reach liftoff");
        assertEquals(targetDist, dist, 15.0, "Liftoff should occur right at configured 1200 blocks");
    }

    @Test
    void airportLayoutCreatesThree4KmRunwaysAndPreviewFootprints() {
        var layout = new dev.aircrafts.airport.AirportLayout(
                "HKG Intl", "world", 1000, 64, 2000,
                dev.aircrafts.runway.RunwayPattern.CardinalHeading.EAST, true
        );
        assertEquals("HKG Intl", layout.getAirportName());
        assertTrue(layout.isClearAbove());
        assertEquals(3, layout.getRunways().size());

        for (var spec : layout.getRunways()) {
            assertTrue(spec.registeredName().startsWith("HKG Intl RWY "),
                    "Runway should include airport name & ICAO code: " + spec.registeredName());
            double len = Math.hypot(spec.endX() - spec.startX(), spec.endZ() - spec.startZ());
            assertEquals(3999.0, len, 0.5, "Every airport runway must be 4,000 blocks long");
            var saved = spec.toSavedRunway("world");
            assertTrue(saved.isComplete());
            assertEquals(spec.registeredName(), saved.getName());
        }

        // Verify BlueMap preview covers all 3 runways + terminal, tower, apron, hangars, fuel farm, fire station
        var boxes = layout.getPreviewFootprints();
        assertEquals(10, boxes.size());
    }

    @Test
    void airportHistoryStoreGzipRoundTripSupportsUndoAndRedo() throws Exception {
        Path tmp = Files.createTempFile("airport-journal-", ".bin.gz");
        try {
            java.util.List<String> palette;
            try (var writer = new dev.aircrafts.airport.AirportHistoryStore.JournalWriter(tmp)) {
                writer.recordStrings(10, 64, 20, "minecraft:grass_block", "minecraft:black_concrete");
                writer.recordStrings(11, 65, 20, "minecraft:stone", "minecraft:air");
                // Identical before/after should be skipped
                writer.recordStrings(12, 65, 20, "minecraft:air", "minecraft:air");
                assertEquals(2L, writer.getCount());
                palette = writer.getPaletteSnapshot();
            }

            try (var reader = new dev.aircrafts.airport.AirportHistoryStore.JournalReader(tmp)) {
                var c1 = reader.next();
                assertNotNull(c1);
                assertEquals(10, c1.x());
                assertEquals("minecraft:grass_block", palette.get(c1.beforeId()));
                assertEquals("minecraft:black_concrete", palette.get(c1.afterId()));

                var c2 = reader.next();
                assertNotNull(c2);
                assertEquals(11, c2.x());
                assertEquals("minecraft:stone", palette.get(c2.beforeId()));
                assertEquals("minecraft:air", palette.get(c2.afterId()));

                assertNull(reader.next());
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void smallGroundCoverBlocksDoNotBlockOrCrashAircraft() {
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("SNOW"));
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("WHITE_CARPET"));
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("RED_CARPET"));
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("MOSS_CARPET"));
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("STONE_PRESSURE_PLATE"));
        assertTrue(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("RAIL"));
        assertFalse(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("STONE"));
        assertFalse(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("BLACK_CONCRETE"));
        assertFalse(dev.aircrafts.flight.RunwayAnalyzer.isSmallPassableMaterialName("BRICKS"));
    }
}
