package dev.aircrafts.flight;

import dev.aircrafts.config.AircraftsConfig;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * Inspects world terrain around a player to validate runway flatness,
 * surface suitability, clearance above ground, and obstacles ahead.
 */
public final class RunwayAnalyzer {

    public record SurfaceCheck(
            boolean validRunwaySurface,
            double surfaceY,
            Material blockType,
            String failureReason
    ) {}

    public record AheadScanResult(
            boolean clear,
            int clearBlocks,
            String warning
    ) {}

    private RunwayAnalyzer() {}

    /**
     * Returns true if {@code mat} is a small/thin decorative or ground-cover block (snow layer,
     * wool/moss carpet, pressure plate, rail, petals, etc.) that should never impede, stop,
     * or crash a heavy Boeing 787 aircraft.
     */
    public static boolean isSmallPassableMaterial(Material mat) {
        if (mat == null || mat.isAir()) return true;
        return isSmallPassableMaterialName(mat.name());
    }

    public static boolean isSmallPassableMaterialName(String name) {
        if (name == null || name.isBlank() || name.equals("AIR") || name.equals("CAVE_AIR") || name.equals("VOID_AIR")) {
            return true;
        }
        if (name.equals("SNOW") || name.equals("MOSS_CARPET") || name.equals("PALE_MOSS_CARPET")
                || name.equals("LILY_PAD") || name.equals("REDSTONE_WIRE")
                || name.equals("REPEATER") || name.equals("COMPARATOR")
                || name.equals("SCULK_VEIN") || name.equals("GLOW_LICHEN")) {
            return true;
        }
        return name.equals("RAIL")
                || name.endsWith("_CARPET")
                || name.endsWith("_PRESSURE_PLATE")
                || name.endsWith("_RAIL")
                || name.endsWith("_BUTTON")
                || name.endsWith("_PETALS")
                || name.contains("LEAF_LITTER")
                || name.contains("WILDFLOWERS");
    }

    /**
     * Returns true if {@code block} is passable or a small/thin ground-cover block (height &le; 0.38)
     * such as snow layers, carpets, grass, rails, or pressure plates, so aircraft glide right over them.
     */
    public static boolean isEffectivelyPassable(Block block) {
        if (block == null) return true;
        if (block.isLiquid()) return false;
        if (block.isPassable()) return true;
        Material type = block.getType();
        if (isSmallPassableMaterial(type)) {
            // Allow full-height 8-layer snow blocks to still count as solid, while snow layers 1-3 & carpets pass cleanly
            if (type == Material.SNOW) {
                BoundingBox box = block.getBoundingBox();
                return box.getHeight() <= 0.51;
            }
            return true;
        }
        BoundingBox box = block.getBoundingBox();
        return box.getHeight() > 0.0 && box.getHeight() <= 0.38;
    }

    /**
     * Checks the ground directly beneath a location to determine exact surface Y
     * and whether it is a valid solid runway surface.
     */
    public static SurfaceCheck checkSurfaceUnder(Location loc, AircraftsConfig config) {
        World world = loc.getWorld();
        if (world == null) {
            return new SurfaceCheck(false, loc.getY(), Material.AIR, "No world");
        }

        // Check slightly below feet first (handles slabs, carpets, full blocks)
        double feetY = loc.getY();
        int bx = loc.getBlockX();
        int bz = loc.getBlockZ();

        Block feetBlock = world.getBlockAt(bx, (int) Math.floor(feetY), bz);
        if (feetBlock.isLiquid()) {
            return new SurfaceCheck(false, feetY, feetBlock.getType(), "Liquid surface");
        }
        if (config.isInvalidRunwayBlock(feetBlock.getType())) {
            return new SurfaceCheck(false, feetY, feetBlock.getType(), "Rough surface: " + feetBlock.getType().name());
        }

        // Look down up to 2 blocks for the supporting solid surface (ignoring thin snow/carpets on top)
        for (int dy = 0; dy <= 2; dy++) {
            Block b = world.getBlockAt(bx, (int) Math.floor(feetY - 0.05) - dy, bz);
            Material type = b.getType();
            if (b.isLiquid()) {
                return new SurfaceCheck(false, b.getY() + 1.0, type, "Water/Lava");
            }
            if (isEffectivelyPassable(b)) {
                continue;
            }
            if (config.isInvalidRunwayBlock(type)) {
                return new SurfaceCheck(false, b.getY() + 1.0, type, "Invalid runway surface");
            }
            BoundingBox box = b.getBoundingBox();
            double topY = box.getHeight() > 0 ? box.getMaxY() : (b.getY() + 1.0);
            if (feetY - topY <= 1.25) {
                return new SurfaceCheck(true, topY, type, null);
            }
        }

        return new SurfaceCheck(false, feetY, Material.AIR, "No solid ground beneath aircraft");
    }

    /**
     * Scans forward along {@code runwayYaw} for {@code scanDistance} blocks to check
     * whether the runway ahead remains flat, solid, and unobstructed at head/body level.
     */
    public static AheadScanResult scanRunwayAhead(Location origin, float runwayYaw, double runwayY,
                                                  double flatnessTolerance, int scanDistance,
                                                  AircraftsConfig config) {
        World world = origin.getWorld();
        if (world == null) {
            return new AheadScanResult(false, 0, "Invalid world");
        }

        Vector dir = FlightMath.horizontalDirectionFromYaw(runwayYaw);
        int clearCount = 0;

        for (int step = 1; step <= scanDistance; step++) {
            double x = origin.getX() + dir.getX() * step;
            double z = origin.getZ() + dir.getZ() * step;
            int bx = (int) Math.floor(x);
            int bz = (int) Math.floor(z);
            int baseY = (int) Math.floor(runwayY);

            // Check clearance at body and head height (ignoring snow layers, carpets & small blocks)
            Block lowerAir = world.getBlockAt(bx, (int) Math.floor(runwayY + 0.35), bz);
            Block upperAir = world.getBlockAt(bx, (int) Math.floor(runwayY + 1.35), bz);
            if (!isEffectivelyPassable(lowerAir) || !isEffectivelyPassable(upperAir)) {
                return new AheadScanResult(false, clearCount, "OBSTACLE " + step + "m AHEAD");
            }

            // Check supporting flat surface around runwayY
            boolean foundFlatGround = false;
            for (int dy = 1; dy >= -2; dy--) {
                Block support = world.getBlockAt(bx, baseY + dy, bz);
                if (isEffectivelyPassable(support)) {
                    continue;
                }
                if (support.isLiquid() || config.isInvalidRunwayBlock(support.getType())) {
                    return new AheadScanResult(false, clearCount, "ROUGH TERRAIN " + step + "m AHEAD");
                }
                BoundingBox box = support.getBoundingBox();
                double topY = box.getHeight() > 0 ? box.getMaxY() : (support.getY() + 1.0);
                if (Math.abs(topY - runwayY) <= flatnessTolerance) {
                    foundFlatGround = true;
                    break;
                }
            }

            if (!foundFlatGround) {
                return new AheadScanResult(false, clearCount, "RUNWAY DROP/BUMP " + step + "m AHEAD");
            }
            clearCount++;
        }

        return new AheadScanResult(true, clearCount, null);
    }

    /**
     * Checks if there is a solid wall obstacle immediately in front of the player (within ~1.2 blocks).
     */
    public static boolean hasImmediateObstacleAhead(Location loc, float yaw) {
        World world = loc.getWorld();
        if (world == null) return false;
        Vector dir = FlightMath.horizontalDirectionFromYaw(yaw);
        for (double dist : new double[]{0.7, 1.25}) {
            int bx = (int) Math.floor(loc.getX() + dir.getX() * dist);
            int bz = (int) Math.floor(loc.getZ() + dir.getZ() * dist);
            Block torso = world.getBlockAt(bx, (int) Math.floor(loc.getY() + 0.5), bz);
            Block head = world.getBlockAt(bx, (int) Math.floor(loc.getY() + 1.4), bz);
            if (!isEffectivelyPassable(torso) || !isEffectivelyPassable(head)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether a flying aircraft moving along {@code velocity} is about to collide
     * directly with a solid wall or building block (horizontal impact, ignoring ground below).
     */
    public static boolean hasAirborneWallCollision(Location loc, Vector velocity) {
        World world = loc.getWorld();
        if (world == null || velocity == null) return false;
        double horizLen = Math.hypot(velocity.getX(), velocity.getZ());
        if (horizLen < 0.05) return false;

        double dirX = velocity.getX() / horizLen;
        double dirZ = velocity.getZ() / horizLen;
        // Probe continuously along the full tick trajectory (handles high jet speeds up to 120+ b/s cleanly)
        double probeMax = Math.max(0.75, Math.min(8.0, horizLen + 0.5));
        for (double dist = 0.7; dist <= probeMax; dist += 0.85) {
            int bx = (int) Math.floor(loc.getX() + dirX * dist);
            int bz = (int) Math.floor(loc.getZ() + dirZ * dist);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) continue;

            // Check mid-body & upper-body height so flying over flat ground, snow, or carpets does NOT trigger false positives
            Block mid = world.getBlockAt(bx, (int) Math.floor(loc.getY() + 0.45), bz);
            Block upper = world.getBlockAt(bx, (int) Math.floor(loc.getY() + 1.15), bz);
            if ((!isEffectivelyPassable(mid) && !mid.isLiquid()) || (!isEffectivelyPassable(upper) && !upper.isLiquid())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether the player's hitbox is currently pressed right against a solid wall/building block.
     */
    public static boolean isTouchingSolidWall(Location loc) {
        World world = loc.getWorld();
        if (world == null) return false;
        double[][] offsets = {{0.55, 0}, {-0.55, 0}, {0, 0.55}, {0, -0.55}};
        for (double[] off : offsets) {
            int bx = (int) Math.floor(loc.getX() + off[0]);
            int bz = (int) Math.floor(loc.getZ() + off[1]);
            Block mid = world.getBlockAt(bx, (int) Math.floor(loc.getY() + 0.5), bz);
            if (!isEffectivelyPassable(mid) && !mid.isLiquid()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Measures vertical height (blocks) above the nearest solid/liquid surface below {@code loc},
     * up to {@code maxSearch}.
     */
    public static double heightAboveGround(Location loc, double maxSearch) {
        World world = loc.getWorld();
        if (world == null) return 0.0;
        int bx = loc.getBlockX();
        int bz = loc.getBlockZ();
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
            return maxSearch;
        }
        int startY = (int) Math.floor(loc.getY());
        int minY = Math.max(world.getMinHeight(), (int) Math.floor(loc.getY() - maxSearch));

        for (int y = startY; y >= minY; y--) {
            Block b = world.getBlockAt(bx, y, bz);
            if (!b.isPassable() || b.isLiquid()) {
                BoundingBox box = b.getBoundingBox();
                double topY = (box.getHeight() > 0 && !b.isLiquid()) ? box.getMaxY() : (y + 1.0);
                return Math.max(0.0, loc.getY() - topY);
            }
        }
        return maxSearch;
    }

    public record ApproachTerrainScan(
            double maxObstacleY,
            boolean clearLowApproach
    ) {}

    /**
     * Scans terrain along the straight approach corridor ahead of the aircraft (only inspecting
     * already-loaded chunks so it never stalls the server) to find the highest mountain, hill,
     * or tree top in the flight path for safe slow lowering.
     */
    public static ApproachTerrainScan scanForwardApproachTerrain(Location loc, float headingYaw,
                                                                 double scanDistanceBlocks,
                                                                 double runwayElevationY) {
        World world = loc.getWorld();
        if (world == null) {
            return new ApproachTerrainScan(runwayElevationY, true);
        }

        Vector fwd = FlightMath.horizontalDirectionFromYaw(headingYaw);
        Vector right = FlightMath.horizontalDirectionFromYaw(headingYaw + 90f);

        double maxY = runwayElevationY;
        int steps = Math.max(1, (int) Math.ceil(scanDistanceBlocks / 8.0));

        for (int s = 1; s <= steps; s++) {
            double dist = Math.min(scanDistanceBlocks, s * 8.0);
            for (int lat : new int[]{-6, 0, 6}) {
                int bx = (int) Math.floor(loc.getX() + fwd.getX() * dist + right.getX() * lat);
                int bz = (int) Math.floor(loc.getZ() + fwd.getZ() * dist + right.getZ() * lat);
                if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
                    continue;
                }
                int topY = world.getHighestBlockYAt(bx, bz) + 1;
                if (topY > maxY) {
                    maxY = topY;
                }
            }
        }

        boolean clear = (maxY <= runwayElevationY + 12.0);
        return new ApproachTerrainScan(maxY, clear);
    }

    public enum GpwsHazardType {
        NONE,
        TERRAIN,
        WATER,
        LAVA
    }

    public record GpwsThreat(
            GpwsHazardType hazard,
            double distanceBlocks,
            boolean aheadCollision
    ) {
        public static final GpwsThreat CLEAR = new GpwsThreat(GpwsHazardType.NONE, Double.MAX_VALUE, false);
        public boolean isDanger() { return hazard != GpwsHazardType.NONE; }
    }

    /**
     * Evaluates GPWS "TERRAIN! PULL UP!" proximity threats against solid blocks, water, and lava:
     * <ol>
     *   <li>3D forward flight-path lookahead (catches mountains, buildings, walls, ground dives, water/lava dives).</li>
     *   <li>Direct low-altitude proximity above solid blocks, water, or lava.</li>
     * </ol>
     *
     * @param loc              Player's current location
     * @param velocityBpt      Current 3D velocity (blocks/tick)
     * @param lookDirection    Player's look vector (fallback when velocity is tiny)
     * @param lookaheadSec     Seconds ahead along 3D flight path to scan
     * @param lowAltBlocks     Vertical clearance threshold over solid ground/water
     * @param lavaExtraBlocks  Additional vertical clearance threshold over lava
     * @param inGentleLanding  If true (controlled approach/autoland flare), suppresses normal ground
     *                         proximity warnings while STILL alerting for water, lava, or direct wall collision!
     */
    public static GpwsThreat checkGpwsThreat(
            Location loc,
            Vector velocityBpt,
            Vector lookDirection,
            double lookaheadSec,
            double lowAltBlocks,
            double lavaExtraBlocks,
            boolean inGentleLanding
    ) {
        World world = loc.getWorld();
        if (world == null) return GpwsThreat.CLEAR;

        double speedBps = velocityBpt.length() * FlightMath.TICKS_PER_SECOND;
        double descentBps = -velocityBpt.getY() * FlightMath.TICKS_PER_SECOND;

        // 1. 3D Forward Flight-Path Closure Scan
        Vector rayDir = velocityBpt.lengthSquared() > 0.02
                ? velocityBpt.clone().normalize()
                : lookDirection.clone().normalize();
        double maxDist = Math.max(14.0, Math.min(200.0, speedBps * lookaheadSec));

        for (double d = 3.0; d <= maxDist; d += (d < 40.0 ? 3.0 : 5.0)) {
            double px = loc.getX() + rayDir.getX() * d;
            double py = loc.getY() + 0.6 + rayDir.getY() * d;
            double pz = loc.getZ() + rayDir.getZ() * d;
            int bx = (int) Math.floor(px);
            int by = (int) Math.floor(py);
            int bz = (int) Math.floor(pz);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) break;
            if (by < world.getMinHeight() || by >= world.getMaxHeight()) continue;

            for (int dy : new int[]{0, -1}) {
                Block b = world.getBlockAt(bx, by + dy, bz);
                GpwsHazardType h = classifyHazard(b);
                if (h == GpwsHazardType.LAVA || h == GpwsHazardType.WATER) {
                    return new GpwsThreat(h, d, true);
                }
                if (h == GpwsHazardType.TERRAIN) {
                    // When on a safe landing descent direction toward flat ground, suppress normal
                    // ground floor alerts while STILL alerting for direct horizontal wall/building obstacles!
                    if (!inGentleLanding) {
                        return new GpwsThreat(GpwsHazardType.TERRAIN, d, true);
                    }
                    // Even in gentle landing, alert if a tall solid wall/building blocks the horizontal path ahead
                    if (dy == 0 && d <= 28.0 && by >= (int) Math.floor(loc.getY() - 0.5)) {
                        Block aboveWall = world.getBlockAt(bx, by + 1, bz);
                        if (classifyHazard(aboveWall) == GpwsHazardType.TERRAIN) {
                            return new GpwsThreat(GpwsHazardType.TERRAIN, d, true);
                        }
                    }
                }
            }
        }

        // 2. Vertical Low-Altitude Proximity Scan (directly beneath aircraft)
        double maxVertSearch = lowAltBlocks + lavaExtraBlocks;
        int bx = loc.getBlockX();
        int bz = loc.getBlockZ();
        if (!world.isChunkLoaded(bx >> 4, bz >> 4)) {
            return GpwsThreat.CLEAR;
        }
        int startY = (int) Math.floor(loc.getY());
        int minY = Math.max(world.getMinHeight(), (int) Math.floor(loc.getY() - maxVertSearch));

        for (int y = startY; y >= minY; y--) {
            Block b = world.getBlockAt(bx, y, bz);
            GpwsHazardType h = classifyHazard(b);
            if (h == GpwsHazardType.NONE) continue;

            double clearance = Math.max(0.0, loc.getY() - (y + 1.0));
            if (h == GpwsHazardType.LAVA && clearance <= (lowAltBlocks + lavaExtraBlocks)) {
                return new GpwsThreat(GpwsHazardType.LAVA, clearance, false);
            }
            if (h == GpwsHazardType.WATER && clearance <= lowAltBlocks && descentBps > -2.0) {
                return new GpwsThreat(GpwsHazardType.WATER, clearance, false);
            }
            if (h == GpwsHazardType.TERRAIN && !inGentleLanding
                    && clearance <= lowAltBlocks && (descentBps > 3.5 || clearance <= lowAltBlocks * 0.55)) {
                return new GpwsThreat(GpwsHazardType.TERRAIN, clearance, false);
            }
            break; // Found nearest surface below
        }

        return GpwsThreat.CLEAR;
    }

    /**
     * Detects whether the aircraft is descending on a safe landing direction toward valid solid flat ground
     * (shallow pitch, safe descent rate, flat solid ground ahead/below, not water/lava, no wall ahead)
     * so GPWS does not produce false "TERRAIN! PULL UP!" ground alarms during normal landings.
     */
    public static boolean isSafeLandingDescent(
            Location loc,
            Vector velocityBpt,
            float minecraftPitch,
            double maxSafeDescentBps,
            AircraftsConfig config
    ) {
        World world = loc.getWorld();
        if (world == null || velocityBpt == null) return false;

        double aviationPitch = FlightMath.toAviationPitchDeg(minecraftPitch);
        // Must be a shallow landing/flare attitude (not diving steeply nose-down)
        if (aviationPitch < -18.0 || aviationPitch > 14.0) {
            return false;
        }

        double descentBps = Math.max(0.0, -velocityBpt.getY() * FlightMath.TICKS_PER_SECOND);
        if (descentBps > maxSafeDescentBps) {
            return false;
        }

        double horizLen = Math.hypot(velocityBpt.getX(), velocityBpt.getZ());
        if (horizLen < 0.05) return false;
        double dirX = velocityBpt.getX() / horizLen;
        double dirZ = velocityBpt.getZ() / horizLen;

        // Check that ground beneath and along the immediate touchdown corridor ahead is valid solid flat land
        double refGroundY = Double.NaN;
        for (double ahead : new double[]{0.0, 12.0, 24.0}) {
            int bx = (int) Math.floor(loc.getX() + dirX * ahead);
            int bz = (int) Math.floor(loc.getZ() + dirZ * ahead);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) continue;

            // Find highest non-air surface below current altitude
            int startY = Math.min(world.getMaxHeight() - 1, (int) Math.floor(loc.getY()));
            int minY = Math.max(world.getMinHeight(), startY - 40);
            boolean foundSolid = false;
            for (int y = startY; y >= minY; y--) {
                Block b = world.getBlockAt(bx, y, bz);
                if (b.isPassable() && !b.isLiquid()) continue;
                if (b.isLiquid() || config.isInvalidRunwayBlock(b.getType())) {
                    return false; // Water, lava, or rough/invalid landing surface!
                }
                double surfaceY = y + 1.0;
                if (Double.isNaN(refGroundY)) {
                    refGroundY = surfaceY;
                } else if (Math.abs(surfaceY - refGroundY) > 1.5) {
                    return false; // Steep terrain / cliff / uneven ground ahead!
                }
                foundSolid = true;
                break;
            }
            if (!foundSolid) {
                return false;
            }
        }
        return !Double.isNaN(refGroundY);
    }

    private static GpwsHazardType classifyHazard(Block block) {
        Material type = block.getType();
        if (type == Material.LAVA) {
            return GpwsHazardType.LAVA;
        }
        if (type == Material.WATER || type == Material.BUBBLE_COLUMN) {
            return GpwsHazardType.WATER;
        }
        if (!isEffectivelyPassable(block) && !block.isLiquid()) {
            return GpwsHazardType.TERRAIN;
        }
        return GpwsHazardType.NONE;
    }
}
