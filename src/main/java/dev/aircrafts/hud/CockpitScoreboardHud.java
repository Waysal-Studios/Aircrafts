package dev.aircrafts.hud;

import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.flight.RunwayAnalyzer;
import dev.aircrafts.model.AircraftSeatLayout;
import dev.aircrafts.model.Boeing787Aircraft;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-flicker right-side Glass Cockpit Scoreboard HUD (PFD / MFD) working natively
 * on both Java Edition and Bedrock Edition (Geyser).
 *
 * <p>Uses per-line Team prefix updates so values refresh at 10 Hz with zero visual flicker,
 * preserves each player's previous scoreboard on boarding, and restores it cleanly on exit,
 * disconnect, crash, or shutdown.</p>
 */
public final class CockpitScoreboardHud {

    private static final int LINE_COUNT = 13;
    private static final String OBJECTIVE_NAME = "b787_hud";
    // Unique invisible legacy color-code entry keys (0..12) so every line stays fixed without resetScores()
    private static final String[] LINE_ENTRIES = {
            "\u00A70\u00A7r", "\u00A71\u00A7r", "\u00A72\u00A7r", "\u00A73\u00A7r",
            "\u00A74\u00A7r", "\u00A75\u00A7r", "\u00A76\u00A7r", "\u00A77\u00A7r",
            "\u00A78\u00A7r", "\u00A79\u00A7r", "\u00A7a\u00A7r", "\u00A7b\u00A7r",
            "\u00A7c\u00A7r"
    };

    private static final class PlayerHudBoard {
        final Scoreboard board;
        final Objective objective;
        final Team[] teams = new Team[LINE_COUNT];
        final Scoreboard previousBoard;
        final BossBar flightBar;

        PlayerHudBoard(Scoreboard board, Objective objective, Scoreboard previousBoard, BossBar flightBar) {
            this.board = board;
            this.objective = objective;
            this.previousBoard = previousBoard;
            this.flightBar = flightBar;
        }
    }

    private final Map<UUID, PlayerHudBoard> activeBoards = new ConcurrentHashMap<>();
    private final Set<UUID> hudDisabledPlayers = ConcurrentHashMap.newKeySet();

    public boolean isHudEnabledFor(UUID playerId) {
        return playerId != null && !hudDisabledPlayers.contains(playerId);
    }

    /**
     * Toggles the right-side Glass Cockpit Scoreboard HUD for a player and returns the new enabled state.
     */
    public boolean toggleHudFor(Player player) {
        UUID id = player.getUniqueId();
        if (hudDisabledPlayers.remove(id)) {
            return true;
        }
        hudDisabledPlayers.add(id);
        hideFor(player);
        return false;
    }

    /**
     * Updates the real-time Glass Cockpit Scoreboard for all occupants (pilot + passengers)
     * of the given Boeing 787 aircraft.
     */
    public void updateForAircraft(Boeing787Aircraft ac, AircraftsConfig config,
                                  String runwayWarning, RunwayAnalyzer.GpwsThreat gpwsThreat) {
        if (!config.isHudEnabled()) {
            for (Player occ : ac.getAllOccupants()) {
                hideFor(occ);
            }
            return;
        }

        List<Player> occupants = ac.getAllOccupants();
        if (occupants.isEmpty()) return;

        // Compute live telemetry once per tick for all occupants
        String unit = FlightMath.unitLabel(config.getSpeedUnit());
        double spd = FlightMath.convertSpeed(ac.getCurrentSpeedBps(), config.getSpeedUnit());
        double alt = ac.getY();
        double agl = RunwayAnalyzer.heightAboveGround(ac.getLocation(), 512.0);
        double vsBps = ac.getVelocityBpt().getY() * FlightMath.TICKS_PER_SECOND;
        double compassDeg = FlightMath.minecraftYawToMapCompassDeg(ac.getYaw());
        String cardinal = formatCompassCardinal(compassDeg);
        double pitchDeg = FlightMath.toAviationPitchDeg(ac.getPitch());
        double rollDeg = ac.getRoll();
        String phaseLabel = AircraftHud.formatPhaseLabel(ac);
        boolean gpwsDanger = gpwsThreat != null && gpwsThreat.isDanger();
        double fuelSec = estimateFuelSeconds(ac, config);
        double thrRatio = Math.max(0.0, Math.min(1.0, ac.getThrottlePercent() / 100.0));
        double fuelRatio = Math.max(0.0, Math.min(1.0, ac.getFuelCount() / Math.max(1.0, (double) config.getFuelMaxCapacity())));

        NamedTextColor phaseColor = switch (ac.getPhase()) {
            case TAKEOFF_ROLL, ROTATING -> NamedTextColor.GREEN;
            case LANDING_ROLL, TAXIING -> NamedTextColor.GOLD;
            case AIRBORNE -> ac.isAutopilotEnabled() ? NamedTextColor.AQUA : NamedTextColor.WHITE;
            case PARKED -> NamedTextColor.GRAY;
        };

        for (Player occ : occupants) {
            if (!occ.isOnline()) continue;
            if (!isHudEnabledFor(occ.getUniqueId())) {
                hideFor(occ);
                continue;
            }
            boolean cf = HudTheme.useCustomFont(occ);

            Component title = gpwsDanger
                    ? HudTheme.icon(cf, HudTheme.GLYPH_WARNING, "⚠", HudTheme.COL_ALERT)
                            .append(Component.text("PULL UP! PULL UP!", NamedTextColor.RED, TextDecoration.BOLD))
                    : HudTheme.icon(cf, HudTheme.GLYPH_787_BADGE, "✈", NamedTextColor.AQUA)
                            .append(Component.text("BOEING 787 HUD", NamedTextColor.AQUA, TextDecoration.BOLD));

            Component line0 = Component.text("Flight ", NamedTextColor.AQUA)
                    .append(Component.text(ac.getCallsign() + " ", NamedTextColor.WHITE, TextDecoration.BOLD))
                    .append(Component.text("[" + phaseLabel + "]", phaseColor, TextDecoration.BOLD));

            TextColor spdValColor = (ac.isStallWarning() || ac.isOverspeedWarning()) ? HudTheme.COL_ALERT : HudTheme.COL_SPEED;
            Component speedLine = HudTheme.icon(cf, HudTheme.GLYPH_SPEED, "»", HudTheme.COL_SPEED)
                    .append(Component.text("SPD ", HudTheme.COL_SPEED))
                    .append(Component.text(String.format("%.0f %s", spd, unit), spdValColor, TextDecoration.BOLD));
            if (ac.isStallWarning()) {
                speedLine = speedLine.append(Component.text(" STALL!", HudTheme.COL_ALERT, TextDecoration.BOLD));
            } else if (ac.isOverspeedWarning()) {
                speedLine = speedLine.append(Component.text(" OVRSPD!", HudTheme.COL_ALERT, TextDecoration.BOLD));
            }

            Component altLine = HudTheme.icon(cf, HudTheme.GLYPH_ALTITUDE, "▲", HudTheme.COL_ALTITUDE)
                    .append(Component.text("ALT ", HudTheme.COL_ALTITUDE))
                    .append(Component.text(String.format("Y%.0f", alt), NamedTextColor.WHITE, TextDecoration.BOLD))
                    .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                    .append(Component.text("AGL ", HudTheme.COL_ALTITUDE))
                    .append(Component.text(agl >= 511.5 ? ">512m" : String.format("%.0fm", agl),
                            agl < 20.0 && ac.getPhase() == FlightPhase.AIRBORNE ? HudTheme.COL_ALERT : HudTheme.COL_ALTITUDE, TextDecoration.BOLD));

            TextColor vsColor = Math.abs(vsBps) < 0.4 ? NamedTextColor.GRAY
                    : (vsBps > 0 ? HudTheme.COL_VS_CLIMB : HudTheme.COL_VS_DESC);
            Component vsLine = Component.text("V/S ", vsColor)
                    .append(Component.text(String.format("%+.1f m/s", vsBps), vsColor, TextDecoration.BOLD));

            Component hdgLine = HudTheme.icon(cf, HudTheme.GLYPH_COMPASS, "◎", HudTheme.COL_HEADING)
                    .append(Component.text("HDG ", HudTheme.COL_HEADING))
                    .append(Component.text(String.format("%03.0f° (%s)", compassDeg == 0.0 ? 360.0 : compassDeg, cardinal),
                            HudTheme.COL_HEADING, TextDecoration.BOLD));

            Component attLine = Component.text("ATT ", HudTheme.COL_ATTITUDE)
                    .append(Component.text(String.format("P %+.0f°", pitchDeg), HudTheme.COL_ATTITUDE, TextDecoration.BOLD))
                    .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(String.format("R %+.0f°", rollDeg), HudTheme.COL_ROUTE, TextDecoration.BOLD));

            Component thrLine = HudTheme.icon(cf, HudTheme.GLYPH_ENGINE, "⚙", HudTheme.COL_ENGINE)
                    .append(Component.text("ENG ", HudTheme.COL_ENGINE))
                    .append(formatHudEngineBadge("L", ac.getLeftEngineState(), ac.isLeftEngineOnFire(), ac.getLeftEngineN1()))
                    .append(Component.text(" ", NamedTextColor.DARK_GRAY))
                    .append(formatHudEngineBadge("R", ac.getRightEngineState(), ac.isRightEngineOnFire(), ac.getRightEngineN1()))
                    .append(Component.text(String.format(" %.0f%%", ac.getThrottlePercent()), HudTheme.COL_ATTITUDE, TextDecoration.BOLD));

            Component gearComp = switch (ac.getGearState()) {
                case DOWN -> Component.text(ac.isLandingGearBroken() ? "JAM-DN" : "DN",
                        ac.isLandingGearBroken() ? HudTheme.COL_ALERT : HudTheme.COL_GEAR, TextDecoration.BOLD);
                case UP -> Component.text(ac.isLandingGearBroken() ? "JAM-UP" : "UP",
                        ac.isLandingGearBroken() ? HudTheme.COL_ALERT : HudTheme.COL_ROUTE, TextDecoration.BOLD);
                case DEPLOYING, RETRACTING -> Component.text("MOV", HudTheme.COL_ATTITUDE, TextDecoration.BOLD);
            };
            Component sysLine = HudTheme.icon(cf, HudTheme.GLYPH_GEAR, "●", HudTheme.COL_GEAR)
                    .append(Component.text("GEAR ", HudTheme.COL_GEAR))
                    .append(gearComp)
                    .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                    .append(Component.text("BRK ", NamedTextColor.GOLD))
                    .append(Component.text(ac.isAirbrakeActive() ? "ON" : "OFF",
                            ac.isAirbrakeActive() ? NamedTextColor.GOLD : NamedTextColor.DARK_GRAY, TextDecoration.BOLD))
                    .append(Component.text(" │ ", NamedTextColor.DARK_GRAY))
                    .append(Component.text("AP ", HudTheme.COL_ROUTE))
                    .append(Component.text(ac.isAutopilotBroken() ? "ERR" : (ac.isAutopilotEnabled() ? "ON" : "OFF"),
                            ac.isAutopilotBroken() ? HudTheme.COL_ALERT : (ac.isAutopilotEnabled() ? HudTheme.COL_GEAR : NamedTextColor.RED), TextDecoration.BOLD));

            TextColor fuelColor = ac.getFuelCount() > 100 ? HudTheme.COL_FUEL
                    : (ac.getFuelCount() > 0 ? HudTheme.COL_ATTITUDE : HudTheme.COL_ALERT);
            Component fuelLine = HudTheme.icon(cf, HudTheme.GLYPH_FUEL, "⛽", HudTheme.COL_FUEL)
                    .append(Component.text("FUEL ", HudTheme.COL_FUEL))
                    .append(Component.text(String.format("%,d", ac.getFuelCount()), fuelColor, TextDecoration.BOLD))
                    .append(Component.text(" (" + formatEndurance(fuelSec) + ")", NamedTextColor.GRAY));

            boolean isPilot = ac.isPilot(occ);
            Player pilot = ac.getPilot();
            Component cabinLine = isPilot
                    ? Component.text("CABIN ", HudTheme.COL_CABIN)
                            .append(Component.text("PAX " + ac.getPassengerCount() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT,
                                    NamedTextColor.WHITE, TextDecoration.BOLD))
                    : Component.text("PILOT ", HudTheme.COL_CABIN)
                            .append(Component.text(pilot != null ? pilot.getName() : "None", HudTheme.COL_ROUTE, TextDecoration.BOLD))
                            .append(Component.text(" (" + ac.getPassengerCount() + "/10)", NamedTextColor.GRAY));

            Component destLine = buildDestinationLine(ac, cf);
            Component progressLine = buildProgressLine(ac, config);
            Component alertLine = buildAlertLine(ac, agl, runwayWarning, gpwsThreat, cf);

            Component[] lines = {
                    line0, speedLine, altLine, vsLine, hdgLine, attLine,
                    thrLine, sysLine, fuelLine, cabinLine, destLine, progressLine, alertLine
            };

            // Themed top Flight Bar (BossBar) with color-coded live instruments & custom progress bar segments
            Component barTitle = gpwsDanger
                    ? HudTheme.icon(cf, HudTheme.GLYPH_WARNING, "⚠", HudTheme.COL_ALERT)
                            .append(Component.text("TERRAIN! PULL UP! ", NamedTextColor.RED, TextDecoration.BOLD))
                            .append(Component.text(String.format("%.0f %s │ ALT Y%.0f", spd, unit, alt), HudTheme.COL_ATTITUDE))
                    : HudTheme.icon(cf, HudTheme.GLYPH_787_BADGE, "✈", NamedTextColor.AQUA)
                            .append(Component.text(ac.getCallsign() + " ", NamedTextColor.WHITE, TextDecoration.BOLD))
                            .append(Component.text("[" + phaseLabel + "] ", phaseColor, TextDecoration.BOLD))
                            .append(HudTheme.icon(cf, HudTheme.GLYPH_SPEED, "", HudTheme.COL_SPEED))
                            .append(Component.text(String.format("%.0f%s ", spd, unit), HudTheme.COL_SPEED, TextDecoration.BOLD))
                            .append(HudTheme.icon(cf, HudTheme.GLYPH_ALTITUDE, "", HudTheme.COL_ALTITUDE))
                            .append(Component.text(String.format("Y%.0f ", alt), HudTheme.COL_ALTITUDE, TextDecoration.BOLD))
                            .append(Component.text("THR ", HudTheme.COL_ENGINE))
                            .append(HudTheme.progressBar(cf, thrRatio, 6, HudTheme.GLYPH_BAR_GREEN, HudTheme.COL_GEAR))
                            .append(Component.text(" FUEL ", HudTheme.COL_FUEL))
                            .append(HudTheme.progressBar(cf, fuelRatio, 5, HudTheme.GLYPH_BAR_AMBER, HudTheme.COL_FUEL));

            float barProgress = (float) Math.max(0.0, Math.min(1.0, gpwsDanger ? 1.0 : thrRatio));
            BossBar.Color barColor = gpwsDanger || ac.countActiveSystemErrors() > 0 ? BossBar.Color.RED
                    : (ac.isAutopilotEnabled() ? BossBar.Color.BLUE
                    : (ac.getPhase() == FlightPhase.TAKEOFF_ROLL ? BossBar.Color.GREEN : BossBar.Color.YELLOW));

            renderForPlayer(occ, title, lines, barTitle, barProgress, barColor);
        }
    }

    private static Component buildDestinationLine(Boeing787Aircraft ac, boolean cf) {
        if (ac.getPhase() == FlightPhase.TAXIING && ac.isTaxiTargetSet()) {
            String lbl = ac.getTaxiTargetLabel() != null ? ac.getTaxiTargetLabel() : "Runway Block";
            if (lbl.length() > 22) lbl = lbl.substring(0, 21) + "…";
            return HudTheme.icon(cf, HudTheme.GLYPH_AIRPORT, "⇄", HudTheme.COL_TAXI)
                    .append(Component.text("TAXI ", HudTheme.COL_TAXI))
                    .append(Component.text(lbl, HudTheme.COL_TAXI, TextDecoration.BOLD));
        }
        if (ac.isAutopilotTargetSet()) {
            if (ac.getDestinationRunwayName() != null) {
                String lbl = ac.getDestinationRunwayName() + (ac.isDestinationRunwayReverse() ? " [Rev]" : "");
                if (lbl.length() > 20) lbl = lbl.substring(0, 19) + "…";
                return HudTheme.icon(cf, HudTheme.GLYPH_AUTOPILOT, "◈", HudTheme.COL_ROUTE)
                        .append(Component.text("DEST ", HudTheme.COL_ROUTE))
                        .append(Component.text(lbl, NamedTextColor.WHITE, TextDecoration.BOLD));
            }
            return HudTheme.icon(cf, HudTheme.GLYPH_AUTOPILOT, "◈", HudTheme.COL_ROUTE)
                    .append(Component.text("DEST ", HudTheme.COL_ROUTE))
                    .append(Component.text(String.format("%.0f, %.0f, %.0f",
                            ac.getAutopilotTargetX(), ac.getAutopilotTargetY(), ac.getAutopilotTargetZ()), NamedTextColor.WHITE, TextDecoration.BOLD));
        }
        return HudTheme.icon(cf, HudTheme.GLYPH_AUTOPILOT, "◈", NamedTextColor.DARK_GRAY)
                .append(Component.text("DEST ", NamedTextColor.GRAY))
                .append(Component.text("Manual Flight", NamedTextColor.DARK_GRAY));
    }

    private static Component buildProgressLine(Boeing787Aircraft ac, AircraftsConfig config) {
        if (ac.getPhase() == FlightPhase.TAKEOFF_ROLL) {
            double req = config.getTakeoffMinRunwayDistance();
            return Component.text("Runway: ", NamedTextColor.GRAY)
                    .append(Component.text(String.format("%.0f / %.0fm", ac.getRunwayDistanceTraveled(), req), NamedTextColor.GREEN, TextDecoration.BOLD));
        }
        if (ac.getPhase() == FlightPhase.LANDING_ROLL) {
            double stopEst = FlightMath.estimateStoppingDistance(
                    ac.getCurrentSpeedBps(), config.getLandingStopSpeedBps(),
                    Math.max(0.05, ac.isAirbrakeActive() ? ac.getActiveBrakeDecelBps2() : ac.getActiveCoastDecelBps2()));
            return Component.text("Stop: ", NamedTextColor.GRAY)
                    .append(Component.text(String.format("~%.0fm ", stopEst), NamedTextColor.GOLD, TextDecoration.BOLD))
                    .append(Component.text(ac.isAirbrakeActive() ? "[BRAKE]" : "[SHIFT]", NamedTextColor.YELLOW));
        }
        if (ac.getPhase() == FlightPhase.TAXIING && ac.isTaxiTargetSet()) {
            double dist = Math.hypot(ac.getTaxiTargetX() - ac.getX(), ac.getTaxiTargetZ() - ac.getZ());
            return Component.text("Dist: ", NamedTextColor.GRAY)
                    .append(Component.text(String.format("%.0fm left", dist), NamedTextColor.GOLD, TextDecoration.BOLD));
        }
        if (ac.isAutopilotTargetSet()) {
            double dist = Math.hypot(ac.getAutopilotTargetX() - ac.getX(), ac.getAutopilotTargetZ() - ac.getZ());
            double eta = FlightMath.estimateEtaSeconds(dist, ac.getCurrentSpeedBps(), config.getAutopilotCruiseSpeedBps());
            return Component.text("Dist: ", NamedTextColor.GRAY)
                    .append(Component.text(String.format("%,.0fm", dist), NamedTextColor.WHITE))
                    .append(Component.text(" │ ETA ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(FlightMath.formatEta(eta), NamedTextColor.YELLOW, TextDecoration.BOLD));
        }
        return Component.text("Nav: ", NamedTextColor.GRAY)
                .append(Component.text("Set Dest in Cockpit", NamedTextColor.DARK_GRAY));
    }

    private static Component formatHudEngineBadge(String prefix, Boeing787Aircraft.EngineState state,
                                                  boolean onFire, double n1) {
        if (onFire) {
            return Component.text(prefix + ":FIRE", NamedTextColor.RED, TextDecoration.BOLD);
        }
        return switch (state) {
            case RUNNING -> Component.text(String.format("%s:%.0f%%", prefix, n1), NamedTextColor.GREEN, TextDecoration.BOLD);
            case STARTING -> Component.text(prefix + ":STRT", NamedTextColor.YELLOW, TextDecoration.BOLD);
            case FAILED -> Component.text(prefix + ":FAIL", NamedTextColor.RED, TextDecoration.BOLD);
            case OFF -> Component.text(prefix + ":OFF", NamedTextColor.DARK_GRAY);
        };
    }

    private static Component buildAlertLine(Boeing787Aircraft ac, double agl, String runwayWarning,
                                            RunwayAnalyzer.GpwsThreat gpwsThreat, boolean cf) {
        Component warnIcon = HudTheme.icon(cf, HudTheme.GLYPH_WARNING, "⚠", HudTheme.COL_ALERT);
        if (gpwsThreat != null && gpwsThreat.isDanger()) {
            String haz = switch (gpwsThreat.hazard()) {
                case LAVA -> "LAVA";
                case WATER -> "WATER";
                default -> "TERRAIN";
            };
            return warnIcon.append(Component.text(haz + " PULL UP ", HudTheme.COL_ALERT, TextDecoration.BOLD))
                    .append(Component.text(String.format("(%.0fm)", gpwsThreat.distanceBlocks()), HudTheme.COL_ATTITUDE));
        }
        if (ac.isLeftEngineOnFire() || ac.isRightEngineOnFire()) {
            String which = (ac.isLeftEngineOnFire() && ac.isRightEngineOnFire()) ? "BOTH ENG"
                    : (ac.isLeftEngineOnFire() ? "ENG 1" : "ENG 2");
            return warnIcon.append(Component.text(which + " FIRE!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.getPhase() == FlightPhase.AIRBORNE && !ac.isLandingGearDeployed() && agl <= 45.0 && ac.getVelocityBpt().getY() < -0.04) {
            return warnIcon.append(Component.text("TOO LOW — GEAR!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.isLandingGearBroken()) {
            return warnIcon.append(Component.text("GEAR HYD FAULT!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.hasEngineFailure()) {
            String which = (ac.getLeftEngineState() == Boeing787Aircraft.EngineState.FAILED
                    && ac.getRightEngineState() == Boeing787Aircraft.EngineState.FAILED) ? "BOTH ENG"
                    : (ac.getLeftEngineState() == Boeing787Aircraft.EngineState.FAILED ? "ENG 1" : "ENG 2");
            return warnIcon.append(Component.text(which + " FAILED!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.isFuelLeakActive()) {
            return warnIcon.append(Component.text("FUEL LEAK!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.isAutopilotBroken()) {
            return warnIcon.append(Component.text("AP FAULT!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (runwayWarning != null && !runwayWarning.isBlank()) {
            return warnIcon.append(Component.text(runwayWarning, HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.isStallWarning()) {
            return warnIcon.append(Component.text("STALL — NOSE DOWN!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.isOverspeedWarning()) {
            return warnIcon.append(Component.text("OVERSPEED — CUT THR!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        if (ac.getFuelCount() <= 0) {
            return warnIcon.append(Component.text("FUEL EMPTY!", HudTheme.COL_ALERT, TextDecoration.BOLD));
        }
        return Component.text("STATUS ", NamedTextColor.GRAY)
                .append(Component.text("✓ ALL SYSTEMS OK", HudTheme.COL_GEAR, TextDecoration.BOLD));
    }

    private void renderForPlayer(Player player, Component title, Component[] lines,
                                 Component barTitle, float barProgress, BossBar.Color barColor) {
        UUID id = player.getUniqueId();
        PlayerHudBoard hud = activeBoards.get(id);
        if (hud == null) {
            ScoreboardManager mgr = Bukkit.getScoreboardManager();
            if (mgr == null) return;
            Scoreboard prev = player.getScoreboard();
            Scoreboard board = mgr.getNewScoreboard();
            Objective obj = board.registerNewObjective(OBJECTIVE_NAME, Criteria.DUMMY, title);
            obj.setDisplaySlot(DisplaySlot.SIDEBAR);
            try {
                obj.numberFormat(NumberFormat.blank());
            } catch (Throwable ignored) {
            }
            BossBar bar = BossBar.bossBar(barTitle, barProgress, barColor, BossBar.Overlay.NOTCHED_10);
            hud = new PlayerHudBoard(board, obj, prev, bar);
            for (int i = 0; i < LINE_COUNT; i++) {
                Team team = board.registerNewTeam("hud_" + i);
                team.addEntry(LINE_ENTRIES[i]);
                obj.getScore(LINE_ENTRIES[i]).setScore(LINE_COUNT - i);
                hud.teams[i] = team;
            }
            activeBoards.put(id, hud);
            player.setScoreboard(board);
            player.showBossBar(bar);
        }

        hud.objective.displayName(title);
        for (int i = 0; i < LINE_COUNT && i < lines.length; i++) {
            hud.teams[i].prefix(lines[i]);
        }
        if (player.getScoreboard() != hud.board) {
            player.setScoreboard(hud.board);
        }
        hud.flightBar.name(barTitle);
        hud.flightBar.progress(barProgress);
        hud.flightBar.color(barColor);
    }

    /**
     * Hides the Cockpit HUD and flight telemetry BossBar for a player and restores their previous scoreboard cleanly.
     */
    public void hideFor(Player player) {
        if (player == null) return;
        PlayerHudBoard hud = activeBoards.remove(player.getUniqueId());
        if (hud == null) return;
        if (player.isOnline()) {
            player.hideBossBar(hud.flightBar);
            ScoreboardManager mgr = Bukkit.getScoreboardManager();
            Scoreboard restore = hud.previousBoard != null ? hud.previousBoard
                    : (mgr != null ? mgr.getMainScoreboard() : null);
            if (restore != null) {
                player.setScoreboard(restore);
            }
        }
    }

    /**
     * Hides the HUD for any player who is no longer inside an aircraft (safety sweep).
     */
    public void cleanupNonOccupants(Set<UUID> activeOccupantIds) {
        for (UUID id : List.copyOf(activeBoards.keySet())) {
            if (!activeOccupantIds.contains(id)) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) {
                    hideFor(p);
                } else {
                    activeBoards.remove(id);
                }
            }
        }
    }

    public void clearAll() {
        for (UUID id : List.copyOf(activeBoards.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                hideFor(p);
            }
        }
        activeBoards.clear();
    }

    public static String formatCompassCardinal(double compassDeg) {
        double norm = ((compassDeg % 360.0) + 360.0) % 360.0;
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = (int) Math.round(norm / 45.0) % 8;
        return dirs[idx];
    }

    public static double estimateFuelSeconds(Boeing787Aircraft ac, AircraftsConfig config) {
        if (!config.isFuelEnabled() || ac.getFuelCount() <= 0) return 0.0;
        double throttleScale = Math.max(0.20, ac.getThrottlePercent() / 100.0);
        double mult = ac.getThrottlePercent() > 80.0 ? config.getFuelBoostBurnMultiplier() : 1.0;
        double secPerUnit = config.getFuelConsumeIntervalSeconds() / Math.max(0.05, throttleScale * mult);
        return ac.getFuelCount() * secPerUnit;
    }

    public static String formatEndurance(double totalSeconds) {
        if (totalSeconds <= 0.0 || !Double.isFinite(totalSeconds)) return "0m";
        long sec = Math.round(totalSeconds);
        long hours = sec / 3600;
        long mins = (sec % 3600) / 60;
        if (hours > 0) {
            return String.format("%dh%02dm", hours, mins);
        }
        if (mins > 0) {
            return String.format("%dm", mins);
        }
        return String.format("%ds", sec);
    }
}
