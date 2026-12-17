package dev.aircrafts.hud;

import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.model.Boeing787Aircraft;
import dev.aircrafts.runway.SavedRunway;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

/**
 * Renders 3D holographic navigation rings (sky circles) along the recommended Boeing 787 route
 * (en-route Y=500 cruise, Top-of-Descent, 1400m Straight-In ILS Final Approach glide slope,
 * or post-landing taxi), oriented perpendicular to the 3D flight path and pinned to world stations
 * so the pilot can fly cleanly through each circle.
 */
public final class RouteNavigationRenderer {

    private static final double STRAIGHT_IN_FAF_DISTANCE = 1400.0;
    private static final double STRAIGHT_IN_FAF_HEIGHT = 240.0;

    public enum RingStyle {
        NEXT_GATE(Color.fromRGB(34, 255, 136), 2.8f),
        EN_ROUTE(Color.fromRGB(56, 189, 248), 2.3f),
        ILS_APPROACH(Color.fromRGB(250, 204, 21), 2.6f),
        TAXI_GATE(Color.fromRGB(251, 146, 60), 1.9f);

        private final Color color;
        private final float particleSize;

        RingStyle(Color color, float particleSize) {
            this.color = color;
            this.particleSize = particleSize;
        }

        public Color color() { return color; }
        public float particleSize() { return particleSize; }
    }

    public record RouteRing(Vector center, Vector tangent, double radius, RingStyle style) {}

    private RouteNavigationRenderer() {}

    /**
     * Generates {@code segments} 3D points forming a circle of {@code radius} around {@code center}
     * in the plane perpendicular to {@code tangent}.
     */
    public static List<Vector> computeCirclePoints(Vector center, Vector tangent, double radius, int segments) {
        int count = Math.max(8, segments);
        Vector t = (tangent != null && tangent.lengthSquared() > 1e-8)
                ? tangent.clone().normalize()
                : new Vector(0, 0, 1);

        // Pick a reference up vector not parallel to tangent
        Vector refUp = Math.abs(t.getY()) > 0.92 ? new Vector(1, 0, 0) : new Vector(0, 1, 0);
        Vector right = t.clone().crossProduct(refUp).normalize();
        Vector up = right.clone().crossProduct(t).normalize();

        List<Vector> pts = new ArrayList<>(count);
        double step = (Math.PI * 2.0) / count;
        for (int i = 0; i < count; i++) {
            double ang = i * step;
            double c = Math.cos(ang) * radius;
            double s = Math.sin(ang) * radius;
            pts.add(new Vector(
                    center.getX() + right.getX() * c + up.getX() * s,
                    center.getY() + right.getY() * c + up.getY() * s,
                    center.getZ() + right.getZ() * c + up.getZ() * s
            ));
        }
        return pts;
    }

    /**
     * Computes up to {@code maxRings} world-snapped 3D navigation circles ahead of the aircraft
     * along its recommended flight path (cruise, descent, straight-in ILS final, or taxi).
     */
    public static List<RouteRing> computeRecommendedRings(
            double curX, double curY, double curZ,
            FlightPhase phase,
            boolean hasAutopilotTarget,
            double targetX, double targetY, double targetZ,
            boolean autolandFinalActive,
            SavedRunway destRwy,
            boolean destRwyReverse,
            boolean taxiTargetSet,
            double taxiX, double taxiY, double taxiZ,
            double cruiseAltitudeY,
            double descentStartDistance,
            double arrivalRadius,
            double ringSpacingBlocks,
            double skyRingRadius,
            int maxRings
    ) {
        List<RouteRing> rings = new ArrayList<>();

        // 1. Post-landing ground taxi guidance circles
        if (phase == FlightPhase.TAXIING && taxiTargetSet) {
            double dx = taxiX - curX;
            double dz = taxiZ - curZ;
            double dist = Math.hypot(dx, dz);
            if (dist < 10.0) return rings;
            Vector dir = new Vector(dx / dist, 0.0, dz / dist);
            double spacing = 35.0;
            double firstStation = Math.floor((dist - 10.0) / spacing) * spacing;
            for (int i = 0; i < maxRings && firstStation >= 0.0; i++) {
                double rem = firstStation;
                double along = dist - rem;
                if (along >= 12.0 && along <= 260.0) {
                    Vector center = new Vector(curX + dir.getX() * along, taxiY + 2.8, curZ + dir.getZ() * along);
                    rings.add(new RouteRing(center, dir, 4.0, i == 0 ? RingStyle.NEXT_GATE : RingStyle.TAXI_GATE));
                }
                firstStation -= spacing;
            }
            return rings;
        }

        if (!hasAutopilotTarget) {
            return rings;
        }

        // 2. Saved Landing Runway: Straight-In ILS Glide Slope Circles (or En-Route -> 1400m FAF)
        if (destRwy != null && destRwy.isComplete()) {
            double entryX = destRwy.getEntryX(destRwyReverse);
            double entryY = destRwy.getEntryY(destRwyReverse);
            double entryZ = destRwy.getEntryZ(destRwyReverse);
            float rwyYaw = destRwy.getHeadingYaw(destRwyReverse);
            Vector rwyFwd = FlightMath.horizontalDirectionFromYaw(rwyYaw);

            double along = FlightMath.alongTrackDistance(entryX, entryZ, rwyYaw, curX, curZ);
            double lateral = FlightMath.lateralCenterlineDrift(entryX, entryZ, rwyYaw, curX, curZ);
            boolean onFinalCorridor = autolandFinalActive
                    || (along >= -1550.0 && along <= 20.0 && lateral <= 260.0);

            if (onFinalCorridor) {
                double spacing = Math.max(60.0, ringSpacingBlocks);
                // World-pinned stations measured backward from touchdown (along = 30 down to -1400)
                double startDistToTouchdown = Math.max(0.0, 30.0 - along);
                double station = Math.floor((startDistToTouchdown - 25.0) / spacing) * spacing;
                // Tangent tilts gently downward along the ~9.4° ILS glide slope
                Vector ilsTangent = new Vector(rwyFwd.getX(), -0.165, rwyFwd.getZ()).normalize();

                int added = 0;
                while (added < maxRings && station >= 0.0) {
                    double stationAlong = 30.0 - station;
                    double aheadDist = stationAlong - along;
                    if (aheadDist >= 25.0 && aheadDist <= 450.0) {
                        double rx = entryX + rwyFwd.getX() * stationAlong;
                        double rz = entryZ + rwyFwd.getZ() * stationAlong;
                        double ry = FlightMath.computeIlsGlideSlopeY(entryY, station) + 2.5;
                        RingStyle style = (added == 0) ? RingStyle.NEXT_GATE : RingStyle.ILS_APPROACH;
                        rings.add(new RouteRing(new Vector(rx, ry, rz), ilsTangent, skyRingRadius, style));
                        added++;
                    }
                    station -= spacing;
                }
                return rings;
            }

            // En route toward the 1400m Straight-In Final Approach Fix (FAF)
            Vector faf = FlightMath.computeApproachFix(entryX, entryY, entryZ, rwyYaw,
                    STRAIGHT_IN_FAF_DISTANCE, STRAIGHT_IN_FAF_HEIGHT);
            addWaypointRings(rings, curX, curY, curZ,
                    faf.getX(), faf.getY(), faf.getZ(),
                    cruiseAltitudeY, descentStartDistance, Math.max(40.0, arrivalRadius),
                    ringSpacingBlocks, skyRingRadius, maxRings);
            return rings;
        }

        // 3. Standard XYZ Waypoint Route Circles (with Y=500 Cruise + Smooth Top-of-Descent)
        addWaypointRings(rings, curX, curY, curZ,
                targetX, targetY, targetZ,
                cruiseAltitudeY, descentStartDistance, arrivalRadius,
                ringSpacingBlocks, skyRingRadius, maxRings);
        return rings;
    }

    private static void addWaypointRings(
            List<RouteRing> out,
            double curX, double curY, double curZ,
            double destX, double destY, double destZ,
            double cruiseAltitudeY, double descentStartDistance, double arrivalRadius,
            double spacing, double radius, int maxRings
    ) {
        double dx = destX - curX;
        double dz = destZ - curZ;
        double totalDist = Math.hypot(dx, dz);
        if (totalDist <= arrivalRadius) {
            return;
        }
        double dirX = dx / totalDist;
        double dirZ = dz / totalDist;
        double safeSpacing = Math.max(40.0, spacing);

        // Snap ring stations to world-fixed distances from destination so you fly THROUGH them!
        double stationRem = Math.floor((totalDist - 30.0) / safeSpacing) * safeSpacing;
        int added = 0;
        while (added < maxRings && stationRem >= arrivalRadius * 0.5) {
            double ahead = totalDist - stationRem;
            if (ahead >= 28.0 && ahead <= 480.0) {
                double rx = curX + dirX * ahead;
                double rz = curZ + dirZ * ahead;

                // Blend smoothly from current altitude toward the recommended cruise/descent altitude
                double profileY = FlightMath.computeAutopilotTargetAltitude(
                        stationRem, destY, cruiseAltitudeY, descentStartDistance, arrivalRadius);
                double climbBlend = Math.min(1.0, ahead / 260.0);
                double ry = curY + (profileY - curY) * Math.max(0.35, climbBlend);

                double nextRem = Math.max(arrivalRadius, stationRem - 40.0);
                double nextProfileY = FlightMath.computeAutopilotTargetAltitude(
                        nextRem, destY, cruiseAltitudeY, descentStartDistance, arrivalRadius);
                double dySlope = (nextProfileY - profileY) / 40.0;
                Vector tangent = new Vector(dirX, Math.max(-0.35, Math.min(0.35, dySlope)), dirZ).normalize();

                RingStyle style = (added == 0) ? RingStyle.NEXT_GATE : RingStyle.EN_ROUTE;
                out.add(new RouteRing(new Vector(rx, ry, rz), tangent, radius, style));
                added++;
            }
            stationRem -= safeSpacing;
        }
    }

    /**
     * Renders the 3D navigation route circles for the pilot and passengers of {@code ac}
     * using forced long-range dust particles (zero server entity overhead).
     */
    public static void renderForAircraft(Boeing787Aircraft ac, SavedRunway destRwy, AircraftsConfig config) {
        if (!config.isRouteRingsEnabled() || !ac.isRouteRingsEnabled()) return;
        List<Player> viewers = ac.getAllOccupants();
        if (viewers.isEmpty()) return;

        List<RouteRing> rings = computeRecommendedRings(
                ac.getX(), ac.getY() + config.getPivotHeightBlocks(), ac.getZ(),
                ac.getPhase(),
                ac.isAutopilotTargetSet(),
                ac.getAutopilotTargetX(), ac.getAutopilotTargetY(), ac.getAutopilotTargetZ(),
                ac.isAutolandFinalActive(),
                destRwy, ac.isDestinationRunwayReverse(),
                ac.isTaxiTargetSet(),
                ac.getTaxiTargetX(), ac.getTaxiTargetY(), ac.getTaxiTargetZ(),
                config.getAutopilotCruiseAltitudeY(),
                config.getAutopilotDescentStartDistance(),
                config.getAutopilotArrivalRadius(),
                config.getRouteRingSpacingBlocks(),
                config.getRouteRingRadiusBlocks(),
                config.getRouteRingMaxVisible()
        );
        if (rings.isEmpty()) return;

        int segments = config.getRouteRingSegments();
        for (RouteRing ring : rings) {
            Particle.DustOptions dust = new Particle.DustOptions(ring.style().color(), ring.style().particleSize());
            List<Vector> pts = computeCirclePoints(ring.center(), ring.tangent(), ring.radius(), segments);
            for (Player viewer : viewers) {
                if (!viewer.isOnline() || !viewer.getWorld().equals(ac.getWorld())) continue;
                for (Vector pt : pts) {
                    viewer.spawnParticle(Particle.DUST, pt.getX(), pt.getY(), pt.getZ(),
                            1, 0.0, 0.0, 0.0, 0.0, dust, true);
                }
            }
        }
    }
}
