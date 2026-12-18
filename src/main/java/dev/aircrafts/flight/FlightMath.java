package dev.aircrafts.flight;

import org.bukkit.util.Vector;

/**
 * Pure physics, geometry, and aviation telemetry math for Aircrafts.
 * All methods are deterministic and free of Bukkit server runtime dependencies.
 */
public final class FlightMath {

    public static final double TICKS_PER_SECOND = 20.0;
    public static final double TICK_DT = 1.0 / TICKS_PER_SECOND;
    public static final double BPS_TO_KNOTS = 1.94384449;
    public static final double BPS_TO_KMH = 3.6;

    private FlightMath() {}

    /**
     * Shortest signed angular delta in degrees from {@code fromYaw} to {@code toYaw},
     * normalized into {@code [-180, 180]}.
     */
    public static double normalizeAngleDelta(float fromYaw, float toYaw) {
        double diff = (toYaw - fromYaw) % 360.0;
        if (diff > 180.0) {
            diff -= 360.0;
        } else if (diff < -180.0) {
            diff += 360.0;
        }
        return diff;
    }

    /**
     * Returns true if {@code currentYaw} stays within {@code maxDeviationDeg} of {@code runwayYaw}.
     */
    public static boolean isHeadingAligned(float runwayYaw, float currentYaw, double maxDeviationDeg) {
        return Math.abs(normalizeAngleDelta(runwayYaw, currentYaw)) <= maxDeviationDeg;
    }

    /**
     * Computes Minecraft's horizontal unit direction vector from a yaw angle in degrees.
     * In Minecraft: yaw 0 = +Z (South), 90 = -X (West), 180 = -Z (North), 270 = +X (East).
     */
    public static Vector horizontalDirectionFromYaw(float yawDeg) {
        double rad = Math.toRadians(yawDeg);
        return new Vector(-Math.sin(rad), 0.0, Math.cos(rad));
    }

    /**
     * Computes Minecraft yaw angle (degrees) from a horizontal vector (x, z).
     */
    public static float yawFromHorizontal(double x, double z) {
        if (Math.abs(x) < 1e-9 && Math.abs(z) < 1e-9) {
            return 0.0f;
        }
        return (float) Math.toDegrees(Math.atan2(-x, z));
    }

    /**
     * Signed distance along the runway forward axis from the start point.
     */
    public static double alongTrackDistance(double startX, double startZ, float runwayYaw,
                                            double currentX, double currentZ) {
        Vector dir = horizontalDirectionFromYaw(runwayYaw);
        double dx = currentX - startX;
        double dz = currentZ - startZ;
        return dx * dir.getX() + dz * dir.getZ();
    }

    /**
     * Signed perpendicular distance (blocks) from the runway centerline.
     * Positive = to the right of heading; negative = to the left.
     */
    public static double signedLateralDrift(double startX, double startZ, float runwayYaw,
                                            double currentX, double currentZ) {
        Vector dir = horizontalDirectionFromYaw(runwayYaw);
        // Right-hand perpendicular vector on XZ plane: (-dirZ, dirX)
        double dx = currentX - startX;
        double dz = currentZ - startZ;
        return dx * (-dir.getZ()) + dz * dir.getX();
    }

    /**
     * Absolute perpendicular distance (blocks) from the runway centerline.
     */
    public static double lateralCenterlineDrift(double startX, double startZ, float runwayYaw,
                                                double currentX, double currentZ) {
        return Math.abs(signedLateralDrift(startX, startZ, runwayYaw, currentX, currentZ));
    }

    /**
     * Computes a gentle corrective yaw to keep the aircraft dead-center on a runway
     * during Autopilot-assisted takeoff roll and landing rollout.
     */
    public static float computeCenterlineSteerYaw(double startX, double startZ, float runwayYaw,
                                                  double currentX, double currentZ) {
        double signedDrift = signedLateralDrift(startX, startZ, runwayYaw, currentX, currentZ);
        // Positive drift = right of centerline; turning left in MC decreases yaw (since yaw 0=+Z, 90=-X=right)
        // Verify: yaw 0 (+Z), right = (-1, 0) = -X. If x = -2 (right, signedDrift = +2), we want +X (yaw = -delta).
        double correction = Math.max(-12.0, Math.min(12.0, -signedDrift * 1.8));
        return wrapDegrees(runwayYaw + (float) correction);
    }

    /**
     * Returns true if current elevation stays within the flat runway tolerance.
     */
    public static boolean isFlatElevation(double runwayY, double currentY, double toleranceY) {
        return Math.abs(currentY - runwayY) <= toleranceY;
    }

    /**
     * Updates takeoff ground roll speed (blocks/sec).
     * Accelerates smoothly while rolling straight forward, or bleeds speed when coasting/braking.
     */
    public static double updateTakeoffSpeed(double currentSpeedBps, boolean accelerating, boolean braking,
                                            double accelBps2, double coastDecelBps2,
                                            double maxSpeedBps, double dtSeconds) {
        double next = currentSpeedBps;
        if (braking) {
            next -= (coastDecelBps2 * 2.2) * dtSeconds;
        } else if (accelerating) {
            // Realistic aircraft acceleration curve: brisk low-end thrust, slightly tapering near VR
            double ratio = Math.min(1.0, Math.max(0.0, currentSpeedBps / Math.max(1.0, maxSpeedBps)));
            double effectiveAccel = accelBps2 * (1.15 - 0.30 * ratio);
            next += effectiveAccel * dtSeconds;
        } else {
            next -= coastDecelBps2 * dtSeconds;
        }
        return Math.max(0.0, Math.min(maxSpeedBps * 1.15, next));
    }

    /**
     * Computes the exact takeoff acceleration (blocks/sec^2) needed so an aircraft rolling from
     * {@code initialSpeedBps} reaches {@code liftoffSpeedBps} right at {@code minRunwayDistance} blocks,
     * accounting for the realistic thrust taper curve in {@link #updateTakeoffSpeed}.
     */
    public static double computeTakeoffAccelerationForDistance(
            double initialSpeedBps, double liftoffSpeedBps, double minRunwayDistance) {
        double v0 = Math.max(0.0, initialSpeedBps);
        double vR = Math.max(v0 + 1.0, liftoffSpeedBps);
        double dist = Math.max(20.0, minRunwayDistance);
        // Weighted average of (1.15 - 0.30 * ratio) across velocity^2 is ~0.95
        double baseAccel = ((vR * vR) - (v0 * v0)) / (2.0 * dist);
        return Math.max(0.05, baseAccel / 0.95);
    }

    /**
     * Checks whether the aircraft has reached both liftoff speed (VR) and minimum straight runway length.
     */
    public static boolean isTakeoffReady(double currentSpeedBps, double liftoffSpeedBps,
                                         double distanceTraveled, double minRunwayDistance) {
        return currentSpeedBps >= liftoffSpeedBps && distanceTraveled >= minRunwayDistance;
    }

    /**
     * Computes wheel-brake deceleration (blocks/sec^2) tuned so decelerating from
     * touchdown speed down to {@code stopSpeedBps} requires {@code targetRolloutDistance} blocks
     * (and even more if touching down faster than {@code referenceTouchdownSpeedBps}).
     */
    public static double computeLandingBrakeDecel(double touchdownSpeedBps,
                                                  double referenceTouchdownSpeedBps,
                                                  double stopSpeedBps,
                                                  double targetRolloutDistance) {
        double effectiveStart = Math.min(Math.max(touchdownSpeedBps, stopSpeedBps + 1.0),
                Math.max(referenceTouchdownSpeedBps, stopSpeedBps + 1.0));
        double numerator = (effectiveStart * effectiveStart) - (stopSpeedBps * stopSpeedBps);
        double dist = Math.max(10.0, targetRolloutDistance);
        return Math.max(0.02, numerator / (2.0 * dist));
    }

    /**
     * Updates landing rollout ground speed (blocks/sec) with rolling friction or wheel braking.
     */
    public static double updateLandingRollSpeed(double currentSpeedBps, boolean braking,
                                                double coastDecelBps2, double brakeDecelBps2,
                                                double dtSeconds) {
        double decel = braking ? brakeDecelBps2 : coastDecelBps2;
        return Math.max(0.0, currentSpeedBps - decel * dtSeconds);
    }

    /**
     * Estimates remaining stopping distance (blocks/meters) down to {@code stopSpeedBps}
     * at current speed and deceleration using (v^2 - v_stop^2) / (2a).
     */
    public static double estimateStoppingDistance(double currentSpeedBps, double stopSpeedBps, double decelBps2) {
        if (currentSpeedBps <= stopSpeedBps || decelBps2 <= 0.0) {
            return 0.0;
        }
        return ((currentSpeedBps * currentSpeedBps) - (stopSpeedBps * stopSpeedBps)) / (2.0 * decelBps2);
    }

    /**
     * Estimates stopping distance to 0 b/s using v^2 / (2a).
     */
    public static double estimateStoppingDistance(double currentSpeedBps, double decelBps2) {
        return estimateStoppingDistance(currentSpeedBps, 0.0, decelBps2);
    }

    /**
     * Calculates crash / overrun damage (half-hearts) scaled smoothly by excess speed.
     */
    public static double computeCrashDamage(double impactSpeedBps, double safeThresholdBps, double maxDamage) {
        if (impactSpeedBps <= safeThresholdBps || maxDamage <= 0.0) {
            return 0.0;
        }
        double excess = impactSpeedBps - safeThresholdBps;
        double normalized = Math.min(1.0, excess / Math.max(8.0, safeThresholdBps));
        return Math.max(1.0, normalized * maxDamage);
    }

    /**
     * Converts Minecraft pitch (-90 up, +90 down) to aviation pitch (+90 nose up, -90 nose down).
     */
    public static double toAviationPitchDeg(float minecraftPitch) {
        return -minecraftPitch;
    }

    /**
     * Result of one realistic airborne physics tick.
     */
    public record AirbornePhysicsResult(
            Vector adjustedVelocity,
            boolean stallWarning,
            boolean overspeedWarning
    ) {}

    /**
     * Computes realistic aircraft aerodynamic adjustments for one tick (dt = 1/20s).
     *
     * @param currentVelocity     Player's current velocity (blocks/tick)
     * @param previousVelocity    Velocity from previous tick (for banking/turn inertia)
     * @param lookDirection       Normalized look vector of the player
     * @param minecraftPitch      Player's Minecraft pitch (-90 = up, +90 = down)
     * @param throttlePercent     Current throttle setting [0..100]
     * @param fireworkBoostActive Whether the 255 firework rocket is actively propelling the player
     * @param airbrakeActive      Whether airbrakes / flaps (Sneak or Approach S) are deployed
     * @param approachMode        Whether landing approach mode (/fly land) is active
     * @param stallSpeedBps       Minimum safe airspeed before stall
     * @param highPitchClimbDeg   Upward pitch angle where climb energy bleed intensifies
     * @param cruiseSpeedBps      Cruise target speed at 100% throttle
     * @param overspeedBps        Overspeed warning threshold
     * @param turnInertia         Horizontal inertia blend factor [0..0.75]
     * @param levelLiftAssist     Gentle aerodynamic lift in level cruise
     * @param airbrakeDecelBps2   Airbrake deceleration rate (blocks/sec^2)
     * @param approachTargetBps   Target airspeed during approach mode
     */
    public static AirbornePhysicsResult computeAirbornePhysics(
            Vector currentVelocity,
            Vector previousVelocity,
            Vector lookDirection,
            float minecraftPitch,
            double throttlePercent,
            boolean fireworkBoostActive,
            boolean airbrakeActive,
            boolean approachMode,
            double stallSpeedBps,
            double highPitchClimbDeg,
            double cruiseSpeedBps,
            double overspeedBps,
            double turnInertia,
            double levelLiftAssist,
            double airbrakeDecelBps2,
            double approachTargetBps
    ) {
        Vector vel = currentVelocity.clone();
        double speedBpt = vel.length();
        double speedBps = speedBpt * TICKS_PER_SECOND;
        double aviationPitch = toAviationPitchDeg(minecraftPitch);

        // 1. Banking / turn inertia: aircraft momentum resists instantaneous 90-degree snaps
        if (turnInertia > 0.0 && previousVelocity.lengthSquared() > 0.04) {
            double prevHoriz = Math.hypot(previousVelocity.getX(), previousVelocity.getZ());
            double curHoriz = Math.hypot(vel.getX(), vel.getZ());
            if (prevHoriz > 0.15 && curHoriz > 0.15) {
                double blendedX = vel.getX() * (1.0 - turnInertia) + previousVelocity.getX() * turnInertia;
                double blendedZ = vel.getZ() * (1.0 - turnInertia) + previousVelocity.getZ() * turnInertia;
                double blendedLen = Math.hypot(blendedX, blendedZ);
                if (blendedLen > 1e-6) {
                    vel.setX(blendedX * (curHoriz / blendedLen));
                    vel.setZ(blendedZ * (curHoriz / blendedLen));
                }
            }
        }

        // 2. Engine thrust / throttle regulation when not overridden by an active boost rocket
        double throttleFraction = Math.max(0.0, Math.min(1.0, throttlePercent / 100.0));
        if (!fireworkBoostActive) {
            if (throttleFraction > 0.35 && !approachMode) {
                double targetBps = stallSpeedBps + (cruiseSpeedBps - stallSpeedBps) * throttleFraction;
                if (speedBps < targetBps) {
                    double accelBpt = (4.5 * throttleFraction) * TICK_DT / TICKS_PER_SECOND;
                    Vector thrust = lookDirection.clone().normalize().multiply(accelBpt * TICKS_PER_SECOND);
                    vel.add(thrust);
                }
            } else if (approachMode && speedBps > approachTargetBps) {
                // Smooth approach speed stabilization toward safe touchdown speed
                double decelBpt = (airbrakeDecelBps2 * 0.55) * TICK_DT / TICKS_PER_SECOND;
                double newSpeedBpt = Math.max(approachTargetBps / TICKS_PER_SECOND, speedBpt - decelBpt);
                if (speedBpt > 1e-6) {
                    vel.multiply(newSpeedBpt / speedBpt);
                }
            }
        }

        // 3. Airbrakes / flaps deceleration
        speedBpt = vel.length();
        speedBps = speedBpt * TICKS_PER_SECOND;
        if (airbrakeActive && speedBps > stallSpeedBps * 0.85) {
            double brakeBpt = (airbrakeDecelBps2 * TICK_DT) / TICKS_PER_SECOND;
            double newSpeedBpt = Math.max((stallSpeedBps * 0.85) / TICKS_PER_SECOND, speedBpt - brakeBpt);
            if (speedBpt > 1e-6) {
                vel.multiply(newSpeedBpt / speedBpt);
            }
        }

        // 4. Steep climb energy bleed & aerodynamic lift in level flight
        speedBpt = vel.length();
        speedBps = speedBpt * TICKS_PER_SECOND;
        boolean stall = false;
        if (aviationPitch > highPitchClimbDeg) {
            // Climbing too steeply drains airspeed realistically
            double steepFactor = Math.min(1.0, (aviationPitch - highPitchClimbDeg) / 45.0);
            double dragFactor = fireworkBoostActive ? (1.0 - 0.012 * steepFactor) : (1.0 - 0.032 * steepFactor);
            vel.multiply(dragFactor);
            if (speedBps < stallSpeedBps) {
                stall = true;
                // Aerodynamic stall: wing loses lift, nose sinks
                vel.setY(vel.getY() - 0.085);
            }
        } else if (speedBps < stallSpeedBps * 0.85 && aviationPitch > -5.0) {
            stall = true;
            vel.setY(vel.getY() - 0.06);
        } else if (Math.abs(aviationPitch) <= 12.0 && speedBps >= stallSpeedBps * 1.15 && !airbrakeActive) {
            // Healthy airspeed in level flight produces smooth wing lift
            double liftFactor = Math.min(1.0, (speedBps - stallSpeedBps) / Math.max(1.0, cruiseSpeedBps - stallSpeedBps));
            if (vel.getY() < 0.02) {
                vel.setY(vel.getY() + levelLiftAssist * liftFactor);
            }
        }

        // 5. Overspeed check and mild aerodynamic drag cap
        double finalSpeedBps = vel.length() * TICKS_PER_SECOND;
        boolean overspeed = finalSpeedBps > overspeedBps;
        if (finalSpeedBps > overspeedBps * 1.18) {
            vel.multiply((overspeedBps * 1.18) / finalSpeedBps);
        }

        return new AirbornePhysicsResult(vel, stall, overspeed);
    }

    /**
     * Result of one autopilot navigation step toward an (X, Y, Z) waypoint.
     */
    public record AutopilotStepResult(
            Vector velocity,
            float newYaw,
            float newPitch,
            double horizontalDistance,
            double targetAltitudeY,
            boolean descending,
            boolean arrived
    ) {}

    /**
     * Computes the desired altitude for Autopilot: holds mid-flight cruise altitude (~Y=500)
     * while far from destination, then smoothly lowers toward {@code destY} once closer than
     * the Top-of-Descent distance.
     */
    public static double computeAutopilotTargetAltitude(
            double horizontalDistance,
            double destY,
            double cruiseAltitudeY,
            double descentStartDistance,
            double arrivalRadius
    ) {
        double cruiseY = Math.max(cruiseAltitudeY, destY);
        double effectiveDescentDist = Math.max(descentStartDistance, (cruiseY - destY) * 2.5);
        if (horizontalDistance >= effectiveDescentDist) {
            return cruiseY;
        }
        if (horizontalDistance <= arrivalRadius) {
            return destY;
        }
        double ratio = (horizontalDistance - arrivalRadius) / Math.max(1.0, effectiveDescentDist - arrivalRadius);
        return destY + (cruiseY - destY) * Math.max(0.0, Math.min(1.0, ratio));
    }

    /**
     * Computes smooth 3D aircraft autopilot guidance toward {@code (targetX, targetY, targetZ)},
     * cruising at {@code cruiseAltitudeY} (~500) mid-flight and smoothly descending when closer.
     */
    public static AutopilotStepResult computeAutopilotStep(
            double currentX, double currentY, double currentZ,
            float currentYaw, float currentPitch,
            Vector currentVelocity,
            double targetX, double targetY, double targetZ,
            double cruiseSpeedBps,
            double cruiseAltitudeY,
            double descentStartDistance,
            double turnRateDegPerSec,
            double maxClimbPitchDeg,
            double maxDescentPitchDeg,
            double arrivalRadius
    ) {
        double dx = targetX - currentX;
        double dz = targetZ - currentZ;
        double horizDist = Math.hypot(dx, dz);

        if (horizDist <= arrivalRadius) {
            return new AutopilotStepResult(currentVelocity.clone(), currentYaw, currentPitch, horizDist, targetY, true, true);
        }

        double currentProfileY = computeAutopilotTargetAltitude(
                horizDist, targetY, cruiseAltitudeY, descentStartDistance, arrivalRadius);
        double cruiseY = Math.max(cruiseAltitudeY, targetY);
        boolean descending = currentProfileY < cruiseY - 1.0;

        // Look ahead along the glide slope so the aircraft tracks descent with zero altitude lag
        double verticalHorizon = Math.max(50.0, Math.min(horizDist, 200.0));
        double lookaheadDist = Math.max(arrivalRadius, horizDist - verticalHorizon);
        double lookaheadAltitudeY = computeAutopilotTargetAltitude(
                lookaheadDist, targetY, cruiseAltitudeY, descentStartDistance, arrivalRadius);

        double dy = lookaheadAltitudeY - currentY;
        float desiredYaw = yawFromHorizontal(dx, dz);
        double desiredAviationPitch = Math.toDegrees(Math.atan2(dy, verticalHorizon));
        desiredAviationPitch = Math.max(-maxDescentPitchDeg, Math.min(maxClimbPitchDeg, desiredAviationPitch));
        float desiredMcPitch = (float) (-desiredAviationPitch);

        double maxYawStep = turnRateDegPerSec * TICK_DT;
        double yawDelta = normalizeAngleDelta(currentYaw, desiredYaw);
        double appliedYawDelta = Math.max(-maxYawStep, Math.min(maxYawStep, yawDelta));
        float newYaw = wrapDegrees(currentYaw + (float) appliedYawDelta);

        double maxPitchStep = maxYawStep * 0.65;
        double pitchDelta = desiredMcPitch - currentPitch;
        double appliedPitchDelta = Math.max(-maxPitchStep, Math.min(maxPitchStep, pitchDelta));
        float newPitch = (float) Math.max(-60.0, Math.min(60.0, currentPitch + appliedPitchDelta));

        double yawRad = Math.toRadians(newYaw);
        double pitchRad = Math.toRadians(newPitch);
        double cosPitch = Math.cos(pitchRad);
        Vector dir = new Vector(
                -Math.sin(yawRad) * cosPitch,
                -Math.sin(pitchRad),
                Math.cos(yawRad) * cosPitch
        ).normalize();

        double curSpeedBpt = currentVelocity.length();
        double targetSpeedBpt = cruiseSpeedBps / TICKS_PER_SECOND;
        double nextSpeedBpt = curSpeedBpt + (targetSpeedBpt - curSpeedBpt) * 0.12;
        Vector desiredVel = dir.multiply(nextSpeedBpt);

        // Smoothly blend velocity to eliminate sudden snaps
        Vector blended = currentVelocity.clone().multiply(0.35).add(desiredVel.multiply(0.65));
        return new AutopilotStepResult(blended, newYaw, newPitch, horizDist, currentProfileY, descending, false);
    }

    /**
     * Estimates remaining flight time in seconds to a destination.
     * Uses live horizontal speed when moving (>= 3 b/s), otherwise falls back to {@code fallbackSpeedBps}.
     * Returns {@code -1.0} if no positive speed is available.
     */
    public static double estimateEtaSeconds(double distanceBlocks, double currentSpeedBps, double fallbackSpeedBps) {
        if (distanceBlocks <= 1.0) {
            return 0.0;
        }
        double effectiveSpeed = currentSpeedBps >= 3.0 ? currentSpeedBps : fallbackSpeedBps;
        if (effectiveSpeed <= 0.1) {
            return -1.0;
        }
        return distanceBlocks / effectiveSpeed;
    }

    /**
     * Formats an ETA in seconds into a compact aviation clock string ({@code MM:SS} or {@code Hh MMm}).
     */
    public static String formatEta(double etaSeconds) {
        if (etaSeconds < 0.0 || !Double.isFinite(etaSeconds)) {
            return "--:--";
        }
        long totalSec = Math.round(etaSeconds);
        long hours = totalSec / 3600;
        long mins = (totalSec % 3600) / 60;
        long secs = totalSec % 60;
        if (hours > 0) {
            return String.format("%dh %02dm", hours, mins);
        }
        return String.format("%02d:%02d", mins, secs);
    }

    /**
     * Result of one straight-in ILS Final Approach / Autoland guidance tick.
     */
    public record AutolandStepResult(
            Vector velocity,
            float newYaw,
            float newPitch,
            double distanceToThreshold,
            double commandedAltitudeY,
            boolean terrainClearanceHold,
            boolean flaring,
            boolean missedApproach,
            boolean readyForTouchdown
    ) {}

    /**
     * Computes the Long Straight-In Approach Entry Fix (FAF) straight behind a runway threshold
     * so Autopilot lines up dead-straight far out and lowers smoothly without ever spinning.
     */
    public static Vector computeApproachFix(double entryX, double entryY, double entryZ,
                                            float runwayYaw, double leadInDistance, double leadInHeight) {
        Vector fwd = horizontalDirectionFromYaw(runwayYaw);
        return new Vector(
                entryX - fwd.getX() * leadInDistance,
                entryY + leadInHeight,
                entryZ - fwd.getZ() * leadInDistance
        );
    }

    /**
     * Computes the ideal shallow straight-in ILS glide slope altitude at {@code distToTouchdown}
     * blocks before the touchdown zone (~9.4 degree smooth descent: 0.165 blocks drop per block forward).
     */
    public static double computeIlsGlideSlopeY(double entryY, double distToTouchdown) {
        return entryY + 1.0 + Math.max(0.0, distToTouchdown) * 0.165;
    }

    /**
     * Computes a terrain-safe straight-in ILS Final Approach + Flare step with zero-spin forward localizer.
     *
     * <p>Key anti-spin guarantees:
     * <ul>
     *   <li>The localizer aim point is ALWAYS forward along the runway axis (never behind the aircraft).</li>
     *   <li>Descent is shallow (~9.4°), smoothly slowing toward approach speed and flaring softly over the threshold.</li>
     *   <li>Respects {@code maxTerrainAheadY} so the aircraft stays safely above hills/trees until over clear land.</li>
     *   <li>Signals {@code missedApproach} if overshooting past 35% of the runway while still too high, instead of circling.</li>
     * </ul></p>
     */
    public static AutolandStepResult computeAutolandFinalStep(
            double currentX, double currentY, double currentZ,
            float currentYaw, float currentPitch,
            Vector currentVelocity,
            double entryX, double entryY, double entryZ,
            float runwayYaw,
            double runwayLength,
            double approachSpeedBps,
            double turnRateDegPerSec,
            double maxTerrainAheadY
    ) {
        Vector fwd = horizontalDirectionFromYaw(runwayYaw);
        double along = alongTrackDistance(entryX, entryZ, runwayYaw, currentX, currentZ);
        double distToThreshold = Math.max(0.0, -along);
        double distToTouchdown = Math.max(0.0, 35.0 - along);
        double agl = currentY - entryY;

        // Touchdown ready once at/past the entry threshold and smoothly down onto pavement
        if (along >= -6.0 && along <= runwayLength * 0.45 && agl <= 1.25) {
            double touchBpt = approachSpeedBps / TICKS_PER_SECOND;
            Vector touchVel = new Vector(fwd.getX() * touchBpt, -0.09, fwd.getZ() * touchBpt);
            return new AutolandStepResult(touchVel, runwayYaw, 1.5f, 0.0, entryY, false, true, false, true);
        }

        // Anti-spin Missed Approach: if aircraft passed 35% down the runway while still high in the air,
        // perform a straight go-around back to the long approach fix instead of ever spinning over the runway!
        if (along > Math.max(250.0, runwayLength * 0.35) && agl > 14.0) {
            double climbBpt = (approachSpeedBps * 1.15) / TICKS_PER_SECOND;
            Vector climbVel = new Vector(fwd.getX() * climbBpt, 0.22, fwd.getZ() * climbBpt);
            return new AutolandStepResult(climbVel, runwayYaw, -10.0f, 0.0, entryY + 240.0, false, false, true, false);
        }

        // Forward-only Localizer aim point: ALWAYS ahead of the aircraft along the runway centerline!
        // Never aims behind the aircraft, making spinning mathematically impossible.
        double lookaheadAlong = along + 180.0;
        double aimX = entryX + fwd.getX() * lookaheadAlong;
        double aimZ = entryZ + fwd.getZ() * lookaheadAlong;

        float desiredYaw = yawFromHorizontal(aimX - currentX, aimZ - currentZ);
        // Clamp heading correction gently within +/- 28 deg of runwayYaw during final so approach stays straight!
        double relToRunway = normalizeAngleDelta(runwayYaw, desiredYaw);
        relToRunway = Math.max(-28.0, Math.min(28.0, relToRunway));
        float clampedDesiredYaw = wrapDegrees(runwayYaw + (float) relToRunway);

        double maxYawStep = (turnRateDegPerSec * 0.65) * TICK_DT;
        double yawDelta = normalizeAngleDelta(currentYaw, clampedDesiredYaw);
        float newYaw = wrapDegrees(currentYaw + (float) Math.max(-maxYawStep, Math.min(maxYawStep, yawDelta)));

        // Ideal shallow glide slope evaluated slightly ahead for zero-lag tracking
        double lookaheadTouchdownDist = Math.max(0.0, distToTouchdown - 90.0);
        double glideY = computeIlsGlideSlopeY(entryY, lookaheadTouchdownDist);

        // Clear-land terrain safety floor: stay safely above hills/mountains/trees ahead until clear!
        double terrainMargin;
        if (distToThreshold > 260.0) {
            terrainMargin = 24.0;
        } else if (distToThreshold > 70.0) {
            terrainMargin = 8.0 + ((distToThreshold - 70.0) / 190.0) * 16.0;
        } else {
            terrainMargin = 0.0;
        }
        double terrainFloorY = (distToThreshold > 70.0) ? (maxTerrainAheadY + terrainMargin) : entryY;
        boolean terrainHold = terrainFloorY > glideY + 1.5;
        double safeTargetY = Math.max(glideY, terrainFloorY);

        boolean flaring = (!terrainHold) && (distToTouchdown <= 65.0 || agl <= 7.5);
        double desiredVyBpt;
        float desiredMcPitch;

        if (flaring) {
            // Butter-soft flare over the runway threshold (~2.0 b/s vertical sink)
            desiredVyBpt = -2.0 / TICKS_PER_SECOND;
            desiredMcPitch = -1.5f;
        } else {
            double altError = safeTargetY - currentY;
            double desiredAviationPitch = Math.toDegrees(Math.atan2(altError, 140.0));
            // Gentle descent cap (-13 deg max) and gentle climb cap (+12 deg if clearing terrain)
            desiredAviationPitch = Math.max(-13.0, Math.min(12.0, desiredAviationPitch));
            desiredMcPitch = (float) (-desiredAviationPitch);
            desiredVyBpt = Math.sin(Math.toRadians(desiredAviationPitch)) * (approachSpeedBps / TICKS_PER_SECOND);
        }

        double maxPitchStep = maxYawStep * 0.6;
        double pitchDelta = desiredMcPitch - currentPitch;
        float newPitch = (float) Math.max(-25.0, Math.min(25.0, currentPitch + Math.max(-maxPitchStep, Math.min(maxPitchStep, pitchDelta))));

        Vector horizDir = horizontalDirectionFromYaw(newYaw);
        double curSpeedBpt = currentVelocity.length();
        double targetSpeedBpt = approachSpeedBps / TICKS_PER_SECOND;
        double nextSpeedBpt = curSpeedBpt + (targetSpeedBpt - curSpeedBpt) * 0.08;
        double horizSpeedBpt = Math.sqrt(Math.max(0.04, nextSpeedBpt * nextSpeedBpt - desiredVyBpt * desiredVyBpt));

        Vector desiredVel = new Vector(
                horizDir.getX() * horizSpeedBpt,
                desiredVyBpt,
                horizDir.getZ() * horizSpeedBpt
        );
        Vector blended = currentVelocity.clone().multiply(0.35).add(desiredVel.multiply(0.65));

        return new AutolandStepResult(
                blended, newYaw, newPitch, distToThreshold, safeTargetY,
                terrainHold, flaring, false, false
        );
    }

    /**
     * Result of one ground-taxi step toward a destination runway block.
     */
    public record TaxiStepResult(
            Vector horizontalVelocity,
            float steerYaw,
            double speedBps,
            double distanceRemaining,
            boolean arrived
    ) {}

    /**
     * Computes smooth ground taxi guidance straight toward a destination runway marker block,
     * gently slowing down in the final 16 blocks so the aircraft parks cleanly on the block.
     */
    public static TaxiStepResult computeTaxiStep(
            double currentX, double currentZ,
            float currentYaw,
            double targetX, double targetZ,
            double maxTaxiSpeedBps,
            double arrivalToleranceBlocks
    ) {
        double dx = targetX - currentX;
        double dz = targetZ - currentZ;
        double dist = Math.hypot(dx, dz);

        if (dist <= arrivalToleranceBlocks) {
            return new TaxiStepResult(new Vector(0, 0, 0), currentYaw, 0.0, dist, true);
        }

        float desiredYaw = yawFromHorizontal(dx, dz);
        double yawDelta = normalizeAngleDelta(currentYaw, desiredYaw);
        double maxTurnPerTick = 6.0; // smooth ground nose-wheel steering
        float newYaw = wrapDegrees(currentYaw + (float) Math.max(-maxTurnPerTick, Math.min(maxTurnPerTick, yawDelta)));

        // Smooth deceleration ramp during the final 16 blocks before parking
        double speedBps;
        if (dist < 16.0) {
            speedBps = Math.max(2.0, maxTaxiSpeedBps * (dist / 16.0));
        } else {
            speedBps = maxTaxiSpeedBps;
        }

        Vector dir = horizontalDirectionFromYaw(newYaw);
        double bpt = speedBps / TICKS_PER_SECOND;
        return new TaxiStepResult(
                new Vector(dir.getX() * bpt, 0.0, dir.getZ() * bpt),
                newYaw,
                speedBps,
                dist,
                false
        );
    }

    /**
     * Converts Minecraft yaw (0=South, 90=West, 180=North, -90=East) to standard
     * map compass degrees (0=North/Up, 90=East/Right, 180=South/Down, 270=West/Left)
     * for rotating airplane icons on BlueMap.
     */
    public static double minecraftYawToMapCompassDeg(float minecraftYaw) {
        double deg = (minecraftYaw + 180.0) % 360.0;
        if (deg < 0.0) {
            deg += 360.0;
        }
        return deg;
    }

    /**
     * Wraps an angle in degrees into {@code [-180, 180)}.
     */
    public static float wrapDegrees(float deg) {
        float wrapped = deg % 360.0f;
        if (wrapped >= 180.0f) wrapped -= 360.0f;
        if (wrapped < -180.0f) wrapped += 360.0f;
        return wrapped;
    }

    /**
     * Converts speed in blocks/sec to the configured display unit.
     */
    public static double convertSpeed(double bps, String unit) {
        if (unit == null) return bps * BPS_TO_KNOTS;
        return switch (unit.toUpperCase()) {
            case "KMH", "KM/H", "KPH" -> bps * BPS_TO_KMH;
            case "BPS", "M/S", "MPS" -> bps;
            default -> bps * BPS_TO_KNOTS;
        };
    }

    /**
     * Returns the display unit label (KT, KM/H, or B/S).
     */
    public static String unitLabel(String unit) {
        if (unit == null) return "KT";
        return switch (unit.toUpperCase()) {
            case "KMH", "KM/H", "KPH" -> "KM/H";
            case "BPS", "M/S", "MPS" -> "B/S";
            default -> "KT";
        };
    }

    /**
     * Builds a clean ASCII progress bar for cockpit HUDs.
     */
    public static String progressBar(double ratio, int length) {
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        int filled = (int) Math.round(clamped * length);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(i < filled ? '█' : '░');
        }
        return sb.toString();
    }
}
