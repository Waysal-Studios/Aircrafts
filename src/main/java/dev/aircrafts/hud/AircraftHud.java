package dev.aircrafts.hud;

import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.flight.RunwayAnalyzer;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import dev.aircrafts.model.AircraftSeatLayout;
import dev.aircrafts.model.Boeing787Aircraft;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;

import java.time.Duration;

/**
 * Renders live ActionBar flight instruments for the Boeing 787 pilot and passengers,
 * plus Boeing-style GPWS ("TERRAIN! TERRAIN! PULL UP!") visual & voice alarms.
 */
public final class AircraftHud {

    private AircraftHud() {}

    public static void sendCockpitTelemetry(Boeing787Aircraft ac, AircraftsConfig config,
                                            String runwayWarning, RunwayAnalyzer.GpwsThreat gpwsThreat) {
        if (!config.isHudEnabled()) return;

        Player pilot = ac.getPilot();
        String unit = FlightMath.unitLabel(config.getSpeedUnit());
        double spd = FlightMath.convertSpeed(ac.getCurrentSpeedBps(), config.getSpeedUnit());
        double alt = ac.getY();

        if (pilot != null) {
            Component bar = buildPilotHud(ac, config, spd, unit, alt, runwayWarning, gpwsThreat);
            pilot.sendActionBar(bar);
        }

        // Send a sleek cabin telemetry bar to seated passengers too!
        if (ac.getPassengerCount() > 0) {
            Component paxBar = buildPassengerHud(ac, config, spd, unit, alt, gpwsThreat);
            for (Player pax : ac.getPassengers()) {
                pax.sendActionBar(paxBar);
            }
        }
    }

    private static Component buildPilotHud(Boeing787Aircraft ac, AircraftsConfig config,
                                           double spd, String unit, double alt,
                                           String runwayWarning, RunwayAnalyzer.GpwsThreat gpwsThreat) {
        if (gpwsThreat != null && gpwsThreat.isDanger()) {
            String hazardLabel = switch (gpwsThreat.hazard()) {
                case LAVA -> "LAVA AHEAD! PULL UP!";
                case WATER -> "WATER! PULL UP!";
                default -> "TERRAIN! TERRAIN! PULL UP!";
            };
            return Component.text("⚠ " + hazardLabel + " ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text(String.format("(%.0fm) | %.0f %s | ALT Y%.0f",
                            gpwsThreat.distanceBlocks(), spd, unit, alt), NamedTextColor.YELLOW));
        }

        String phaseLabel = formatPhaseLabel(ac);
        NamedTextColor phaseColor = switch (ac.getPhase()) {
            case TAKEOFF_ROLL, ROTATING -> NamedTextColor.GREEN;
            case LANDING_ROLL, TAXIING -> NamedTextColor.GOLD;
            case AIRBORNE -> ac.isAutopilotEnabled() ? NamedTextColor.AQUA : NamedTextColor.WHITE;
            case PARKED -> NamedTextColor.GRAY;
        };

        StringBuilder tail = new StringBuilder();
        if (ac.getPhase() == FlightPhase.TAKEOFF_ROLL) {
            double ratio = Math.min(1.0, ac.getRunwayDistanceTraveled() / Math.max(1.0, config.getTakeoffMinRunwayDistance()));
            tail.append(String.format(" | RWY %.0f/%.0fm %s",
                    ac.getRunwayDistanceTraveled(), config.getTakeoffMinRunwayDistance(), FlightMath.progressBar(ratio, 8)));
        } else if (ac.getPhase() == FlightPhase.LANDING_ROLL) {
            double stopEst = FlightMath.estimateStoppingDistance(
                    ac.getCurrentSpeedBps(), config.getLandingStopSpeedBps(),
                    Math.max(0.05, ac.isAirbrakeActive() ? ac.getActiveBrakeDecelBps2() : ac.getActiveCoastDecelBps2()));
            tail.append(String.format(" | STOP ~%.0fm %s", stopEst,
                    ac.isAirbrakeActive() ? "[BRAKING]" : "[Hold SHIFT to Brake]"));
        } else if (ac.getPhase() == FlightPhase.TAXIING && ac.isTaxiTargetSet()) {
            double dist = Math.hypot(ac.getTaxiTargetX() - ac.getX(), ac.getTaxiTargetZ() - ac.getZ());
            tail.append(String.format(" | TAXI %.0fm", dist));
        } else if (ac.isAutopilotTargetSet()) {
            double dist = Math.hypot(ac.getAutopilotTargetX() - ac.getX(), ac.getAutopilotTargetZ() - ac.getZ());
            double eta = FlightMath.estimateEtaSeconds(dist, ac.getCurrentSpeedBps(), config.getAutopilotCruiseSpeedBps());
            tail.append(String.format(" | DST %.0fm ETA %s", dist, FlightMath.formatEta(eta)));
        }

        if (ac.isLandingGearMoving()) {
            tail.append(" | GEAR MOV");
        }
        if (ac.isLeftEngineOnFire() || ac.isRightEngineOnFire()) {
            tail.append(" | ⚠ ENG FIRE!");
        } else if (ac.isLandingGearBroken()) {
            tail.append(" | ⚠ GEAR FAULT!");
        } else if (ac.hasEngineFailure()) {
            tail.append(" | ⚠ ENG FAIL!");
        } else if (ac.isFuelLeakActive()) {
            tail.append(" | ⚠ FUEL LEAK!");
        }
        if (ac.isAirbrakeActive() && ac.getPhase() == FlightPhase.AIRBORNE) {
            tail.append(" | BRK");
        }
        if (ac.isStallWarning()) {
            tail.append(" | STALL!");
        } else if (ac.isOverspeedWarning()) {
            tail.append(" | OVERSPEED!");
        }
        if (runwayWarning != null && !runwayWarning.isBlank()) {
            tail.append(" | ⚠ ").append(runwayWarning);
        }

        return Component.text("✈ " + ac.getCallsign() + " ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("[" + phaseLabel + "] ", phaseColor, TextDecoration.BOLD))
                .append(Component.text(String.format("%.0f %s", spd, unit),
                        ac.isStallWarning() || ac.isOverspeedWarning() ? HudTheme.COL_ALERT : HudTheme.COL_SPEED, TextDecoration.BOLD))
                .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                .append(Component.text(String.format("Y%.0f", alt), HudTheme.COL_ALTITUDE, TextDecoration.BOLD))
                .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                .append(Component.text(String.format("THR %.0f%%", ac.getThrottlePercent()), HudTheme.COL_ENGINE, TextDecoration.BOLD))
                .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                .append(Component.text(String.format("FUEL %,d", ac.getFuelCount()),
                        ac.getFuelCount() > 100 ? HudTheme.COL_FUEL : HudTheme.COL_ALERT, TextDecoration.BOLD))
                .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                .append(Component.text("PAX " + ac.getPassengerCount() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT, HudTheme.COL_CABIN))
                .append(Component.text(tail.toString(),
                        (ac.isStallWarning() || ac.isOverspeedWarning() || runwayWarning != null || ac.countActiveSystemErrors() > 0)
                                ? HudTheme.COL_ALERT : HudTheme.COL_TAXI, TextDecoration.BOLD));
    }

    private static Component buildPassengerHud(Boeing787Aircraft ac, AircraftsConfig config,
                                               double spd, String unit, double alt,
                                               RunwayAnalyzer.GpwsThreat gpwsThreat) {
        if (gpwsThreat != null && gpwsThreat.isDanger()) {
            return Component.text("⚠ BRACE! TERRAIN WARNING! ", NamedTextColor.RED, TextDecoration.BOLD)
                    .append(Component.text(String.format("%.0f %s | ALT Y%.0f", spd, unit, alt), NamedTextColor.YELLOW));
        }
        String destInfo = "";
        if (ac.isAutopilotTargetSet()) {
            double dist = Math.hypot(ac.getAutopilotTargetX() - ac.getX(), ac.getAutopilotTargetZ() - ac.getZ());
            double eta = FlightMath.estimateEtaSeconds(dist, ac.getCurrentSpeedBps(), config.getAutopilotCruiseSpeedBps());
            String rwy = ac.getDestinationRunwayName() != null ? ("RWY " + ac.getDestinationRunwayName() + " ") : "";
            destInfo = String.format(" | Dest: %s%.0fm (ETA %s)", rwy, dist, FlightMath.formatEta(eta));
        }
        String pilotName = ac.getPilot() != null ? ac.getPilot().getName() : "Unattended";
        return Component.text("✈ Boeing 787 (" + ac.getCallsign() + ") ", NamedTextColor.AQUA, TextDecoration.BOLD)
                .append(Component.text("Pilot: " + pilotName + " | " + formatPhaseLabel(ac), NamedTextColor.GRAY))
                .append(Component.text(String.format(" | %.0f %s | ALT Y%.0f%s", spd, unit, alt, destInfo), NamedTextColor.WHITE));
    }

    public static void triggerGpwsAlert(Boeing787Aircraft ac, AircraftsConfig config,
                                        RunwayAnalyzer.GpwsThreat threat, long currentTick) {
        boolean playAudio = (currentTick - ac.getLastGpwsAudioTick()) >= config.getGpwsAudioRepeatTicks();
        if (playAudio) {
            ac.setLastGpwsAudioTick(currentTick);
        }

        String mainText = switch (threat.hazard()) {
            case LAVA -> "LAVA! PULL UP!";
            case WATER -> "WATER! PULL UP!";
            default -> "TERRAIN! PULL UP!";
        };
        String subText = threat.aheadCollision()
                ? String.format("OBSTACLE %.0fm AHEAD — PULL NOSE UP!", threat.distanceBlocks())
                : String.format("TOO LOW (%.0fm AGL) — PULL UP!", threat.distanceBlocks());

        Title title = Title.title(
                Component.text("⚠ " + mainText + " ⚠", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text(subText, NamedTextColor.YELLOW),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(700), Duration.ofMillis(200))
        );

        Sound gpwsVoice = Sound.sound(
                net.kyori.adventure.key.Key.key(AircraftResourcePackInstaller.GPWS_SOUND_KEY),
                Sound.Source.MASTER,
                1.0f,
                1.0f
        );

        for (Player occupant : ac.getAllOccupants()) {
            occupant.showTitle(title);
            if (playAudio && config.isSoundsEnabled()) {
                occupant.playSound(gpwsVoice, Sound.Emitter.self());
            }
        }
    }

    public static void playTestGpwsAlert(Player player, AircraftsConfig config) {
        Title title = Title.title(
                Component.text("⚠ TERRAIN! PULL UP! ⚠", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text("Boeing 787 GPWS Audio Test", NamedTextColor.YELLOW),
                Title.Times.times(Duration.ofMillis(100), Duration.ofMillis(1400), Duration.ofMillis(300))
        );
        player.showTitle(title);
        if (config.isSoundsEnabled()) {
            Sound gpwsVoice = Sound.sound(
                    net.kyori.adventure.key.Key.key(AircraftResourcePackInstaller.GPWS_SOUND_KEY),
                    Sound.Source.MASTER,
                    1.0f,
                    1.0f
            );
            player.playSound(gpwsVoice, Sound.Emitter.self());
        }
        player.sendMessage(Component.text("[GPWS] ", NamedTextColor.RED, TextDecoration.BOLD)
                .append(Component.text("Playing bundled Boeing GPWS alert (" + AircraftResourcePackInstaller.GPWS_SOUND_KEY + ").", NamedTextColor.YELLOW)));
    }

    public static String formatPhaseLabel(Boeing787Aircraft ac) {
        return switch (ac.getPhase()) {
            case PARKED -> "PARKED";
            case TAKEOFF_ROLL, ROTATING -> ac.isAutoTakeoffActive() ? "AP TAKEOFF" : "TAKEOFF";
            case LANDING_ROLL -> ac.isAutolandRolloutActive() ? "AP AUTOLAND" : "LANDING";
            case TAXIING -> "TAXI";
            case AIRBORNE -> {
                if (ac.isAutopilotEnabled()) {
                    if (ac.isAutolandFinalActive()) {
                        if (ac.isAutolandTerrainHold()) yield "AP TERRAIN";
                        yield ac.isAutolandFlaring() ? "AP FLARE" : "AP FINAL";
                    }
                    yield ac.isAutopilotDescending() ? "AP DESCENT" : "AP CRUISE";
                }
                yield ac.isApproachMode() ? "APPROACH" : "AIRBORNE";
            }
        };
    }
}
