package dev.aircrafts.runway;

import java.util.Locale;

/**
 * Operational designation of a saved runway.
 */
public enum RunwayType {
    /** Allowed for both takeoffs and landings (default). */
    BOTH("Takeoff & Landing"),
    /** Designated primarily for departures (takeoffs). */
    TAKEOFF("Takeoff Only"),
    /** Designated primarily for arrivals (landings). */
    LANDING("Landing Only");

    private final String displayName;

    RunwayType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean allowsTakeoff() {
        return this == BOTH || this == TAKEOFF;
    }

    public boolean allowsLanding() {
        return this == BOTH || this == LANDING;
    }

    public static RunwayType parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "takeoff", "dep", "departure", "to" -> TAKEOFF;
            case "landing", "land", "arr", "arrival" -> LANDING;
            case "both", "all", "any" -> BOTH;
            default -> null;
        };
    }

    public static RunwayType parseOrDefault(String raw, RunwayType fallback) {
        RunwayType parsed = parseOrNull(raw);
        return parsed != null ? parsed : fallback;
    }
}
