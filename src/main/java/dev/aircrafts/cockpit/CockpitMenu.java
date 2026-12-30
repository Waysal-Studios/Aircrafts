package dev.aircrafts.cockpit;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.airport.AirportBuilder;
import dev.aircrafts.airport.AirportLayout;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.AircraftManager;
import dev.aircrafts.flight.FlightMath;
import dev.aircrafts.fuel.OilFuelManager;
import dev.aircrafts.hud.AircraftHud;
import dev.aircrafts.hud.HudTheme;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import dev.aircrafts.model.AircraftSeatLayout;
import dev.aircrafts.model.Boeing787Aircraft;
import dev.aircrafts.runway.RunwayBuilder;
import dev.aircrafts.runway.RunwayPattern;
import dev.aircrafts.runway.RunwayRegistry;
import dev.aircrafts.runway.RunwayType;
import dev.aircrafts.runway.SavedRunway;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 100% Minecraft 26.4 Vanilla Server Dialog-based Boeing 787 Cockpit UI (ZERO chest menus!).
 * Opened from the center hotbar item (Slot 4) inside the cockpit or via {@code /aircraft cockpit}.
 */
public final class CockpitMenu {

    public enum SelectorMode {
        TAKEOFF,
        LANDING
    }

    private final AircraftsPlugin plugin;
    private final AircraftManager aircraftManager;
    private final PilotInventoryManager pilotInventoryManager;
    private final OilFuelManager oilFuelManager;
    private final RunwayRegistry runwayRegistry;
    private final RunwayBuilder runwayBuilder;
    private final AirportBuilder airportBuilder;
    private final AircraftResourcePackInstaller resourcePackInstaller;

    public CockpitMenu(AircraftsPlugin plugin, AircraftManager aircraftManager,
                       PilotInventoryManager pilotInventoryManager,
                       OilFuelManager oilFuelManager,
                       RunwayRegistry runwayRegistry, RunwayBuilder runwayBuilder,
                       AirportBuilder airportBuilder,
                       AircraftResourcePackInstaller resourcePackInstaller) {
        this.plugin = plugin;
        this.aircraftManager = aircraftManager;
        this.pilotInventoryManager = pilotInventoryManager;
        this.oilFuelManager = oilFuelManager;
        this.runwayRegistry = runwayRegistry;
        this.runwayBuilder = runwayBuilder;
        this.airportBuilder = airportBuilder;
        this.resourcePackInstaller = resourcePackInstaller;
    }

    private static ClickCallback.Options callbackOptions() {
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(Duration.ofMinutes(5))
                .build();
    }

    private ActionButton button(Component label, Component tooltip, int width, java.util.function.Consumer<Player> action) {
        ActionButton.Builder builder = ActionButton.builder(label).width(width);
        if (tooltip != null) {
            builder.tooltip(tooltip);
        }
        builder.action(DialogAction.customClick((view, audience) -> {
            if (audience instanceof Player p) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    playClickSound(p);
                    action.accept(p);
                });
            }
        }, callbackOptions()));
        return builder.build();
    }

    private ActionButton backButton(String label, java.util.function.Consumer<Player> target) {
        return button(Component.text(label, NamedTextColor.GRAY), null, 150, target);
    }

    private Boeing787Aircraft resolveTargetAircraft(Player player) {
        Boeing787Aircraft seated = aircraftManager.getAircraftForPlayer(player);
        if (seated != null) return seated;
        return aircraftManager.findNearestAircraft(player.getLocation(), 24.0);
    }

    // -------------------------------------------------------------------------
    // 1. Main Boeing 787 Cockpit Dialog (Center Slot 4 / /aircraft cockpit)
    // -------------------------------------------------------------------------

    public void openCockpit(Player player) {
        AircraftsConfig config = plugin.getPluginConfig();
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        boolean piloting = ac != null && ac.isPilot(player);

        List<DialogBody> body = new ArrayList<>();
        if (ac != null) {
            String unit = FlightMath.unitLabel(config.getSpeedUnit());
            double spd = FlightMath.convertSpeed(ac.getCurrentSpeedBps(), config.getSpeedUnit());
            String takeoffLabel = formatRunwayLabel(ac.getSelectedTakeoffRunwayName(), ac.isSelectedTakeoffRunwayReverse(), "Auto");
            String landingLabel = ac.getDestinationRunwayName() != null
                    ? formatRunwayLabel(ac.getDestinationRunwayName(), ac.isDestinationRunwayReverse(), "None")
                    : (ac.isAutopilotTargetSet()
                    ? String.format("XYZ (%.0f, %.0f, %.0f)", ac.getAutopilotTargetX(), ac.getAutopilotTargetY(), ac.getAutopilotTargetZ())
                    : "Not Set");
            String destInfo = "";
            if (ac.isAutopilotTargetSet()) {
                double dist = Math.hypot(ac.getAutopilotTargetX() - ac.getX(), ac.getAutopilotTargetZ() - ac.getZ());
                double eta = FlightMath.estimateEtaSeconds(dist, ac.getCurrentSpeedBps(), config.getAutopilotCruiseSpeedBps());
                destInfo = String.format(" | DST: %.0fm | ETA: %s", dist, FlightMath.formatEta(eta));
            }
            body.add(DialogBody.plainMessage(
                    Component.text("Aircraft: ", NamedTextColor.GRAY)
                            .append(Component.text("Boeing 787 [" + ac.getCallsign() + "]", NamedTextColor.AQUA, TextDecoration.BOLD))
                            .append(Component.text(" | Phase: ", NamedTextColor.GRAY))
                            .append(Component.text(AircraftHud.formatPhaseLabel(ac), NamedTextColor.GREEN, TextDecoration.BOLD))
                            .append(Component.text(String.format(" | %.0f %s | ALT Y%.0f", spd, unit, ac.getY()), NamedTextColor.WHITE))
            ));
            body.add(DialogBody.plainMessage(
                    Component.text("Fuel: ", NamedTextColor.GRAY)
                            .append(Component.text(ac.getFuelCount() + " / " + config.getFuelMaxCapacity(),
                                    ac.getFuelCount() > 50 ? NamedTextColor.GREEN : (ac.getFuelCount() > 0 ? NamedTextColor.YELLOW : NamedTextColor.RED)))
                            .append(Component.text(" | THR: " + (int) ac.getThrottlePercent() + "% | PAX: "
                                    + ac.getPassengerCount() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT + " | AP: ", NamedTextColor.GRAY))
                            .append(Component.text(ac.isAutopilotEnabled() ? "ON" : "OFF",
                                    ac.isAutopilotEnabled() ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD))
            ));
            body.add(DialogBody.plainMessage(
                    Component.text("Takeoff: " + takeoffLabel + " | Dest: " + landingLabel + destInfo, NamedTextColor.YELLOW)
            ));
        } else {
            body.add(DialogBody.plainMessage(
                    Component.text("No Boeing 787 nearby. Spawn one below, then right-click its front Cockpit Area to pilot!", NamedTextColor.YELLOW)
            ));
        }

        List<ActionButton> actions = new ArrayList<>();

        if (piloting) {
            actions.add(button(
                    Component.text("Takeoff Roll", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Start ~" + (int) config.getTakeoffMinRunwayDistance() + "m runway takeoff roll", NamedTextColor.GRAY),
                    150,
                    aircraftManager::startTakeoffRoll
            ));
            actions.add(button(
                    Component.text("Landing Approach", NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text("Deploy gear & flaps for ~" + (int) config.getLandingTargetRolloutDistance() + "m runway landing", NamedTextColor.GRAY),
                    150,
                    aircraftManager::startLandingApproach
            ));
            var taxiRwyOpt = aircraftManager.findRelevantRunwayForTaxi(ac);
            String taxiTooltip = taxiRwyOpt
                    .map(r -> String.format("Choose Start or End/Stop side of %s (%.0fm) to auto-taxi to", r.getName(), r.getLength()))
                    .orElse("Choose Start or End/Stop side of your runway to auto-taxi to");
            actions.add(button(
                    Component.text("Auto-Taxi Runway Side", NamedTextColor.YELLOW, TextDecoration.BOLD),
                    Component.text(taxiTooltip, NamedTextColor.GRAY),
                    150,
                    this::openAutoTaxiDialog
            ));
            actions.add(button(
                    Component.text("Autopilot & Flight Plan", NamedTextColor.AQUA, TextDecoration.BOLD),
                    Component.text("Toggle AP, set XYZ, or pick Takeoff & Landing Runways + Sides", NamedTextColor.GRAY),
                    150,
                    this::openAutopilotMenu
            ));
            actions.add(button(
                    Component.text(String.format("Throttle (%.0f%%)", ac.getThrottlePercent()), NamedTextColor.YELLOW, TextDecoration.BOLD),
                    Component.text("Adjust GEnx engine throttle slider & presets", NamedTextColor.GRAY),
                    150,
                    this::openThrottleDialog
            ));
            String gearTag = switch (ac.getGearState()) {
                case DOWN -> ac.isLandingGearBroken() ? "JAMMED DN" : "DOWN";
                case UP -> ac.isLandingGearBroken() ? "JAMMED UP" : "UP";
                case DEPLOYING -> "LOWERING...";
                case RETRACTING -> "RETRACTING...";
            };
            NamedTextColor gearColor = ac.isLandingGearBroken() ? NamedTextColor.RED
                    : (ac.isLandingGearDeployed() ? NamedTextColor.GREEN : (ac.isLandingGearMoving() ? NamedTextColor.YELLOW : NamedTextColor.AQUA));
            actions.add(button(
                    Component.text("Landing Gear: " + gearTag, gearColor, TextDecoration.BOLD),
                    Component.text("Toggle hydraulic landing gear DOWN / UP (also Hotbar Slot 3 Lever)", NamedTextColor.GRAY),
                    150,
                    p -> {
                        aircraftManager.toggleLandingGear(p);
                        openCockpit(p);
                    }
            ));
            String engTag = "L:" + shortEngineTag(ac.getLeftEngineState(), ac.isLeftEngineOnFire())
                    + " R:" + shortEngineTag(ac.getRightEngineState(), ac.isRightEngineOnFire());
            NamedTextColor engColor = (ac.isLeftEngineOnFire() || ac.isRightEngineOnFire() || ac.hasEngineFailure())
                    ? NamedTextColor.RED : (ac.areBothEnginesRunning() ? NamedTextColor.GREEN : NamedTextColor.YELLOW);
            actions.add(button(
                    Component.text("Engines (" + engTag + ")", engColor, TextDecoration.BOLD),
                    Component.text("Start, stop, or toggle Left (ENG 1) & Right (ENG 2) GEnx turbofans", NamedTextColor.GRAY),
                    150,
                    this::openEnginesDialog
            ));
            int errCount = ac.countActiveSystemErrors();
            actions.add(button(
                    Component.text(errCount > 0 ? "Errors (" + errCount + " ACTIVE!)" : "Errors",
                            errCount > 0 ? NamedTextColor.RED : NamedTextColor.DARK_RED, TextDecoration.BOLD),
                    Component.text("Trigger or repair aircraft failures (Engine Fire, Broken Gear, Fuel Leak, AP Fault)", NamedTextColor.GRAY),
                    150,
                    this::openErrorsDialog
            ));
            actions.add(button(
                    Component.text("Abort / Cut Throttle", NamedTextColor.RED),
                    Component.text("Abort ground roll or cut Autopilot & throttle", NamedTextColor.GRAY),
                    150,
                    aircraftManager::abortFlightOperation
            ));
        } else if (ac != null) {
            actions.add(button(
                    Component.text("Enter Cockpit (Pilot)", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Board cockpit & swap hotbar to flight controls", NamedTextColor.GRAY),
                    150,
                    p -> aircraftManager.boardCockpit(p, ac)
            ));
            actions.add(button(
                    Component.text("Board Cabin (" + ac.getPassengerCount() + "/10)", NamedTextColor.AQUA, TextDecoration.BOLD),
                    Component.text("Sit in one of the 10 Dreamliner passenger seats", NamedTextColor.GRAY),
                    150,
                    p -> aircraftManager.boardPassenger(p, ac)
            ));
        }

        if (ac != null) {
            actions.add(button(
                    Component.text("Fuel Tank (" + ac.getFuelCount() + "/" + config.getFuelMaxCapacity() + ")",
                            ac.getFuelCount() > 0 ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("Manage the 25,000-rocket onboard fuel tank (Vanilla Dialog)", NamedTextColor.GRAY),
                    150,
                    this::openFuelDialog
            ));
            actions.add(button(
                    Component.text("Passengers (" + ac.getPassengerCount() + "/10)", NamedTextColor.WHITE),
                    Component.text("View passenger manifest & seats (1A-5B)", NamedTextColor.GRAY),
                    150,
                    this::openPassengersDialog
            ));
        }

        actions.add(button(
                Component.text("Runways & Airports", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD),
                Component.text("Build 3-runway 4km International Airport (BlueMap Preview + Undo/Redo) or manage runways", NamedTextColor.GRAY),
                150,
                this::openRunwaysHubDialog
        ));

        if (ac != null) {
            actions.add(button(
                    Component.text("Flight Status", NamedTextColor.WHITE),
                    Component.text("View full Boeing 787 telemetry & specs", NamedTextColor.GRAY),
                    150,
                    this::openStatusDialog
            ));
        }

        actions.add(button(
                Component.text("Miscellaneous", NamedTextColor.GRAY, TextDecoration.BOLD),
                Component.text("Real Inventory, Spawn/Remove 787, Test GPWS, Push Pack, Reload", NamedTextColor.GRAY),
                150,
                this::openMiscellaneousDialog
        ));

        if (piloting) {
            actions.add(button(
                    Component.text("Leave Cockpit", NamedTextColor.DARK_RED, TextDecoration.BOLD),
                    Component.text("Leave cockpit & restore inventory (only when landed/parked)", NamedTextColor.GRAY),
                    150,
                    p -> aircraftManager.exitAircraft(p, false)
            ));
        }

        boolean cf = HudTheme.useCustomFont(player);
        Component cockpitTitle = HudTheme.icon(cf, HudTheme.GLYPH_787_BADGE, "✈", NamedTextColor.AQUA)
                .append(Component.text("Boeing 787 Glass Cockpit", NamedTextColor.AQUA, TextDecoration.BOLD));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(cockpitTitle)
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions)
                        .columns(2)
                        .exitAction(ActionButton.builder(Component.text("Close", NamedTextColor.GRAY)).width(150).build())
                        .build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 1b. Miscellaneous Folder Dialog (Spawn/Remove 787, GPWS Test, RPM Push, Reload)
    // -------------------------------------------------------------------------

    public void openMiscellaneousDialog(Player player) {
        AircraftsConfig config = plugin.getPluginConfig();
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        List<ActionButton> actions = new ArrayList<>();

        actions.add(button(
                Component.text("Real Inventory (Chest)", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Open your real backed-up game inventory chest menu while piloting", NamedTextColor.GRAY),
                170,
                p -> Bukkit.getScheduler().runTask(plugin, () -> pilotInventoryManager.openRealInventoryChest(p))
        ));

        boolean hudOn = aircraftManager.getScoreboardHud().isHudEnabledFor(player.getUniqueId());
        actions.add(button(
                Component.text("Cockpit HUD: " + (hudOn ? "ON" : "OFF"),
                        hudOn ? NamedTextColor.AQUA : NamedTextColor.GRAY, TextDecoration.BOLD),
                Component.text("Toggle the real-time right-side Glass Cockpit Scoreboard HUD", NamedTextColor.GRAY),
                170,
                p -> {
                    aircraftManager.toggleCockpitHud(p);
                    openMiscellaneousDialog(p);
                }
        ));

        actions.add(button(
                Component.text("Spawn Boeing 787", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Spawn a new Short Boeing 787 at your location", NamedTextColor.GRAY),
                170,
                p -> aircraftManager.spawnBoeing787(p, null)
        ));

        if (ac != null) {
            actions.add(button(
                    Component.text("Remove This 787", NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("Despawn Boeing 787 " + ac.getCallsign(), NamedTextColor.GRAY),
                    170,
                    p -> aircraftManager.removeAircraft(ac, p)
            ));
        }

        actions.add(button(
                Component.text("Test GPWS Alarm", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Test the 'TERRAIN! PULL UP!' voice warning", NamedTextColor.GRAY),
                170,
                p -> AircraftHud.playTestGpwsAlert(p, config)
        ));

        if (player.hasPermission("aircrafts.admin")) {
            actions.add(button(
                    Component.text("Push 787 Pack to RPM", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD),
                    Component.text("Push Aircrafts-Boeing787.zip to ResourcePackManager & reload", NamedTextColor.GRAY),
                    170,
                    p -> {
                        var res = resourcePackInstaller.pushToResourcePackManager(true);
                        p.sendMessage(Component.text("[787 ResourcePack] ", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                                .append(Component.text(res.message(), res.pushed() ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
                    }
            ));
            actions.add(button(
                    Component.text("Reload Config", NamedTextColor.AQUA, TextDecoration.BOLD),
                    Component.text("Reload Aircrafts config.yml", NamedTextColor.GRAY),
                    170,
                    p -> {
                        plugin.reloadPluginConfig();
                        p.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                                .append(Component.text("Configuration reloaded!", NamedTextColor.GREEN)));
                        openMiscellaneousDialog(p);
                    }
            ));
        }

        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Miscellaneous & Tools", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Aircraft management, GPWS testing, ResourcePackManager & config tools.", NamedTextColor.GRAY))))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 1c. Dual Left & Right GEnx Engine Control Panel Dialog
    // -------------------------------------------------------------------------

    public void openEnginesDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        if (ac == null) {
            openCockpit(player);
            return;
        }
        String leftStatus = formatEngineFullStatus(ac.getLeftEngineState(), ac.isLeftEngineOnFire(), ac.getLeftEngineN1());
        String rightStatus = formatEngineFullStatus(ac.getRightEngineState(), ac.isRightEngineOnFire(), ac.getRightEngineN1());
        int thrustPct = (int) Math.round(ac.getEngineThrustMultiplier() * 100.0);

        List<DialogBody> body = List.of(
                DialogBody.plainMessage(Component.text("ENG 1 (Left): ", NamedTextColor.GRAY)
                        .append(Component.text(leftStatus, colorForEngine(ac.getLeftEngineState(), ac.isLeftEngineOnFire()), TextDecoration.BOLD))),
                DialogBody.plainMessage(Component.text("ENG 2 (Right): ", NamedTextColor.GRAY)
                        .append(Component.text(rightStatus, colorForEngine(ac.getRightEngineState(), ac.isRightEngineOnFire()), TextDecoration.BOLD))),
                DialogBody.plainMessage(Component.text("Available Thrust: " + thrustPct + "% | Fuel Tank: "
                        + ac.getFuelCount() + " | Single-engine flight pulls yaw toward dead engine.", NamedTextColor.YELLOW))
        );

        boolean leftActive = ac.isLeftEngineRunning() || ac.getLeftEngineState() == Boeing787Aircraft.EngineState.STARTING;
        boolean rightActive = ac.isRightEngineRunning() || ac.getRightEngineState() == Boeing787Aircraft.EngineState.STARTING;

        List<ActionButton> actions = new ArrayList<>();
        actions.add(button(
                Component.text(leftActive ? "Left Engine (ENG 1): ON → Stop" : "Left Engine (ENG 1): OFF → Start",
                        leftActive ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Toggle Left GEnx turbofan engine", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.controlEngine(p, "left", "toggle");
                    openEnginesDialog(p);
                }
        ));
        actions.add(button(
                Component.text(rightActive ? "Right Engine (ENG 2): ON → Stop" : "Right Engine (ENG 2): OFF → Start",
                        rightActive ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Toggle Right GEnx turbofan engine", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.controlEngine(p, "right", "toggle");
                    openEnginesDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Start Both Engines", NamedTextColor.AQUA, TextDecoration.BOLD),
                Component.text("Spool up Left (ENG 1) & Right (ENG 2) together", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.controlEngine(p, "all", "start");
                    openEnginesDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Shutdown Both Engines", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text("Cut fuel to both Left & Right engines", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.controlEngine(p, "all", "stop");
                    openEnginesDialog(p);
                }
        ));
        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Boeing 787 GEnx Engines", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 1d. Aircraft System Errors / Emergency Failure Simulator Dialog
    // -------------------------------------------------------------------------

    public void openErrorsDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        if (ac == null) {
            openCockpit(player);
            return;
        }
        int activeErrors = ac.countActiveSystemErrors();
        List<DialogBody> body = List.of(
                DialogBody.plainMessage(Component.text(activeErrors == 0
                        ? "All Boeing 787 systems nominal — click any button below to simulate a failure."
                        : "⚠ " + activeErrors + " ACTIVE SYSTEM ERROR(S)! Click again to clear or use Fix All Errors.",
                        activeErrors == 0 ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD))
        );

        List<ActionButton> actions = new ArrayList<>();
        actions.add(button(
                Component.text("Left Engine Fire: " + (ac.isLeftEngineOnFire() ? "ACTIVE!" : "OFF"),
                        ac.isLeftEngineOnFire() ? NamedTextColor.RED : NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Ignite/extinguish Left GEnx (ENG 1) fire with flames, smoke & asymmetric thrust", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "leftfire");
                    openErrorsDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Right Engine Fire: " + (ac.isRightEngineOnFire() ? "ACTIVE!" : "OFF"),
                        ac.isRightEngineOnFire() ? NamedTextColor.RED : NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Ignite/extinguish Right GEnx (ENG 2) fire with flames, smoke & asymmetric thrust", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "rightfire");
                    openErrorsDialog(p);
                }
        ));
        boolean lFail = ac.getLeftEngineState() == Boeing787Aircraft.EngineState.FAILED;
        actions.add(button(
                Component.text("Left Engine Failure: " + (lFail ? "FAILED" : "OK"),
                        lFail ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Fail/repair Left Engine (ENG 1) flameout without fire", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "leftfail");
                    openErrorsDialog(p);
                }
        ));
        boolean rFail = ac.getRightEngineState() == Boeing787Aircraft.EngineState.FAILED;
        actions.add(button(
                Component.text("Right Engine Failure: " + (rFail ? "FAILED" : "OK"),
                        rFail ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Fail/repair Right Engine (ENG 2) flameout without fire", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "rightfail");
                    openErrorsDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Landing Gear Broken: " + (ac.isLandingGearBroken() ? "JAMMED!" : "OK"),
                        ac.isLandingGearBroken() ? NamedTextColor.RED : NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Jam/repair hydraulic landing gear in its current position (UP or DOWN)", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "gear");
                    openErrorsDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Fuel Leak: " + (ac.isFuelLeakActive() ? "LEAKING!" : "OK"),
                        ac.isFuelLeakActive() ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Trigger/seal rapid fuel tank leak (6x fuel drain + belly trail)", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "fuelleak");
                    openErrorsDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Autopilot Fault: " + (ac.isAutopilotBroken() ? "OFFLINE!" : "OK"),
                        ac.isAutopilotBroken() ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Disable/restore Autopilot flight computer (manual flying only)", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "ap");
                    openErrorsDialog(p);
                }
        ));
        actions.add(button(
                Component.text("Fix All Errors", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Extinguish fires, repair hydraulics/engines/AP, and seal fuel leak", NamedTextColor.GRAY),
                175,
                p -> {
                    aircraftManager.triggerSystemError(p, "fix");
                    openErrorsDialog(p);
                }
        ));
        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("⚠ Aircraft System Errors", NamedTextColor.RED, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 1e. Auto-Taxi Runway Side Selector Dialog (Start Side vs End/Stop Side)
    // -------------------------------------------------------------------------

    public void openAutoTaxiDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        if (ac == null) {
            openCockpit(player);
            return;
        }

        var rwyOpt = aircraftManager.findRelevantRunwayForTaxi(ac);
        List<DialogBody> body = new ArrayList<>();
        List<ActionButton> actions = new ArrayList<>();

        if (rwyOpt.isPresent()) {
            SavedRunway rwy = rwyOpt.get();
            var startTarget = AircraftManager.computeRunwaySideTarget(rwy, false, ac.getX(), ac.getZ());
            var endTarget = AircraftManager.computeRunwaySideTarget(rwy, true, ac.getX(), ac.getZ());
            boolean endIsFarther = endTarget.distanceBlocks() >= startTarget.distanceBlocks();

            body.add(DialogBody.plainMessage(Component.text("Runway: " + rwy.getName(), NamedTextColor.AQUA, TextDecoration.BOLD)
                    .append(Component.text(String.format(" (%.0fm | RWY %s / %s)",
                            rwy.getLength(), rwy.getDesignation(false), rwy.getDesignation(true)), NamedTextColor.GRAY))));
            body.add(DialogBody.plainMessage(Component.text("Choose which side of the runway to auto-taxi to. On arrival, your 787 lines up facing down the runway!", NamedTextColor.YELLOW)));

            actions.add(button(
                    Component.text(String.format("Start Side (RWY %s • %.0fm)", startTarget.designation(), startTarget.distanceBlocks()),
                            !endIsFarther ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD),
                    Component.text(String.format("Taxi to Start Block (%.0f, %.0f, %.0f) and line up facing End",
                            startTarget.targetX(), startTarget.targetY(), startTarget.targetZ()), NamedTextColor.GRAY),
                    200,
                    p -> aircraftManager.startAutoTaxiToRunwaySide(p, false)
            ));
            actions.add(button(
                    Component.text(String.format("End / Stop Side (RWY %s • %.0fm)", endTarget.designation(), endTarget.distanceBlocks()),
                            endIsFarther ? NamedTextColor.GREEN : NamedTextColor.AQUA, TextDecoration.BOLD),
                    Component.text(String.format("Taxi to End/Stop Block (%.0f, %.0f, %.0f) and line up facing Start",
                            endTarget.targetX(), endTarget.targetY(), endTarget.targetZ()), NamedTextColor.GRAY),
                    200,
                    p -> aircraftManager.startAutoTaxiToRunwaySide(p, true)
            ));
            actions.add(button(
                    Component.text("Auto-Taxi Farther (Other) Side", NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text("Automatically taxi to whichever end is farther away", NamedTextColor.GRAY),
                    200,
                    aircraftManager::startAutoTaxiToOtherSide
            ));
        } else {
            body.add(DialogBody.plainMessage(Component.text(
                    "No saved runway found nearby! Place Start & End marker blocks (/aircraft block <name>) or select a runway in Autopilot & Flight Plan.",
                    NamedTextColor.YELLOW)));
        }

        if (ac.getPhase() == dev.aircrafts.flight.FlightPhase.TAXIING) {
            actions.add(button(
                    Component.text("Stop Auto-Taxi", NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text("Cancel active auto-taxi and park immediately", NamedTextColor.GRAY),
                    200,
                    aircraftManager::abortFlightOperation
            ));
        }
        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Auto-Taxi Runway Side", NamedTextColor.YELLOW, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    private static String shortEngineTag(Boeing787Aircraft.EngineState state, boolean onFire) {
        if (onFire) return "FIRE";
        return switch (state) {
            case RUNNING -> "ON";
            case STARTING -> "STRT";
            case FAILED -> "FAIL";
            case OFF -> "OFF";
        };
    }

    private static String formatEngineFullStatus(Boeing787Aircraft.EngineState state, boolean onFire, double n1) {
        if (onFire) return "FIRE! (0% N1)";
        return switch (state) {
            case RUNNING -> String.format("RUNNING (%.0f%% N1)", n1);
            case STARTING -> String.format("STARTING (%.0f%% N1)", n1);
            case FAILED -> "FAILED (0% N1)";
            case OFF -> "OFF (0% N1)";
        };
    }

    private static NamedTextColor colorForEngine(Boeing787Aircraft.EngineState state, boolean onFire) {
        if (onFire || state == Boeing787Aircraft.EngineState.FAILED) return NamedTextColor.RED;
        return switch (state) {
            case RUNNING -> NamedTextColor.GREEN;
            case STARTING -> NamedTextColor.YELLOW;
            default -> NamedTextColor.GRAY;
        };
    }

    // -------------------------------------------------------------------------
    // 2. Throttle Slider & Presets Dialog
    // -------------------------------------------------------------------------

    public void openThrottleDialog(Player player) {
        Boeing787Aircraft ac = aircraftManager.getPilotedAircraft(player);
        if (ac == null) {
            player.sendMessage(Component.text("[Cockpit] ", NamedTextColor.RED)
                    .append(Component.text("Enter a Boeing 787 cockpit first!", NamedTextColor.RED)));
            return;
        }
        float current = (float) Math.round(ac.getThrottlePercent());

        ActionButton applyBtn = ActionButton.builder(Component.text("Apply Throttle", NamedTextColor.GREEN, TextDecoration.BOLD))
                .width(150)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        Float val = view.getFloat("throttle");
                        double target = val != null ? val : current;
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            playClickSound(p);
                            aircraftManager.setThrottle(p, target);
                            p.sendMessage(Component.text("[Throttle] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                                    .append(Component.text(String.format("GEnx engines set to %.0f%%.", target), NamedTextColor.WHITE)));
                            openCockpit(p);
                        });
                    }
                }, callbackOptions()))
                .build();

        List<ActionButton> actions = List.of(
                applyBtn,
                button(Component.text("Idle (0%)", NamedTextColor.RED), null, 110, p -> { aircraftManager.setThrottle(p, 0); openThrottleDialog(p); }),
                button(Component.text("Approach (35%)", NamedTextColor.GOLD), null, 110, p -> { aircraftManager.setThrottle(p, 35); openThrottleDialog(p); }),
                button(Component.text("Cruise (75%)", NamedTextColor.AQUA), null, 110, p -> { aircraftManager.setThrottle(p, 75); openThrottleDialog(p); }),
                button(Component.text("TOGA (100%)", NamedTextColor.GREEN, TextDecoration.BOLD), null, 110, p -> { aircraftManager.setThrottle(p, 100); openThrottleDialog(p); }),
                backButton("Back to Cockpit", this::openCockpit)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Engine Throttle Control", NamedTextColor.YELLOW, TextDecoration.BOLD))
                        .body(List.of(DialogBody.plainMessage(
                                Component.text(String.format("Current Throttle: %.0f%% | Fuel: %d",
                                        ac.getThrottlePercent(), ac.getFuelCount()), NamedTextColor.WHITE))))
                        .inputs(List.of(
                                DialogInput.numberRange("throttle", Component.text("Throttle (%)", NamedTextColor.AQUA), 0.0f, 100.0f)
                                        .initial(current)
                                        .step(5.0f)
                                        .width(240)
                                        .build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 3. Onboard Fuel Tank Dialog (Supports up to 25,000 Firework Rockets — Zero Chest Menus!)
    // -------------------------------------------------------------------------

    public void openFuelDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        if (ac == null) {
            player.sendMessage(Component.text("[Fuel] ", NamedTextColor.RED)
                    .append(Component.text("Stand near or sit inside a Boeing 787 to manage its fuel tank!", NamedTextColor.RED)));
            return;
        }
        AircraftsConfig config = plugin.getPluginConfig();
        int maxCap = config.getFuelMaxCapacity();
        int tank = ac.getFuelCount();
        boolean inHotbarSwap = pilotInventoryManager.isInPilotHotbarMode(player.getUniqueId());
        int invOil = inHotbarSwap ? 0 : countInventoryFuel(player);
        boolean canInstantRefuel = player.getGameMode() == GameMode.CREATIVE || player.hasPermission("aircrafts.admin");

        double ratio = (double) tank / Math.max(1, maxCap);
        List<DialogBody> body = List.of(
                DialogBody.plainMessage(
                        Component.text("Boeing 787 [" + ac.getCallsign() + "] Fuel Tank: ", NamedTextColor.GRAY)
                                .append(Component.text(tank + " / " + maxCap + " oil ",
                                        tank > 50 ? NamedTextColor.GREEN : (tank > 0 ? NamedTextColor.YELLOW : NamedTextColor.RED), TextDecoration.BOLD))
                                .append(Component.text(FlightMath.progressBar(ratio, 14), NamedTextColor.AQUA))
                ),
                DialogBody.plainMessage(
                        Component.text(inHotbarSwap
                                        ? "Tip: Leave cockpit & hold Aviation Oil Fuel (or craft: 1 Coal center + 4 Water Buckets around it) to load fuel!"
                                        : ("Aviation Oil Fuel in your inventory: " + invOil + " (or right-click plane while holding Oil Fuel!)"),
                                NamedTextColor.YELLOW)
                )
        );

        List<ActionButton> actions = new ArrayList<>();
        if (!inHotbarSwap) {
            actions.add(button(Component.text("Load +64 Oil Fuel", NamedTextColor.GREEN), null, 150, p -> {
                int loaded = transferInventoryToTank(p, ac, 64, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Loaded " + loaded + " Oil Fuel -> Tank: " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
                openFuelDialog(p);
            }));
            actions.add(button(Component.text("Load +512 Oil Fuel", NamedTextColor.GREEN, TextDecoration.BOLD), null, 150, p -> {
                int loaded = transferInventoryToTank(p, ac, 512, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Loaded " + loaded + " Oil Fuel -> Tank: " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
                openFuelDialog(p);
            }));
            actions.add(button(Component.text("Load ALL Oil Fuel", NamedTextColor.AQUA, TextDecoration.BOLD), null, 150, p -> {
                int loaded = transferInventoryToTank(p, ac, maxCap, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Loaded " + loaded + " Oil Fuel -> Tank: " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
                openFuelDialog(p);
            }));
            actions.add(button(Component.text("Unload -64 Oil Fuel", NamedTextColor.GOLD), null, 150, p -> {
                int unloaded = transferTankToInventory(p, ac, 64);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                        .append(Component.text("Unloaded " + unloaded + " Oil Fuel -> Tank: " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
                openFuelDialog(p);
            }));
        }

        if (canInstantRefuel) {
            actions.add(button(Component.text("Refuel +1,000 (Ground Crew)", NamedTextColor.AQUA), null, 150, p -> {
                int added = ac.addFuel(1000, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                        .append(Component.text("Ground crew added " + added + " fuel -> " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
                openFuelDialog(p);
            }));
            actions.add(button(Component.text("Fill Tank FULL (" + maxCap + ")", NamedTextColor.GREEN, TextDecoration.BOLD), null, 150, p -> {
                ac.setFuelCount(maxCap, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                        .append(Component.text("Tank filled to maximum capacity: " + maxCap + "/" + maxCap + "!", NamedTextColor.GREEN)));
                openFuelDialog(p);
            }));
            actions.add(button(Component.text("Drain Tank (0)", NamedTextColor.RED), null, 150, p -> {
                ac.setFuelCount(0, maxCap);
                p.sendMessage(Component.text("[Fuel] ", NamedTextColor.RED)
                        .append(Component.text("Fuel tank drained to 0.", NamedTextColor.YELLOW)));
                openFuelDialog(p);
            }));
        }

        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Boeing 787 Fuel Tank (Max " + maxCap + ")", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 4. Autopilot & Flight Plan Menu (XYZ + Dual Takeoff & Landing Runways + Sides)
    // -------------------------------------------------------------------------

    public void openAutopilotMenu(Player player) {
        Boeing787Aircraft ac = aircraftManager.getPilotedAircraft(player);
        if (ac == null) {
            player.sendMessage(Component.text("[Autopilot] ", NamedTextColor.RED)
                    .append(Component.text("Enter the Boeing 787 cockpit first!", NamedTextColor.RED)));
            return;
        }
        AircraftsConfig config = plugin.getPluginConfig();
        String takeoffLabel = formatRunwayLabel(ac.getSelectedTakeoffRunwayName(), ac.isSelectedTakeoffRunwayReverse(), "Auto");
        String landingLabel = ac.getDestinationRunwayName() != null
                ? formatRunwayLabel(ac.getDestinationRunwayName(), ac.isDestinationRunwayReverse(), "None")
                : (ac.isAutopilotTargetSet()
                ? String.format("XYZ (%.0f, %.0f, %.0f)", ac.getAutopilotTargetX(), ac.getAutopilotTargetY(), ac.getAutopilotTargetZ())
                : "Not Set");

        List<DialogBody> body = List.of(
                DialogBody.plainMessage(
                        Component.text("Autopilot: ", NamedTextColor.GRAY)
                                .append(Component.text(ac.isAutopilotEnabled() ? "ENGAGED" : "DISENGAGED",
                                        ac.isAutopilotEnabled() ? NamedTextColor.GREEN : NamedTextColor.RED, TextDecoration.BOLD))
                                .append(Component.text(" | Cruise Y" + (int) config.getAutopilotCruiseAltitudeY(), NamedTextColor.AQUA))
                ),
                DialogBody.plainMessage(Component.text("Takeoff Runway: " + takeoffLabel, NamedTextColor.GREEN)),
                DialogBody.plainMessage(Component.text("Landing Target: " + landingLabel, NamedTextColor.YELLOW))
        );

        List<ActionButton> actions = List.of(
                button(Component.text(ac.isAutopilotEnabled() ? "Disengage Autopilot" : "Engage Autopilot",
                        ac.isAutopilotEnabled() ? NamedTextColor.RED : NamedTextColor.GREEN, TextDecoration.BOLD),
                        null, 150, p -> { aircraftManager.toggleAutopilot(p); openAutopilotMenu(p); }),
                button(Component.text("Enter XYZ Destination", NamedTextColor.AQUA, TextDecoration.BOLD),
                        null, 150, this::openXyzInputDialog),
                button(Component.text("Select Takeoff Runway", NamedTextColor.GREEN),
                        Component.text("Pick Takeoff Runway & Side (Normal / Reverse)", NamedTextColor.GRAY),
                        150, p -> openRunwaySelectorDialog(p, SelectorMode.TAKEOFF)),
                button(Component.text("Select Landing Runway", NamedTextColor.GOLD),
                        Component.text("Pick Landing Runway & Side for 1400m Straight-In ILS Autoland", NamedTextColor.GRAY),
                        150, p -> openRunwaySelectorDialog(p, SelectorMode.LANDING)),
                button(Component.text("3D Route Circles: " + (ac.isRouteRingsEnabled() ? "ON" : "OFF"),
                        ac.isRouteRingsEnabled() ? NamedTextColor.GREEN : NamedTextColor.GRAY, TextDecoration.BOLD),
                        Component.text("Toggle 3D sky navigation circles showing the recommended route", NamedTextColor.GRAY),
                        150, p -> {
                            ac.setRouteRingsEnabled(!ac.isRouteRingsEnabled());
                            p.sendMessage(Component.text("[Navigation] 3D route circles "
                                    + (ac.isRouteRingsEnabled() ? "ENABLED" : "DISABLED") + ".", NamedTextColor.AQUA));
                            openAutopilotMenu(p);
                        }),
                button(Component.text("Clear Destination", NamedTextColor.RED),
                        null, 150, p -> {
                            ac.clearAutopilotTarget();
                            p.sendMessage(Component.text("[Autopilot] Destination cleared.", NamedTextColor.YELLOW));
                            openAutopilotMenu(p);
                        }),
                backButton("Back to Cockpit", this::openCockpit)
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Autopilot & Flight Plan", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(2).build()));

        player.showDialog(dialog);
    }

    public void openXyzInputDialog(Player player) {
        Boeing787Aircraft ac = aircraftManager.getPilotedAircraft(player);
        if (ac == null) return;

        String initX = ac.isAutopilotTargetSet() ? String.valueOf(Math.round(ac.getAutopilotTargetX())) : String.valueOf(Math.round(ac.getX()));
        String initY = ac.isAutopilotTargetSet() ? String.valueOf(Math.round(ac.getAutopilotTargetY())) : String.valueOf(Math.round(ac.getY()));
        String initZ = ac.isAutopilotTargetSet() ? String.valueOf(Math.round(ac.getAutopilotTargetZ())) : String.valueOf(Math.round(ac.getZ() + 2000));

        ActionButton saveAndEngage = ActionButton.builder(Component.text("Set & Engage AP", NamedTextColor.GREEN, TextDecoration.BOLD))
                .width(150)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String sx = view.getText("x");
                        String sy = view.getText("y");
                        String sz = view.getText("z");
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            try {
                                double x = Double.parseDouble(sx.trim());
                                double y = Double.parseDouble(sy.trim());
                                double z = Double.parseDouble(sz.trim());
                                aircraftManager.setAutopilotDestinationXyz(p, x, y, z, true);
                                openAutopilotMenu(p);
                            } catch (Exception ex) {
                                p.sendMessage(Component.text("[Autopilot] Invalid XYZ numbers.", NamedTextColor.RED));
                            }
                        });
                    }
                }, callbackOptions()))
                .build();

        ActionButton saveStandby = ActionButton.builder(Component.text("Set Destination Only", NamedTextColor.YELLOW))
                .width(150)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String sx = view.getText("x");
                        String sy = view.getText("y");
                        String sz = view.getText("z");
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            try {
                                double x = Double.parseDouble(sx.trim());
                                double y = Double.parseDouble(sy.trim());
                                double z = Double.parseDouble(sz.trim());
                                aircraftManager.setAutopilotDestinationXyz(p, x, y, z, false);
                                openAutopilotMenu(p);
                            } catch (Exception ex) {
                                p.sendMessage(Component.text("[Autopilot] Invalid XYZ numbers.", NamedTextColor.RED));
                            }
                        });
                    }
                }, callbackOptions()))
                .build();

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Enter Destination XYZ", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .inputs(List.of(
                                DialogInput.text("x", Component.text("Target X", NamedTextColor.WHITE)).initial(initX).build(),
                                DialogInput.text("y", Component.text("Target Y", NamedTextColor.WHITE)).initial(initY).build(),
                                DialogInput.text("z", Component.text("Target Z", NamedTextColor.WHITE)).initial(initZ).build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(List.of(saveAndEngage, saveStandby, backButton("Back", this::openAutopilotMenu)))
                        .columns(2).build()));

        player.showDialog(dialog);
    }

    public void openRunwaySelectorDialog(Player player, SelectorMode mode) {
        String worldName = player.getWorld().getName();
        List<SavedRunway> list = mode == SelectorMode.TAKEOFF
                ? runwayRegistry.getTakeoffRunwaysInWorld(worldName)
                : runwayRegistry.getLandingRunwaysInWorld(worldName);

        List<ActionButton> actions = new ArrayList<>();
        for (SavedRunway rwy : list) {
            actions.add(button(
                    Component.text(rwy.getName() + " (" + Math.round(rwy.getLength()) + "m)", NamedTextColor.AQUA, TextDecoration.BOLD),
                    Component.text("RWY " + rwy.getDesignation(false) + " / " + rwy.getDesignation(true)
                            + " • " + rwy.getType().getDisplayName(), NamedTextColor.GRAY),
                    200,
                    p -> openRunwaySideDialog(p, rwy, mode)
            ));
        }
        actions.add(backButton("Back", this::openAutopilotMenu));

        String title = mode == SelectorMode.TAKEOFF ? "Select Takeoff Runway" : "Select Landing Runway";
        List<DialogBody> body = list.isEmpty()
                ? List.of(DialogBody.plainMessage(Component.text("No complete saved runways in this world yet! Use Runways & Blocks -> Get Runway Blocks.", NamedTextColor.YELLOW)))
                : List.of(DialogBody.plainMessage(Component.text("Pick a runway to choose its departure/approach side:", NamedTextColor.GRAY)));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text(title, NamedTextColor.AQUA, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openRunwaySideDialog(Player player, SavedRunway rwy, SelectorMode mode) {
        String normalDes = rwy.getDesignation(false);
        String revDes = rwy.getDesignation(true);

        List<ActionButton> actions = List.of(
                button(Component.text("Side A: Start -> End (RWY " + normalDes + ")", NamedTextColor.GREEN, TextDecoration.BOLD),
                        Component.text(String.format("Entry: %.0f, %.0f, %.0f", rwy.getEntryX(false), rwy.getEntryY(false), rwy.getEntryZ(false)), NamedTextColor.GRAY),
                        240,
                        p -> {
                            if (mode == SelectorMode.TAKEOFF) {
                                aircraftManager.selectTakeoffRunway(p, rwy, false);
                            } else {
                                aircraftManager.selectLandingRunway(p, rwy, false, true);
                            }
                            openAutopilotMenu(p);
                        }),
                button(Component.text("Side B: End -> Start (RWY " + revDes + ")", NamedTextColor.GOLD, TextDecoration.BOLD),
                        Component.text(String.format("Entry: %.0f, %.0f, %.0f", rwy.getEntryX(true), rwy.getEntryY(true), rwy.getEntryZ(true)), NamedTextColor.GRAY),
                        240,
                        p -> {
                            if (mode == SelectorMode.TAKEOFF) {
                                aircraftManager.selectTakeoffRunway(p, rwy, true);
                            } else {
                                aircraftManager.selectLandingRunway(p, rwy, true, true);
                            }
                            openAutopilotMenu(p);
                        }),
                backButton("Back", p -> openRunwaySelectorDialog(p, mode))
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Choose Runway Side: " + rwy.getName(), NamedTextColor.AQUA, TextDecoration.BOLD))
                        .body(List.of(DialogBody.plainMessage(
                                Component.text(String.format("Length: %.0fm | Type: %s", rwy.getLength(), rwy.getType().getDisplayName()), NamedTextColor.YELLOW))))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 5. Passengers Dialog (10 Passenger Seats: 1A-5B)
    // -------------------------------------------------------------------------

    public void openPassengersDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        if (ac == null) return;

        List<Player> pax = ac.getPassengers();
        Player pilot = ac.getPilot();
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < pax.size(); i++) {
            if (i > 0) names.append(", ");
            names.append(pax.get(i).getName());
        }

        List<DialogBody> body = List.of(
                DialogBody.plainMessage(Component.text("Pilot: " + (pilot != null ? pilot.getName() : "Empty"), NamedTextColor.AQUA)),
                DialogBody.plainMessage(Component.text("Passengers (" + pax.size() + "/" + AircraftSeatLayout.PASSENGER_SEAT_COUNT + "): "
                        + (pax.isEmpty() ? "None" : names), NamedTextColor.WHITE))
        );

        List<ActionButton> actions = new ArrayList<>();
        if (ac.isPilot(player) && !pax.isEmpty()) {
            actions.add(button(Component.text("Disembark All Passengers", NamedTextColor.RED), null, 180, p -> {
                for (Player passenger : List.copyOf(ac.getPassengers())) {
                    aircraftManager.exitAircraft(passenger, true);
                }
                openPassengersDialog(p);
            }));
        }
        actions.add(backButton("Back to Cockpit", this::openCockpit));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Boeing 787 Cabin Manifest", NamedTextColor.AQUA, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 6. Runways Hub, Runway Block Builder & 2000m Runway Builder Dialogs
    // -------------------------------------------------------------------------

    public void openRunwaysHubDialog(Player player) {
        List<ActionButton> actions = new ArrayList<>();
        AirportLayout pending = airportBuilder.getPendingPreview(player.getUniqueId());
        actions.add(button(
                Component.text(pending != null ? "Airport Preview Ready (" + pending.getAirportName() + ")" : "Build Full Airport (3x 4km Runways)",
                        NamedTextColor.AQUA, TextDecoration.BOLD),
                Component.text("Preview on BlueMap, choose clearing mountains above, build 3x 4km runways + Terminal + ATC Tower + Hangars, Undo/Redo", NamedTextColor.GRAY),
                220,
                this::openAirportBuilderDialog
        ));
        actions.add(button(
                Component.text("Get Runway Start/End Blocks", NamedTextColor.GREEN, TextDecoration.BOLD),
                Component.text("Receive named Start & End marker blocks", NamedTextColor.GRAY),
                220,
                this::openGetRunwayBlocksDialog
        ));
        actions.add(button(
                Component.text("Build 2.5km Straight Runway", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Generate a realistic 2500x35 widebody ICAO runway ahead of you", NamedTextColor.GRAY),
                220,
                this::openBuildRunwayDialog
        ));
        int undoCount = runwayBuilder.getUndoCount(player.getUniqueId());
        actions.add(button(
                Component.text("Undo Runway Build" + (undoCount > 0 ? " (" + undoCount + ")" : ""), NamedTextColor.YELLOW, TextDecoration.BOLD),
                Component.text("Unbuild last runway and restore all affected terrain & blocks", NamedTextColor.GRAY),
                220,
                p -> {
                    if (!p.hasPermission("aircrafts.runway.build")) {
                        p.sendMessage(Component.text("[Runway Undo] No permission (aircrafts.runway.build).", NamedTextColor.RED));
                        return;
                    }
                    runwayBuilder.undoLastBuild(p);
                }
        ));
        actions.add(button(
                Component.text("Cancel Runway Build", NamedTextColor.RED),
                null,
                220,
                runwayBuilder::cancelBuild
        ));
        actions.add(backButton("Back to Cockpit", this::openCockpit));

        boolean cf = HudTheme.useCustomFont(player);
        Component title = HudTheme.icon(cf, HudTheme.GLYPH_AIRPORT, "✈", NamedTextColor.LIGHT_PURPLE)
                .append(Component.text("Airports, Runways & Marker Blocks", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title)
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Saved Runways: " + runwayRegistry.getAllRunways().size(), NamedTextColor.WHITE))))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openAirportBuilderDialog(Player player) {
        if (airportBuilder.getPendingPreview(player.getUniqueId()) != null) {
            openAirportConfirmDialog(player);
            return;
        }
        openAirportSetupDialog(player);
    }

    public void openAirportSetupDialog(Player player) {
        List<SingleOptionDialogInput.OptionEntry> clearOptions = List.of(
                SingleOptionDialogInput.OptionEntry.create("YES", Component.text("YES — Clear Mountains/Blocks Above"), true),
                SingleOptionDialogInput.OptionEntry.create("NO", Component.text("NO — Standard Clearance Only"), false)
        );

        ActionButton previewBtn = ActionButton.builder(Component.text("Show BlueMap Preview", NamedTextColor.AQUA, TextDecoration.BOLD))
                .width(200)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String name = view.getText("airport_name");
                        String clearOpt = view.getText("clear_above");
                        boolean clearAbove = !"NO".equalsIgnoreCase(clearOpt);
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!p.hasPermission("aircrafts.runway.build")) {
                                p.sendMessage(Component.text("[Airport] No permission (aircrafts.runway.build).", NamedTextColor.RED));
                                return;
                            }
                            AirportLayout layout = airportBuilder.previewAirport(p, name, clearAbove);
                            if (layout != null) {
                                openAirportConfirmDialog(p);
                            }
                        });
                    }
                }, callbackOptions()))
                .build();

        int undoCount = airportBuilder.getUndoCount(player.getUniqueId());
        int redoCount = airportBuilder.getRedoCount(player.getUniqueId());

        List<ActionButton> actions = new ArrayList<>();
        actions.add(previewBtn);
        if (undoCount > 0) {
            actions.add(button(
                    Component.text("Undo Last Airport (" + undoCount + ")", NamedTextColor.GOLD, TextDecoration.BOLD),
                    Component.text("Restore every original block (including cleared mountains) & unregister its 3 runways", NamedTextColor.GRAY),
                    200,
                    p -> airportBuilder.undoLastAirport(p)
            ));
        }
        if (redoCount > 0) {
            actions.add(button(
                    Component.text("Redo Airport (" + redoCount + ")", NamedTextColor.GREEN, TextDecoration.BOLD),
                    Component.text("Re-apply the undone airport & re-register all 3 runways", NamedTextColor.GRAY),
                    200,
                    p -> airportBuilder.redoLastAirport(p)
            ));
        }
        if (airportBuilder.hasActiveJob(player.getUniqueId())) {
            actions.add(button(
                    Component.text("Cancel Active Airport Build", NamedTextColor.RED, TextDecoration.BOLD),
                    null,
                    200,
                    p -> airportBuilder.cancelActiveOrPreview(p)
            ));
        }
        actions.add(backButton("Back to Runways", this::openRunwaysHubDialog));

        boolean cf = HudTheme.useCustomFont(player);
        Component title = HudTheme.icon(cf, HudTheme.GLYPH_AIRPORT, "✈", NamedTextColor.AQUA)
                .append(Component.text("International Airport Builder (3x 4km)", NamedTextColor.AQUA, TextDecoration.BOLD));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title)
                        .body(List.of(
                                DialogBody.plainMessage(Component.text("Designs a complete International Airport: 3x 4,000m runways (2 parallel + 1 crosswind), Grand Terminal + 6 Jetbridges, 48m ATC Tower, 2 Hangars, Apron, Taxiways, Fuel Farm & Fire Station.", NamedTextColor.WHITE)),
                                DialogBody.plainMessage(Component.text("Step 1: Preview footprint on BlueMap (works even when live aircraft tracking is OFF). Step 2: Confirm to build!", NamedTextColor.YELLOW))
                        ))
                        .inputs(List.of(
                                DialogInput.text("airport_name", Component.text("Airport Name (used to auto-register 3 runways)", NamedTextColor.WHITE))
                                        .initial("Intl Airport").build(),
                                DialogInput.singleOption("clear_above", Component.text("Remove Overhead / Mountain Blocks?", NamedTextColor.WHITE), clearOptions).build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openAirportConfirmDialog(Player player) {
        AirportLayout layout = airportBuilder.getPendingPreview(player.getUniqueId());
        if (layout == null) {
            openAirportSetupDialog(player);
            return;
        }
        boolean bmLive = plugin.getBlueMapBridge() != null && plugin.getBlueMapBridge().isBlueMapAvailable();

        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(
                Component.text("Airport: ", NamedTextColor.GRAY)
                        .append(Component.text(layout.getAirportName(), NamedTextColor.GOLD, TextDecoration.BOLD))
                        .append(Component.text(" │ Heading: " + layout.getHeading().name() + " │ Y=" + layout.getDeckY(), NamedTextColor.AQUA))
        ));
        body.add(DialogBody.plainMessage(
                Component.text("Clear Mountains / Overhead Blocks: ", NamedTextColor.GRAY)
                        .append(Component.text(layout.isClearAbove() ? "YES (Carves overhead terrain)" : "NO (Standard clearance)",
                                layout.isClearAbove() ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD))
        ));
        body.add(DialogBody.plainMessage(
                Component.text("BlueMap Preview: ", NamedTextColor.GRAY)
                        .append(Component.text(bmLive ? "LIVE ON BLUEMAP — Inspect placement now!" : "Coordinates listed in chat",
                                bmLive ? NamedTextColor.GREEN : NamedTextColor.YELLOW, TextDecoration.BOLD))
        ));
        for (AirportLayout.AirportRunwaySpec r : layout.getRunways()) {
            body.add(DialogBody.plainMessage(
                    Component.text("  • " + r.registeredName() + " (4,000m)", NamedTextColor.WHITE)
            ));
        }

        List<ActionButton> actions = List.of(
                button(Component.text("CONFIRM & BUILD AIRPORT", NamedTextColor.GREEN, TextDecoration.BOLD),
                        Component.text("Clear preview markers, start building, and auto-register all 3 runways", NamedTextColor.GRAY),
                        220,
                        p -> airportBuilder.confirmBuild(p)),
                button(Component.text("Cancel Preview (Remove BlueMap Markers)", NamedTextColor.RED, TextDecoration.BOLD),
                        null,
                        220,
                        p -> {
                            airportBuilder.cancelPreview(p);
                            openAirportSetupDialog(p);
                        }),
                button(Component.text("Change Name / Settings", NamedTextColor.YELLOW),
                        null,
                        220,
                        this::openAirportSetupDialog)
        );

        boolean cf = HudTheme.useCustomFont(player);
        Component title = HudTheme.icon(cf, HudTheme.GLYPH_AIRPORT, "✈", NamedTextColor.GOLD)
                .append(Component.text("Confirm Airport Placement", NamedTextColor.GOLD, TextDecoration.BOLD));

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(title)
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(actions).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openGetRunwayBlocksDialog(Player player) {
        String defaultName = runwayRegistry.nextDefaultRunwayName();
        List<SingleOptionDialogInput.OptionEntry> roleOptions = List.of(
                SingleOptionDialogInput.OptionEntry.create("BOTH", Component.text("Takeoff & Landing"), true),
                SingleOptionDialogInput.OptionEntry.create("TAKEOFF", Component.text("Takeoff Only"), false),
                SingleOptionDialogInput.OptionEntry.create("LANDING", Component.text("Landing Only"), false)
        );

        ActionButton giveBtn = ActionButton.builder(Component.text("Give Start & End Blocks", NamedTextColor.GREEN, TextDecoration.BOLD))
                .width(180)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String name = view.getText("name");
                        String roleStr = view.getText("role");
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (pilotInventoryManager.isInPilotHotbarMode(p.getUniqueId())) {
                                p.sendMessage(Component.text("[Runway Blocks] ", NamedTextColor.YELLOW)
                                        .append(Component.text("Exit the cockpit first so the blocks go into your real inventory!", NamedTextColor.YELLOW)));
                                return;
                            }
                            runwayRegistry.giveRunwayBlockPair(p, name, RunwayType.parseOrDefault(roleStr, RunwayType.BOTH));
                        });
                    }
                }, callbackOptions()))
                .build();

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Create Runway Marker Blocks", NamedTextColor.GREEN, TextDecoration.BOLD))
                        .inputs(List.of(
                                DialogInput.text("name", Component.text("Runway Name", NamedTextColor.WHITE)).initial(defaultName).build(),
                                DialogInput.singleOption("role", Component.text("Runway Role", NamedTextColor.WHITE), roleOptions).build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(List.of(giveBtn, backButton("Back", this::openRunwaysHubDialog))).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openBuildRunwayDialog(Player player) {
        ActionButton buildBtn = ActionButton.builder(Component.text("Start Building Runway", NamedTextColor.GOLD, TextDecoration.BOLD))
                .width(180)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String lenStr = view.getText("length");
                        String widStr = view.getText("width");
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!p.hasPermission("aircrafts.runway.build")) {
                                p.sendMessage(Component.text("[Runway] No permission (aircrafts.runway.build).", NamedTextColor.RED));
                                return;
                            }
                            try {
                                int len = Integer.parseInt(lenStr.trim());
                                int wid = Integer.parseInt(widStr.trim());
                                runwayBuilder.startBuild(p, len, wid);
                            } catch (Exception ex) {
                                p.sendMessage(Component.text("[Runway] Invalid length/width numbers.", NamedTextColor.RED));
                            }
                        });
                    }
                }, callbackOptions()))
                .build();

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Build Realistic Runway", NamedTextColor.GOLD, TextDecoration.BOLD))
                        .body(List.of(DialogBody.plainMessage(
                                Component.text("Builds a straight ICAO runway in the direction you are facing.", NamedTextColor.GRAY))))
                        .inputs(List.of(
                                DialogInput.text("length", Component.text("Length (100-5000)", NamedTextColor.WHITE))
                                        .initial(String.valueOf(RunwayPattern.DEFAULT_LENGTH)).build(),
                                DialogInput.text("width", Component.text("Width (11-65)", NamedTextColor.WHITE))
                                        .initial(String.valueOf(RunwayPattern.DEFAULT_WIDTH)).build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(List.of(buildBtn, backButton("Back", this::openRunwaysHubDialog))).columns(1).build()));

        player.showDialog(dialog);
    }

    public void openRenameRunwayDialog(Player player, SavedRunway rwy) {
        List<SingleOptionDialogInput.OptionEntry> roleOptions = List.of(
                SingleOptionDialogInput.OptionEntry.create("BOTH", Component.text("Takeoff & Landing"), rwy.getType() == RunwayType.BOTH),
                SingleOptionDialogInput.OptionEntry.create("TAKEOFF", Component.text("Takeoff Only"), rwy.getType() == RunwayType.TAKEOFF),
                SingleOptionDialogInput.OptionEntry.create("LANDING", Component.text("Landing Only"), rwy.getType() == RunwayType.LANDING)
        );

        ActionButton saveBtn = ActionButton.builder(Component.text("Save Runway Settings", NamedTextColor.GREEN, TextDecoration.BOLD))
                .width(180)
                .action(DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        String newName = view.getText("name");
                        String newRole = view.getText("role");
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            String activeName = rwy.getName();
                            if (newName != null && !newName.isBlank() && !newName.trim().equals(rwy.getName())) {
                                if (runwayRegistry.renameRunway(rwy.getName(), newName.trim())) {
                                    activeName = newName.trim();
                                }
                            }
                            runwayRegistry.setRunwayType(activeName, RunwayType.parseOrDefault(newRole, rwy.getType()));
                            p.sendMessage(Component.text("[Runway] Updated runway '" + activeName + "'.", NamedTextColor.GREEN));
                        });
                    }
                }, callbackOptions()))
                .build();

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Configure Runway: " + rwy.getName(), NamedTextColor.AQUA, TextDecoration.BOLD))
                        .inputs(List.of(
                                DialogInput.text("name", Component.text("Runway Name", NamedTextColor.WHITE)).initial(rwy.getName()).build(),
                                DialogInput.singleOption("role", Component.text("Runway Role", NamedTextColor.WHITE), roleOptions).build()
                        ))
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(List.of(saveBtn)).columns(1).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // 7. Flight Status Dialog
    // -------------------------------------------------------------------------

    public void openStatusDialog(Player player) {
        Boeing787Aircraft ac = resolveTargetAircraft(player);
        AircraftsConfig config = plugin.getPluginConfig();
        if (ac == null) {
            openCockpit(player);
            return;
        }
        String unit = FlightMath.unitLabel(config.getSpeedUnit());
        double spd = FlightMath.convertSpeed(ac.getCurrentSpeedBps(), config.getSpeedUnit());

        List<DialogBody> body = List.of(
                DialogBody.plainMessage(Component.text("Boeing 787 [" + ac.getCallsign() + "] Owner: " + ac.getOwnerName(), NamedTextColor.AQUA, TextDecoration.BOLD)),
                DialogBody.plainMessage(Component.text(String.format("Position: %.1f, %.1f, %.1f | Yaw %.0f° Pitch %.0f° Roll %.0f°",
                        ac.getX(), ac.getY(), ac.getZ(), ac.getYaw(), FlightMath.toAviationPitchDeg(ac.getPitch()), ac.getRoll()), NamedTextColor.WHITE)),
                DialogBody.plainMessage(Component.text(String.format("Speed: %.1f %s | Throttle: %.0f%% | Gear: %s",
                        spd, unit, ac.getThrottlePercent(), ac.isLandingGearDeployed() ? "DOWN" : "UP"), NamedTextColor.YELLOW)),
                DialogBody.plainMessage(Component.text(String.format("Fuel Tank: %d / %d | Seats: %d Pilot + %d / %d Passengers",
                        ac.getFuelCount(), config.getFuelMaxCapacity(), ac.getPilot() != null ? 1 : 0,
                        ac.getPassengerCount(), AircraftSeatLayout.PASSENGER_SEAT_COUNT), NamedTextColor.GREEN)),
                DialogBody.plainMessage(Component.text(String.format("Runway Requirements: Takeoff ~%.0fm | Landing ~%.0fm | AP Cruise Y%.0f",
                        config.getTakeoffMinRunwayDistance(), config.getLandingTargetRolloutDistance(), config.getAutopilotCruiseAltitudeY()), NamedTextColor.GRAY))
        );

        Dialog dialog = Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Boeing 787 Telemetry & Specs", NamedTextColor.WHITE, TextDecoration.BOLD))
                        .body(body)
                        .canCloseWithEscape(true)
                        .build())
                .type(DialogType.multiAction(List.of(backButton("Back to Cockpit", this::openCockpit))).columns(1).build()));

        player.showDialog(dialog);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private int countInventoryFuel(Player player) {
        int total = 0;
        for (ItemStack is : player.getInventory().getStorageContents()) {
            if (isFuelStack(is)) {
                total += is.getAmount();
            }
        }
        return total;
    }

    private boolean isFuelStack(ItemStack stack) {
        return stack != null && !stack.getType().isAir()
                && (oilFuelManager.isOilFuel(stack) || stack.getType() == Material.FIREWORK_ROCKET);
    }

    public int transferInventoryToTank(Player player, Boeing787Aircraft ac, int maxToLoad, int tankCapacity) {
        int space = Math.max(0, tankCapacity - ac.getFuelCount());
        int wanted = Math.min(space, maxToLoad);
        if (wanted <= 0) return 0;

        PlayerInventory inv = player.getInventory();
        int loaded = 0;
        for (int slot = 0; slot < 36 && loaded < wanted; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (!isFuelStack(stack)) continue;
            int take = Math.min(stack.getAmount(), wanted - loaded);
            if (take >= stack.getAmount()) {
                inv.setItem(slot, null);
            } else {
                stack.setAmount(stack.getAmount() - take);
            }
            loaded += take;
        }
        ac.addFuel(loaded, tankCapacity);
        aircraftManager.saveAllAircrafts();
        return loaded;
    }

    public int transferTankToInventory(Player player, Boeing787Aircraft ac, int maxToUnload) {
        int available = Math.min(ac.getFuelCount(), maxToUnload);
        if (available <= 0) return 0;

        int remaining = available;
        PlayerInventory inv = player.getInventory();
        int given = 0;
        while (remaining > 0) {
            int batch = Math.min(64, remaining);
            Map<Integer, ItemStack> overflow = inv.addItem(oilFuelManager.createOilFuelItem(batch));
            int notFit = overflow.values().stream().mapToInt(ItemStack::getAmount).sum();
            int added = batch - notFit;
            given += added;
            remaining -= batch;
            if (notFit > 0) break;
        }
        ac.removeFuel(given);
        aircraftManager.saveAllAircrafts();
        return given;
    }

    private String formatRunwayLabel(String name, boolean reverse, String fallback) {
        if (name == null || name.isBlank()) return fallback;
        return runwayRegistry.getRunway(name)
                .map(r -> r.getName() + " (RWY " + r.getDesignation(reverse) + ")")
                .orElse(name + (reverse ? " [Rev]" : ""));
    }

    private void playClickSound(Player p) {
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.15f);
        }
    }
}
