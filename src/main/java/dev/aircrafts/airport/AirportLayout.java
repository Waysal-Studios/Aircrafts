package dev.aircrafts.airport;

import dev.aircrafts.runway.RunwayPattern;
import dev.aircrafts.runway.RunwayType;
import dev.aircrafts.runway.SavedRunway;

import java.util.List;

/**
 * Pure deterministic layout and world-coordinate geometry for a full International Airport
 * featuring 3 full-scale 4,000-block runways (2 parallel main runways + 1 perpendicular crosswind runway),
 * parallel & high-speed exit taxiways, central concrete apron with 6 jetbridge gates,
 * Grand Passenger Terminal, 48m Air Traffic Control Tower, 2 Widebody Maintenance Hangars,
 * Aviation Fuel Farm, and ARFF Fire & Rescue Station.
 */
public final class AirportLayout {

    public static final int RUNWAY_LENGTH = 4000;
    public static final int RUNWAY_WIDTH = 35;
    public static final int RUNWAY_HALF_WIDTH = RUNWAY_WIDTH / 2; // 17 (+3 shoulder = 20)

    // Lateral offsets of the two parallel 4km main runways from the airport centerline
    public static final int RWY1_LAT = -130;
    public static final int RWY2_LAT = +130;

    // Crosswind 4km runway sits cleanly beyond the far end of the parallel runways (zero overlap!)
    public static final int RWY3_ALONG = 4110;
    public static final int RWY3_LAT_START = -2000; // spans -2000 .. +1999 = 4000 blocks!

    // Parallel taxiway centerlines between the apron and parallel runways
    public static final int TAXI_NORTH_LAT = -95;
    public static final int TAXI_SOUTH_LAT = +95;
    public static final int TAXI_HALF_WIDTH = 7; // 15 blocks wide

    // High-speed / connector taxiway stations along the parallel runways
    public static final int[] CONNECTOR_ALONGS = {24, 650, 1350, 2000, 2650, 3350, 3975};

    // Central Airport Complex bounds (between parallel taxiways, centered at along=2000)
    public static final int APRON_MIN_ALONG = 1680;
    public static final int APRON_MAX_ALONG = 2320;
    public static final int APRON_MIN_LAT = -86;
    public static final int APRON_MAX_LAT = +86;

    // Terminal building bounds
    public static final int TERMINAL_MIN_ALONG = 1840;
    public static final int TERMINAL_MAX_ALONG = 2160;
    public static final int TERMINAL_MIN_LAT = -32;
    public static final int TERMINAL_MAX_LAT = +32;
    public static final int TERMINAL_HEIGHT = 18;

    // ATC Tower bounds
    public static final int TOWER_MIN_ALONG = 1762;
    public static final int TOWER_MAX_ALONG = 1782;
    public static final int TOWER_MIN_LAT = -10;
    public static final int TOWER_MAX_LAT = +10;
    public static final int TOWER_HEIGHT = 48;

    // Maintenance Hangars (North & South)
    public static final int HANGAR_MIN_ALONG = 2210;
    public static final int HANGAR_MAX_ALONG = 2285;
    public static final int HANGAR_NORTH_MIN_LAT = -68;
    public static final int HANGAR_NORTH_MAX_LAT = -18;
    public static final int HANGAR_SOUTH_MIN_LAT = +18;
    public static final int HANGAR_SOUTH_MAX_LAT = +68;
    public static final int HANGAR_HEIGHT = 22;

    // Aviation Fuel Farm (North) & ARFF Fire Station (South)
    public static final int SERVICE_MIN_ALONG = 1695;
    public static final int SERVICE_MAX_ALONG = 1740;
    public static final int FUEL_FARM_MIN_LAT = -68;
    public static final int FUEL_FARM_MAX_LAT = -24;
    public static final int FIRE_STATION_MIN_LAT = +24;
    public static final int FIRE_STATION_MAX_LAT = +68;

    public record AirportRunwaySpec(
            String registeredName,
            String shortCode,
            int startX, int startY, int startZ,
            int endX, int endY, int endZ,
            RunwayPattern.CardinalHeading heading,
            int length,
            int halfWidth
    ) {
        public SavedRunway toSavedRunway(String worldName) {
            return new SavedRunway(
                    registeredName,
                    worldName,
                    RunwayType.BOTH,
                    true, startX + 0.5, startY + 1.0, startZ + 0.5,
                    true, endX + 0.5, endY + 1.0, endZ + 0.5
            );
        }
    }

    public record FootprintBox(
            String id,
            String label,
            int minX, int maxX,
            int minZ, int maxZ,
            int y,
            int colorR, int colorG, int colorB
    ) {
        public double centerX() { return (minX + maxX) * 0.5; }
        public double centerZ() { return (minZ + maxZ) * 0.5; }
    }

    private final String airportName;
    private final String worldName;
    private final int originX;
    private final int deckY;
    private final int originZ;
    private final RunwayPattern.CardinalHeading heading;
    private final RunwayPattern.CardinalHeading crossHeading;
    private final boolean clearAbove;
    private final List<AirportRunwaySpec> runways;

    public AirportLayout(String airportName, String worldName, int originX, int deckY, int originZ,
                         RunwayPattern.CardinalHeading heading, boolean clearAbove) {
        this.airportName = sanitizeAirportName(airportName);
        this.worldName = worldName;
        this.originX = originX;
        this.deckY = deckY;
        this.originZ = originZ;
        this.heading = heading;
        this.crossHeading = rotateClockwise(heading);
        this.clearAbove = clearAbove;
        this.runways = computeRunwaySpecs();
    }

    public static String sanitizeAirportName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Intl Airport";
        }
        String cleaned = raw.trim().replaceAll("\\s+", " ");
        return cleaned.length() > 28 ? cleaned.substring(0, 28).trim() : cleaned;
    }

    public static RunwayPattern.CardinalHeading rotateClockwise(RunwayPattern.CardinalHeading h) {
        return switch (h) {
            case NORTH -> RunwayPattern.CardinalHeading.EAST;
            case EAST -> RunwayPattern.CardinalHeading.SOUTH;
            case SOUTH -> RunwayPattern.CardinalHeading.WEST;
            case WEST -> RunwayPattern.CardinalHeading.NORTH;
        };
    }

    public int toWorldX(int along, int lateral) {
        return originX + heading.forwardX() * along + heading.rightX() * lateral;
    }

    public int toWorldZ(int along, int lateral) {
        return originZ + heading.forwardZ() * along + heading.rightZ() * lateral;
    }

    private List<AirportRunwaySpec> computeRunwaySpecs() {
        // Runway 1 (Left Parallel Main - 4000m)
        String code1 = heading.startDesignation() + "L/" + heading.oppositeDesignation() + "R";
        AirportRunwaySpec r1 = new AirportRunwaySpec(
                airportName + " RWY " + code1,
                code1,
                toWorldX(0, RWY1_LAT), deckY, toWorldZ(0, RWY1_LAT),
                toWorldX(RUNWAY_LENGTH - 1, RWY1_LAT), deckY, toWorldZ(RUNWAY_LENGTH - 1, RWY1_LAT),
                heading, RUNWAY_LENGTH, RUNWAY_HALF_WIDTH
        );

        // Runway 2 (Right Parallel Main - 4000m)
        String code2 = heading.startDesignation() + "R/" + heading.oppositeDesignation() + "L";
        AirportRunwaySpec r2 = new AirportRunwaySpec(
                airportName + " RWY " + code2,
                code2,
                toWorldX(0, RWY2_LAT), deckY, toWorldZ(0, RWY2_LAT),
                toWorldX(RUNWAY_LENGTH - 1, RWY2_LAT), deckY, toWorldZ(RUNWAY_LENGTH - 1, RWY2_LAT),
                heading, RUNWAY_LENGTH, RUNWAY_HALF_WIDTH
        );

        // Runway 3 (Perpendicular Crosswind - 4000m)
        String code3 = crossHeading.startDesignation() + "/" + crossHeading.oppositeDesignation();
        AirportRunwaySpec r3 = new AirportRunwaySpec(
                airportName + " RWY " + code3,
                code3,
                toWorldX(RWY3_ALONG, RWY3_LAT_START), deckY, toWorldZ(RWY3_ALONG, RWY3_LAT_START),
                toWorldX(RWY3_ALONG, RWY3_LAT_START + RUNWAY_LENGTH - 1), deckY, toWorldZ(RWY3_ALONG, RWY3_LAT_START + RUNWAY_LENGTH - 1),
                crossHeading, RUNWAY_LENGTH, RUNWAY_HALF_WIDTH
        );

        return List.of(r1, r2, r3);
    }

    public FootprintBox boxFromLocal(String id, String label, int along0, int along1, int lat0, int lat1,
                                     int r, int g, int b) {
        int x1 = toWorldX(along0, lat0);
        int z1 = toWorldZ(along0, lat0);
        int x2 = toWorldX(along1, lat1);
        int z2 = toWorldZ(along1, lat1);
        int x3 = toWorldX(along0, lat1);
        int z3 = toWorldZ(along0, lat1);
        int x4 = toWorldX(along1, lat0);
        int z4 = toWorldZ(along1, lat0);
        int minX = Math.min(Math.min(x1, x2), Math.min(x3, x4));
        int maxX = Math.max(Math.max(x1, x2), Math.max(x3, x4));
        int minZ = Math.min(Math.min(z1, z2), Math.min(z3, z4));
        int maxZ = Math.max(Math.max(z1, z2), Math.max(z3, z4));
        return new FootprintBox(id, label, minX, maxX, minZ, maxZ, deckY + 1, r, g, b);
    }

    /**
     * Returns all labeled footprints for BlueMap preview rendering (3 runways, apron, terminal,
     * ATC tower, 2 hangars, fuel farm, fire station).
     */
    public List<FootprintBox> getPreviewFootprints() {
        int pad = RUNWAY_HALF_WIDTH + RunwayPattern.SHOULDER_WIDTH;
        return List.of(
                boxFromLocal("rwy1", airportName + " RWY " + runways.get(0).shortCode() + " (4,000m)",
                        0, RUNWAY_LENGTH - 1, RWY1_LAT - pad, RWY1_LAT + pad, 56, 189, 248),
                boxFromLocal("rwy2", airportName + " RWY " + runways.get(1).shortCode() + " (4,000m)",
                        0, RUNWAY_LENGTH - 1, RWY2_LAT - pad, RWY2_LAT + pad, 56, 189, 248),
                boxFromLocal("rwy3", airportName + " RWY " + runways.get(2).shortCode() + " (4,000m Crosswind)",
                        RWY3_ALONG - pad, RWY3_ALONG + pad, RWY3_LAT_START, RWY3_LAT_START + RUNWAY_LENGTH - 1, 34, 211, 238),
                boxFromLocal("apron", airportName + " Main Apron & 6 Gates",
                        APRON_MIN_ALONG, APRON_MAX_ALONG, APRON_MIN_LAT, APRON_MAX_LAT, 148, 163, 184),
                boxFromLocal("terminal", airportName + " Passenger Terminal",
                        TERMINAL_MIN_ALONG, TERMINAL_MAX_ALONG, TERMINAL_MIN_LAT, TERMINAL_MAX_LAT, 250, 204, 21),
                boxFromLocal("tower", airportName + " ATC Tower (48m)",
                        TOWER_MIN_ALONG, TOWER_MAX_ALONG, TOWER_MIN_LAT, TOWER_MAX_LAT, 192, 132, 252),
                boxFromLocal("hangar-n", airportName + " Maintenance Hangar N",
                        HANGAR_MIN_ALONG, HANGAR_MAX_ALONG, HANGAR_NORTH_MIN_LAT, HANGAR_NORTH_MAX_LAT, 251, 146, 60),
                boxFromLocal("hangar-s", airportName + " Maintenance Hangar S",
                        HANGAR_MIN_ALONG, HANGAR_MAX_ALONG, HANGAR_SOUTH_MIN_LAT, HANGAR_SOUTH_MAX_LAT, 251, 146, 60),
                boxFromLocal("fuel-farm", airportName + " Aviation Fuel Farm",
                        SERVICE_MIN_ALONG, SERVICE_MAX_ALONG, FUEL_FARM_MIN_LAT, FUEL_FARM_MAX_LAT, 245, 158, 11),
                boxFromLocal("fire-station", airportName + " ARFF Fire & Rescue",
                        SERVICE_MIN_ALONG, SERVICE_MAX_ALONG, FIRE_STATION_MIN_LAT, FIRE_STATION_MAX_LAT, 248, 113, 113)
        );
    }

    public String getAirportName() { return airportName; }
    public String getWorldName() { return worldName; }
    public int getOriginX() { return originX; }
    public int getDeckY() { return deckY; }
    public int getOriginZ() { return originZ; }
    public RunwayPattern.CardinalHeading getHeading() { return heading; }
    public RunwayPattern.CardinalHeading getCrossHeading() { return crossHeading; }
    public boolean isClearAbove() { return clearAbove; }
    public List<AirportRunwaySpec> getRunways() { return runways; }
}
