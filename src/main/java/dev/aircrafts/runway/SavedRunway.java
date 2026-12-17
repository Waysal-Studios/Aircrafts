package dev.aircrafts.runway;

import dev.aircrafts.flight.FlightMath;
import org.bukkit.util.Vector;

/**
 * Immutable snapshot of a player-marked runway defined by placed Start and End blocks.
 */
public final class SavedRunway {

    private final String name;
    private final String worldName;
    private final RunwayType type;

    private final boolean hasStart;
    private final double startX;
    private final double startY;
    private final double startZ;

    private final boolean hasEnd;
    private final double endX;
    private final double endY;
    private final double endZ;

    public SavedRunway(String name, String worldName,
                       boolean hasStart, double startX, double startY, double startZ,
                       boolean hasEnd, double endX, double endY, double endZ) {
        this(name, worldName, RunwayType.BOTH, hasStart, startX, startY, startZ, hasEnd, endX, endY, endZ);
    }

    public SavedRunway(String name, String worldName, RunwayType type,
                       boolean hasStart, double startX, double startY, double startZ,
                       boolean hasEnd, double endX, double endY, double endZ) {
        this.name = name;
        this.worldName = worldName;
        this.type = type == null ? RunwayType.BOTH : type;
        this.hasStart = hasStart;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
        this.hasEnd = hasEnd;
        this.endX = endX;
        this.endY = endY;
        this.endZ = endZ;
    }

    public String getName() { return name; }
    public String getWorldName() { return worldName; }
    public RunwayType getType() { return type; }
    public boolean allowsTakeoff() { return type.allowsTakeoff(); }
    public boolean allowsLanding() { return type.allowsLanding(); }

    public boolean hasStart() { return hasStart; }
    public double getStartX() { return startX; }
    public double getStartY() { return startY; }
    public double getStartZ() { return startZ; }

    public boolean hasEnd() { return hasEnd; }
    public double getEndX() { return endX; }
    public double getEndY() { return endY; }
    public double getEndZ() { return endZ; }

    /**
     * A runway is complete and usable by Autopilot once both Start and End blocks are placed
     * at least 20 blocks apart.
     */
    public boolean isComplete() {
        return hasStart && hasEnd && getLength() >= 20.0;
    }

    public double getLength() {
        if (!hasStart || !hasEnd) return 0.0;
        return Math.hypot(endX - startX, endZ - startZ);
    }

    /**
     * Minecraft yaw from Start -> End (or End -> Start when {@code reverse} is true).
     */
    public float getHeadingYaw(boolean reverse) {
        double dx = reverse ? (startX - endX) : (endX - startX);
        double dz = reverse ? (startZ - endZ) : (endZ - startZ);
        return FlightMath.yawFromHorizontal(dx, dz);
    }

    /**
     * Two-digit ICAO compass designation (e.g., "36", "09", "18", "27").
     */
    public String getDesignation(boolean reverse) {
        double compass = FlightMath.minecraftYawToMapCompassDeg(getHeadingYaw(reverse));
        int num = (int) Math.round(compass / 10.0);
        if (num <= 0) num = 36;
        if (num > 36) num = 36;
        return String.format("%02d", num);
    }

    public double getEntryX(boolean reverse) { return reverse ? endX : startX; }
    public double getEntryY(boolean reverse) { return reverse ? endY : startY; }
    public double getEntryZ(boolean reverse) { return reverse ? endZ : startZ; }

    public double getExitX(boolean reverse) { return reverse ? startX : endX; }
    public double getExitY(boolean reverse) { return reverse ? startY : endY; }
    public double getExitZ(boolean reverse) { return reverse ? startZ : endZ; }

    /**
     * Horizontal unit direction vector from entry threshold toward exit end.
     */
    public Vector getForwardDirection(boolean reverse) {
        return FlightMath.horizontalDirectionFromYaw(getHeadingYaw(reverse));
    }

    public SavedRunway withStart(String world, double x, double y, double z) {
        return new SavedRunway(name, world, type, true, x, y, z, hasEnd, endX, endY, endZ);
    }

    public SavedRunway withEnd(String world, double x, double y, double z) {
        return new SavedRunway(name, world, type, hasStart, startX, startY, startZ, true, x, y, z);
    }

    public SavedRunway withName(String newName) {
        return new SavedRunway(newName, worldName, type, hasStart, startX, startY, startZ, hasEnd, endX, endY, endZ);
    }

    public SavedRunway withType(RunwayType newType) {
        return new SavedRunway(name, worldName, newType, hasStart, startX, startY, startZ, hasEnd, endX, endY, endZ);
    }

    public SavedRunway withoutStart() {
        return new SavedRunway(name, worldName, type, false, 0, 0, 0, hasEnd, endX, endY, endZ);
    }

    public SavedRunway withoutEnd() {
        return new SavedRunway(name, worldName, type, hasStart, startX, startY, startZ, false, 0, 0, 0);
    }
}
