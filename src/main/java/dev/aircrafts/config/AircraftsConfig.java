package dev.aircrafts.config;

import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Typed configuration model loaded from {@code config.yml} for the Aircrafts plugin.
 */
public final class AircraftsConfig {

    // Aircraft model & control settings
    private final float modelScale;
    private final double pivotHeightBlocks;
    private final int maxPerPlayer;
    private final int idleDespawnMinutes;
    private final double maxBankRollDeg;
    private final double manualYawRateDegPerSec;
    private final double manualPitchRateDegPerSec;
    private final boolean cameraSteerAssist;

    // Takeoff settings
    private final double takeoffInitialSpeedBps;
    private final double takeoffLiftoffSpeedBps;
    private final boolean takeoffAutoScaleAccel;
    private final double takeoffAccelBps2;
    private final double takeoffCoastDecelBps2;
    private final double takeoffMinRunwayDistance;
    private final double takeoffMaxHeadingDevDeg;
    private final double takeoffMaxCenterlineDrift;
    private final double takeoffFlatnessToleranceY;
    private final double takeoffLiftoffClimbPitchDeg;
    private final int takeoffLookaheadScanBlocks;

    // Airborne physics settings
    private final double flightStallSpeedBps;
    private final double flightHighPitchClimbDeg;
    private final double flightCruiseSpeedBps;
    private final double flightMaxSpeedBps;
    private final double flightOverspeedBps;
    private final double flightTurnInertia;
    private final double flightLevelLiftAssist;
    private final double flightThrottleRatePerSec;
    private final double flightAirbrakeDecelBps2;
    private final double flightApproachTargetSpeedBps;

    // Autopilot settings
    private final double autopilotCruiseSpeedBps;
    private final double autopilotCruiseAltitudeY;
    private final double autopilotDescentStartDistance;
    private final double autopilotTurnRateDegPerSec;
    private final double autopilotMaxClimbPitchDeg;
    private final double autopilotMaxDescentPitchDeg;
    private final double autopilotArrivalRadius;
    private final boolean autopilotEngageApproachOnArrival;

    // Onboard fuel tank (up to 25,000) & crash explosion settings
    private final boolean fuelEnabled;
    private final int fuelMaxCapacity;
    private final int fuelDefaultSpawnFuel;
    private final boolean fuelRequireForTakeoff;
    private final double fuelConsumeIntervalSeconds;
    private final double fuelBoostBurnMultiplier;
    private final float fuelCrashExplosionBasePower;
    private final float fuelCrashExplosionPowerPerRocket;
    private final float fuelCrashExplosionMaxPower;
    private final int fuelCrashFirePatches;
    private final boolean fuelCrashExplosionBreakBlocks;
    private final double fuelWallCrashMinSpeedBps;
    private final float fuelWallCrashExplosionPower;

    // GPWS settings
    private final boolean gpwsEnabled;
    private final double gpwsForwardLookaheadSeconds;
    private final double gpwsLowAltitudeBlocks;
    private final double gpwsLavaWarningExtraBlocks;
    private final double gpwsMinAlertSpeedBps;
    private final int gpwsAudioRepeatTicks;

    // ResourcePackManager settings
    private final boolean rpmAutoPush;
    private final String rpmMixerFolder;
    private final String rpmReloadCommand;
    private final int rpmReloadDelayTicks;

    // BlueMap settings
    private final boolean blueMapEnabled;
    private final int blueMapUpdateIntervalTicks;
    private final String blueMapMarkerSetLabel;
    private final boolean blueMapShowFlightPathLine;

    // Landing rollout settings
    private final double landingMinRolloutSpeedBps;
    private final double landingTargetRolloutDistance;
    private final double landingReferenceTouchdownSpeedBps;
    private final double landingCoastDecelMultiplier;
    private final double landingStopSpeedBps;
    private final boolean landingAutoTaxiToRunwayBlock;
    private final double landingTaxiSpeedBps;
    private final double landingMaxHeadingDevDeg;
    private final double landingFlatnessToleranceY;
    private final double landingMaxSafeDescentBps;
    private final double landingOverrunCrashSpeedBps;
    private final double landingMaxCrashDamage;
    private final boolean landingNonLethalCrashes;

    // Effects, HUD & 3D Route Navigation Circles
    private final boolean hudEnabled;
    private final boolean soundsEnabled;
    private final boolean particlesEnabled;
    private final String speedUnit;
    private final boolean routeRingsEnabled;
    private final double routeRingSpacingBlocks;
    private final double routeRingRadiusBlocks;
    private final int routeRingMaxVisible;
    private final int routeRingSegments;

    private final Set<Material> invalidRunwayBlocks;

    public AircraftsConfig(FileConfiguration cfg, Logger logger) {
        this.modelScale = (float) Math.max(1.0, Math.min(16.0, cfg.getDouble("aircraft.model-scale", 6.0)));
        this.pivotHeightBlocks = Math.max(0.5, cfg.getDouble("aircraft.pivot-height-blocks", 3.0));
        this.maxPerPlayer = Math.max(1, cfg.getInt("aircraft.max-per-player", 3));
        this.idleDespawnMinutes = Math.max(0, cfg.getInt("aircraft.idle-despawn-minutes", 0));
        this.maxBankRollDeg = Math.max(5.0, Math.min(60.0, cfg.getDouble("aircraft.max-bank-roll-deg", 28.0)));
        this.manualYawRateDegPerSec = Math.max(10.0, cfg.getDouble("aircraft.manual-yaw-rate-deg-per-sec", 48.0));
        this.manualPitchRateDegPerSec = Math.max(10.0, cfg.getDouble("aircraft.manual-pitch-rate-deg-per-sec", 32.0));
        this.cameraSteerAssist = cfg.getBoolean("aircraft.camera-steer-assist", false);

        this.takeoffInitialSpeedBps = Math.max(1.0, cfg.getDouble("takeoff.initial-speed-bps", 5.0));
        this.takeoffLiftoffSpeedBps = Math.max(10.0, cfg.getDouble("takeoff.liftoff-speed-bps", 52.0));
        this.takeoffAutoScaleAccel = cfg.getBoolean("takeoff.auto-scale-acceleration", true);
        this.takeoffAccelBps2 = Math.max(0.05, cfg.getDouble("takeoff.acceleration-bps2", 0.92));
        this.takeoffCoastDecelBps2 = Math.max(0.5, cfg.getDouble("takeoff.coast-deceleration-bps2", 4.5));
        this.takeoffMinRunwayDistance = Math.max(20.0, cfg.getDouble("takeoff.min-runway-distance", 1500.0));
        this.takeoffMaxHeadingDevDeg = Math.max(5.0, cfg.getDouble("takeoff.max-heading-deviation-deg", 18.0));
        this.takeoffMaxCenterlineDrift = Math.max(3.0, cfg.getDouble("takeoff.max-centerline-drift", 18.0));
        this.takeoffFlatnessToleranceY = Math.max(0.2, cfg.getDouble("takeoff.flatness-tolerance-y", 0.75));
        this.takeoffLiftoffClimbPitchDeg = Math.max(4.0, Math.min(28.0, cfg.getDouble("takeoff.liftoff-climb-pitch-deg", 14.0)));
        this.takeoffLookaheadScanBlocks = Math.max(5, Math.min(80, cfg.getInt("takeoff.lookahead-scan-blocks", 24)));

        this.flightStallSpeedBps = Math.max(4.0, cfg.getDouble("flight.stall-speed-bps", 14.0));
        this.flightHighPitchClimbDeg = Math.max(15.0, cfg.getDouble("flight.high-pitch-climb-deg", 30.0));
        this.flightCruiseSpeedBps = Math.max(15.0, cfg.getDouble("flight.cruise-speed-bps", 85.0));
        this.flightMaxSpeedBps = Math.max(this.flightCruiseSpeedBps, cfg.getDouble("flight.max-speed-bps", 110.0));
        this.flightOverspeedBps = Math.max(this.flightMaxSpeedBps, cfg.getDouble("flight.overspeed-bps", 120.0));
        this.flightTurnInertia = Math.max(0.0, Math.min(0.75, cfg.getDouble("flight.turn-inertia", 0.24)));
        this.flightLevelLiftAssist = Math.max(0.0, Math.min(0.15, cfg.getDouble("flight.level-lift-assist", 0.032)));
        this.flightThrottleRatePerSec = Math.max(5.0, cfg.getDouble("flight.throttle-rate-per-second", 55.0));
        this.flightAirbrakeDecelBps2 = Math.max(1.0, cfg.getDouble("flight.airbrake-deceleration-bps2", 14.0));
        this.flightApproachTargetSpeedBps = Math.max(12.0, cfg.getDouble("flight.approach-target-speed-bps", 32.0));

        this.autopilotCruiseSpeedBps = Math.max(12.0, cfg.getDouble("autopilot.cruise-speed-bps", 90.0));
        this.autopilotCruiseAltitudeY = Math.max(80.0, cfg.getDouble("autopilot.cruise-altitude-y", 500.0));
        this.autopilotDescentStartDistance = Math.max(200.0, cfg.getDouble("autopilot.descent-start-distance", 1600.0));
        this.autopilotTurnRateDegPerSec = Math.max(15.0, cfg.getDouble("autopilot.turn-rate-deg-per-sec", 65.0));
        this.autopilotMaxClimbPitchDeg = Math.max(5.0, Math.min(45.0, cfg.getDouble("autopilot.max-climb-pitch-deg", 22.0)));
        this.autopilotMaxDescentPitchDeg = Math.max(5.0, Math.min(45.0, cfg.getDouble("autopilot.max-descent-pitch-deg", 18.0)));
        this.autopilotArrivalRadius = Math.max(8.0, cfg.getDouble("autopilot.arrival-radius", 36.0));
        this.autopilotEngageApproachOnArrival = cfg.getBoolean("autopilot.engage-approach-on-arrival", true);

        this.fuelEnabled = cfg.getBoolean("fuel.enabled", true);
        this.fuelMaxCapacity = Math.max(100, cfg.getInt("fuel.max-capacity", 25000));
        this.fuelDefaultSpawnFuel = Math.max(0, Math.min(this.fuelMaxCapacity, cfg.getInt("fuel.default-spawn-fuel", 500)));
        this.fuelRequireForTakeoff = cfg.getBoolean("fuel.require-fuel-for-takeoff", true);
        this.fuelConsumeIntervalSeconds = Math.max(0.5, cfg.getDouble("fuel.consume-interval-seconds", 6.0));
        this.fuelBoostBurnMultiplier = Math.max(0.2, cfg.getDouble("fuel.boost-burn-multiplier", 1.40));
        this.fuelCrashExplosionBasePower = (float) Math.max(0.0, cfg.getDouble("fuel.crash-explosion-base-power", 3.0));
        this.fuelCrashExplosionPowerPerRocket = (float) Math.max(0.0, cfg.getDouble("fuel.crash-explosion-power-per-rocket", 0.04));
        this.fuelCrashExplosionMaxPower = (float) Math.max(this.fuelCrashExplosionBasePower,
                cfg.getDouble("fuel.crash-explosion-max-power", 7.5));
        this.fuelCrashFirePatches = Math.max(0, Math.min(40, cfg.getInt("fuel.crash-fire-patches", 16)));
        this.fuelCrashExplosionBreakBlocks = cfg.getBoolean("fuel.crash-explosion-break-blocks", true);
        this.fuelWallCrashMinSpeedBps = Math.max(4.0, cfg.getDouble("fuel.wall-crash-min-speed-bps", 14.0));
        this.fuelWallCrashExplosionPower = (float) Math.max(0.5, cfg.getDouble("fuel.wall-crash-explosion-power", 3.0));

        this.gpwsEnabled = cfg.getBoolean("gpws.enabled", true);
        this.gpwsForwardLookaheadSeconds = Math.max(0.5, Math.min(6.0, cfg.getDouble("gpws.forward-lookahead-seconds", 2.4)));
        this.gpwsLowAltitudeBlocks = Math.max(4.0, Math.min(60.0, cfg.getDouble("gpws.low-altitude-blocks", 16.0)));
        this.gpwsLavaWarningExtraBlocks = Math.max(0.0, Math.min(30.0, cfg.getDouble("gpws.lava-warning-extra-blocks", 8.0)));
        this.gpwsMinAlertSpeedBps = Math.max(4.0, cfg.getDouble("gpws.min-alert-speed-bps", 11.0));
        this.gpwsAudioRepeatTicks = Math.max(40, cfg.getInt("gpws.audio-repeat-ticks", 158));

        this.rpmAutoPush = cfg.getBoolean("resourcepack.auto-push-rpm", true);
        this.rpmMixerFolder = cfg.getString("resourcepack.rpm-mixer-folder", "auto");
        this.rpmReloadCommand = cfg.getString("resourcepack.rpm-reload-command", "rspm reload");
        this.rpmReloadDelayTicks = Math.max(10, cfg.getInt("resourcepack.rpm-reload-delay-ticks", 60));

        this.blueMapEnabled = cfg.getBoolean("bluemap.enabled", true);
        this.blueMapUpdateIntervalTicks = Math.max(2, cfg.getInt("bluemap.update-interval-ticks", 4));
        this.blueMapMarkerSetLabel = cfg.getString("bluemap.marker-set-label", "Boeing 787 Flights (Aircrafts)");
        this.blueMapShowFlightPathLine = cfg.getBoolean("bluemap.show-flight-path-line", true);

        this.landingMinRolloutSpeedBps = Math.max(3.0, cfg.getDouble("landing.min-rollout-speed-bps", 8.0));
        this.landingTargetRolloutDistance = Math.max(50.0, cfg.getDouble("landing.target-rollout-distance", 1250.0));
        this.landingReferenceTouchdownSpeedBps = Math.max(10.0, cfg.getDouble("landing.reference-touchdown-speed-bps", 32.0));
        this.landingCoastDecelMultiplier = Math.max(0.2, Math.min(1.0, cfg.getDouble("landing.coast-decel-multiplier", 0.75)));
        this.landingStopSpeedBps = Math.max(0.5, cfg.getDouble("landing.stop-speed-bps", 2.2));
        this.landingAutoTaxiToRunwayBlock = cfg.getBoolean("landing.auto-taxi-to-runway-block", true);
        this.landingTaxiSpeedBps = Math.max(2.0, Math.min(20.0, cfg.getDouble("landing.taxi-speed-bps", 8.0)));
        this.landingMaxHeadingDevDeg = Math.max(5.0, cfg.getDouble("landing.max-heading-deviation-deg", 22.0));
        this.landingFlatnessToleranceY = Math.max(0.25, cfg.getDouble("landing.flatness-tolerance-y", 0.85));
        this.landingMaxSafeDescentBps = Math.max(3.0, cfg.getDouble("landing.max-safe-descent-bps", 11.5));
        this.landingOverrunCrashSpeedBps = Math.max(4.0, cfg.getDouble("landing.overrun-crash-speed-bps", 12.0));
        this.landingMaxCrashDamage = Math.max(0.0, cfg.getDouble("landing.max-crash-damage", 10.0));
        this.landingNonLethalCrashes = cfg.getBoolean("landing.non-lethal-crashes", false);

        this.hudEnabled = cfg.getBoolean("effects.hud-enabled", true);
        this.soundsEnabled = cfg.getBoolean("effects.sounds-enabled", true);
        this.particlesEnabled = cfg.getBoolean("effects.particles-enabled", true);
        this.speedUnit = cfg.getString("effects.speed-unit", "KT");
        this.routeRingsEnabled = cfg.getBoolean("effects.route-rings-enabled", true);
        this.routeRingSpacingBlocks = Math.max(30.0, Math.min(300.0, cfg.getDouble("effects.route-ring-spacing-blocks", 90.0)));
        this.routeRingRadiusBlocks = Math.max(3.0, Math.min(20.0, cfg.getDouble("effects.route-ring-radius-blocks", 8.0)));
        this.routeRingMaxVisible = Math.max(1, Math.min(8, cfg.getInt("effects.route-ring-max-visible", 5)));
        this.routeRingSegments = Math.max(12, Math.min(36, cfg.getInt("effects.route-ring-segments", 24)));

        this.invalidRunwayBlocks = EnumSet.noneOf(Material.class);
        List<String> rawInvalid = cfg.getStringList("invalid-runway-blocks");
        for (String name : rawInvalid) {
            Material mat = Material.matchMaterial(name);
            if (mat != null) {
                this.invalidRunwayBlocks.add(mat);
            } else if (logger != null) {
                logger.warning("Unknown material in invalid-runway-blocks: " + name);
            }
        }
    }

    public float getModelScale() { return modelScale; }
    public double getPivotHeightBlocks() { return pivotHeightBlocks; }
    public int getMaxPerPlayer() { return maxPerPlayer; }
    public int getIdleDespawnMinutes() { return idleDespawnMinutes; }
    public double getMaxBankRollDeg() { return maxBankRollDeg; }
    public double getManualYawRateDegPerSec() { return manualYawRateDegPerSec; }
    public double getManualPitchRateDegPerSec() { return manualPitchRateDegPerSec; }
    public boolean isCameraSteerAssist() { return cameraSteerAssist; }

    public double getTakeoffInitialSpeedBps() { return takeoffInitialSpeedBps; }
    public double getTakeoffLiftoffSpeedBps() { return takeoffLiftoffSpeedBps; }
    public boolean isTakeoffAutoScaleAccel() { return takeoffAutoScaleAccel; }
    public double getTakeoffAccelBps2() { return takeoffAccelBps2; }
    public double getTakeoffCoastDecelBps2() { return takeoffCoastDecelBps2; }
    public double getTakeoffMinRunwayDistance() { return takeoffMinRunwayDistance; }
    public double getTakeoffMaxHeadingDevDeg() { return takeoffMaxHeadingDevDeg; }
    public double getTakeoffMaxCenterlineDrift() { return takeoffMaxCenterlineDrift; }
    public double getTakeoffFlatnessToleranceY() { return takeoffFlatnessToleranceY; }
    public double getTakeoffLiftoffClimbPitchDeg() { return takeoffLiftoffClimbPitchDeg; }
    public int getTakeoffLookaheadScanBlocks() { return takeoffLookaheadScanBlocks; }

    public double getFlightStallSpeedBps() { return flightStallSpeedBps; }
    public double getFlightHighPitchClimbDeg() { return flightHighPitchClimbDeg; }
    public double getFlightCruiseSpeedBps() { return flightCruiseSpeedBps; }
    public double getFlightMaxSpeedBps() { return flightMaxSpeedBps; }
    public double getFlightOverspeedBps() { return flightOverspeedBps; }
    public double getFlightTurnInertia() { return flightTurnInertia; }
    public double getFlightLevelLiftAssist() { return flightLevelLiftAssist; }
    public double getFlightThrottleRatePerSec() { return flightThrottleRatePerSec; }
    public double getFlightAirbrakeDecelBps2() { return flightAirbrakeDecelBps2; }
    public double getFlightApproachTargetSpeedBps() { return flightApproachTargetSpeedBps; }

    public double getAutopilotCruiseSpeedBps() { return autopilotCruiseSpeedBps; }
    public double getAutopilotCruiseAltitudeY() { return autopilotCruiseAltitudeY; }
    public double getAutopilotDescentStartDistance() { return autopilotDescentStartDistance; }
    public double getAutopilotTurnRateDegPerSec() { return autopilotTurnRateDegPerSec; }
    public double getAutopilotMaxClimbPitchDeg() { return autopilotMaxClimbPitchDeg; }
    public double getAutopilotMaxDescentPitchDeg() { return autopilotMaxDescentPitchDeg; }
    public double getAutopilotArrivalRadius() { return autopilotArrivalRadius; }
    public boolean isAutopilotEngageApproachOnArrival() { return autopilotEngageApproachOnArrival; }

    public boolean isFuelEnabled() { return fuelEnabled; }
    public int getFuelMaxCapacity() { return fuelMaxCapacity; }
    public int getFuelDefaultSpawnFuel() { return fuelDefaultSpawnFuel; }
    public boolean isFuelRequireForTakeoff() { return fuelRequireForTakeoff; }
    public double getFuelConsumeIntervalSeconds() { return fuelConsumeIntervalSeconds; }
    public double getFuelBoostBurnMultiplier() { return fuelBoostBurnMultiplier; }
    public float getFuelCrashExplosionBasePower() { return fuelCrashExplosionBasePower; }
    public float getFuelCrashExplosionPowerPerRocket() { return fuelCrashExplosionPowerPerRocket; }
    public float getFuelCrashExplosionMaxPower() { return fuelCrashExplosionMaxPower; }
    public int getFuelCrashFirePatches() { return fuelCrashFirePatches; }
    public boolean isFuelCrashExplosionBreakBlocks() { return fuelCrashExplosionBreakBlocks; }
    public double getFuelWallCrashMinSpeedBps() { return fuelWallCrashMinSpeedBps; }
    public float getFuelWallCrashExplosionPower() { return fuelWallCrashExplosionPower; }

    public boolean isGpwsEnabled() { return gpwsEnabled; }
    public double getGpwsForwardLookaheadSeconds() { return gpwsForwardLookaheadSeconds; }
    public double getGpwsLowAltitudeBlocks() { return gpwsLowAltitudeBlocks; }
    public double getGpwsLavaWarningExtraBlocks() { return gpwsLavaWarningExtraBlocks; }
    public double getGpwsMinAlertSpeedBps() { return gpwsMinAlertSpeedBps; }
    public int getGpwsAudioRepeatTicks() { return gpwsAudioRepeatTicks; }

    public boolean isRpmAutoPush() { return rpmAutoPush; }
    public String getRpmMixerFolder() { return rpmMixerFolder; }
    public String getRpmReloadCommand() { return rpmReloadCommand; }
    public int getRpmReloadDelayTicks() { return rpmReloadDelayTicks; }

    public boolean isBlueMapEnabled() { return blueMapEnabled; }
    public int getBlueMapUpdateIntervalTicks() { return blueMapUpdateIntervalTicks; }
    public String getBlueMapMarkerSetLabel() { return blueMapMarkerSetLabel; }
    public boolean isBlueMapShowFlightPathLine() { return blueMapShowFlightPathLine; }

    public double getLandingMinRolloutSpeedBps() { return landingMinRolloutSpeedBps; }
    public double getLandingTargetRolloutDistance() { return landingTargetRolloutDistance; }
    public double getLandingReferenceTouchdownSpeedBps() { return landingReferenceTouchdownSpeedBps; }
    public double getLandingCoastDecelMultiplier() { return landingCoastDecelMultiplier; }
    public double getLandingStopSpeedBps() { return landingStopSpeedBps; }
    public boolean isLandingAutoTaxiToRunwayBlock() { return landingAutoTaxiToRunwayBlock; }
    public double getLandingTaxiSpeedBps() { return landingTaxiSpeedBps; }
    public double getLandingMaxHeadingDevDeg() { return landingMaxHeadingDevDeg; }
    public double getLandingFlatnessToleranceY() { return landingFlatnessToleranceY; }
    public double getLandingMaxSafeDescentBps() { return landingMaxSafeDescentBps; }
    public double getLandingOverrunCrashSpeedBps() { return landingOverrunCrashSpeedBps; }
    public double getLandingMaxCrashDamage() { return landingMaxCrashDamage; }
    public boolean isLandingNonLethalCrashes() { return landingNonLethalCrashes; }

    public boolean isHudEnabled() { return hudEnabled; }
    public boolean isSoundsEnabled() { return soundsEnabled; }
    public boolean isParticlesEnabled() { return particlesEnabled; }
    public String getSpeedUnit() { return speedUnit; }
    public boolean isRouteRingsEnabled() { return routeRingsEnabled; }
    public double getRouteRingSpacingBlocks() { return routeRingSpacingBlocks; }
    public double getRouteRingRadiusBlocks() { return routeRingRadiusBlocks; }
    public int getRouteRingMaxVisible() { return routeRingMaxVisible; }
    public int getRouteRingSegments() { return routeRingSegments; }

    public boolean isInvalidRunwayBlock(Material mat) {
        return mat != null && invalidRunwayBlocks.contains(mat);
    }
}
