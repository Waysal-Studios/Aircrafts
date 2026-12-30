package dev.aircrafts.command;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.airport.AirportBuilder;
import dev.aircrafts.cockpit.CockpitMenu;
import dev.aircrafts.cockpit.PilotInventoryManager;
import dev.aircrafts.flight.AircraftManager;
import dev.aircrafts.fuel.OilFuelManager;
import dev.aircrafts.hud.AircraftHud;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import dev.aircrafts.model.Boeing787Aircraft;
import dev.aircrafts.runway.RunwayBuilder;
import dev.aircrafts.runway.RunwayPattern;
import dev.aircrafts.runway.RunwayRegistry;
import dev.aircrafts.runway.RunwayType;
import dev.aircrafts.runway.SavedRunway;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Handles {@code /aircraft} (aliases {@code /plane}, {@code /b787}, {@code /ac}) commands.
 */
public final class AircraftCommand implements CommandExecutor, TabCompleter {

    private final AircraftsPlugin plugin;
    private final AircraftManager aircraftManager;
    private final PilotInventoryManager pilotInventoryManager;
    private final OilFuelManager oilFuelManager;
    private final CockpitMenu cockpitMenu;
    private final RunwayRegistry runwayRegistry;
    private final RunwayBuilder runwayBuilder;
    private final AirportBuilder airportBuilder;
    private final AircraftResourcePackInstaller resourcePackInstaller;

    public AircraftCommand(AircraftsPlugin plugin, AircraftManager aircraftManager,
                           PilotInventoryManager pilotInventoryManager,
                           OilFuelManager oilFuelManager,
                           CockpitMenu cockpitMenu, RunwayRegistry runwayRegistry,
                           RunwayBuilder runwayBuilder, AirportBuilder airportBuilder,
                           AircraftResourcePackInstaller resourcePackInstaller) {
        this.plugin = plugin;
        this.aircraftManager = aircraftManager;
        this.pilotInventoryManager = pilotInventoryManager;
        this.oilFuelManager = oilFuelManager;
        this.cockpitMenu = cockpitMenu;
        this.runwayRegistry = runwayRegistry;
        this.runwayBuilder = runwayBuilder;
        this.airportBuilder = airportBuilder;
        this.resourcePackInstaller = resourcePackInstaller;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("aircrafts.admin")) {
                sender.sendMessage(Component.text("[Aircrafts] No permission.", NamedTextColor.RED));
                return true;
            }
            plugin.reloadPluginConfig();
            sender.sendMessage(Component.text("[Aircrafts] Configuration reloaded!", NamedTextColor.GREEN));
            return true;
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("rpm")) {
            if (!sender.hasPermission("aircrafts.admin")) {
                sender.sendMessage(Component.text("[Aircrafts] No permission.", NamedTextColor.RED));
                return true;
            }
            var res = resourcePackInstaller.pushToResourcePackManager(true);
            sender.sendMessage(Component.text("[787 Pack] ", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                    .append(Component.text(res.message(), res.pushed() ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command can only be used in-game (except /aircraft reload and /aircraft rpm).");
            return true;
        }

        if (args.length == 0) {
            cockpitMenu.openCockpit(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "cockpit", "panel", "menu" -> cockpitMenu.openCockpit(player);
            case "spawn", "summon", "b787" -> {
                if (!player.hasPermission("aircrafts.spawn")) {
                    player.sendMessage(Component.text("[Aircrafts] No permission to spawn Boeing 787.", NamedTextColor.RED));
                    return true;
                }
                String callsign = args.length >= 2 ? args[1] : null;
                aircraftManager.spawnBoeing787(player, callsign);
            }
            case "remove", "delete", "despawn" -> {
                if (args.length >= 2 && args[1].equalsIgnoreCase("all")) {
                    int removed = 0;
                    for (Boeing787Aircraft a : new ArrayList<>(aircraftManager.getAllAircraft())) {
                        if (player.hasPermission("aircrafts.admin") || a.getOwnerId().equals(player.getUniqueId())) {
                            if (aircraftManager.removeAircraft(a, player)) {
                                removed++;
                            }
                        }
                    }
                    if (removed == 0) {
                        player.sendMessage(Component.text("[Aircrafts] No Boeing 787 aircraft found to remove.", NamedTextColor.YELLOW));
                    }
                    return true;
                }
                Boeing787Aircraft target = aircraftManager.getAircraftForPlayer(player);
                if (target == null) {
                    target = aircraftManager.findNearestAircraft(player.getLocation(), 48.0);
                }
                if (target == null) {
                    player.sendMessage(Component.text("[Aircrafts] No Boeing 787 found within 48 blocks. Use '/aircraft remove all' to clear all your planes.", NamedTextColor.YELLOW));
                    return true;
                }
                aircraftManager.removeAircraft(target, player);
            }
            case "board", "enter", "pilot" -> {
                Boeing787Aircraft nearest = aircraftManager.findNearestAircraft(player.getLocation(), 20.0);
                if (nearest == null) {
                    player.sendMessage(Component.text("[Aircrafts] No Boeing 787 within 20 blocks. Use /aircraft spawn!", NamedTextColor.YELLOW));
                    return true;
                }
                if (args.length >= 2 && (args[1].equalsIgnoreCase("passenger") || args[1].equalsIgnoreCase("cabin"))) {
                    aircraftManager.boardPassenger(player, nearest);
                } else {
                    aircraftManager.boardCockpit(player, nearest);
                }
            }
            case "exit", "leave", "disembark" -> {
                if (aircraftManager.getAircraftForPlayer(player) == null) {
                    player.sendMessage(Component.text("[Aircrafts] You are not inside an aircraft.", NamedTextColor.GRAY));
                } else {
                    aircraftManager.exitAircraft(player, false);
                }
            }
            case "takeoff" -> aircraftManager.startTakeoffRoll(player);
            case "land", "approach" -> aircraftManager.startLandingApproach(player);
            case "taxi", "autotaxi" -> {
                if (args.length >= 2) {
                    String sideArg = args[1].toLowerCase(Locale.ROOT);
                    if (sideArg.equals("start")) {
                        aircraftManager.startAutoTaxiToRunwaySide(player, false);
                    } else if (sideArg.equals("end") || sideArg.equals("stop")) {
                        aircraftManager.startAutoTaxiToRunwaySide(player, true);
                    } else if (sideArg.equals("other") || sideArg.equals("far")) {
                        aircraftManager.startAutoTaxiToOtherSide(player);
                    } else if (sideArg.equals("cancel") || sideArg.equals("off")) {
                        aircraftManager.abortFlightOperation(player);
                    } else {
                        cockpitMenu.openAutoTaxiDialog(player);
                    }
                } else {
                    cockpitMenu.openAutoTaxiDialog(player);
                }
            }
            case "inventory", "inv", "bag", "realinv" -> pilotInventoryManager.openRealInventoryChest(player);
            case "hud", "pfd", "scoreboard" -> aircraftManager.toggleCockpitHud(player);
            case "gear", "lg" -> {
                if (args.length >= 2) {
                    if (args[1].equalsIgnoreCase("down") || args[1].equalsIgnoreCase("deploy")) {
                        aircraftManager.setLandingGear(player, true);
                    } else if (args[1].equalsIgnoreCase("up") || args[1].equalsIgnoreCase("retract")) {
                        aircraftManager.setLandingGear(player, false);
                    } else {
                        aircraftManager.toggleLandingGear(player);
                    }
                } else {
                    aircraftManager.toggleLandingGear(player);
                }
            }
            case "engine", "engines", "eng" -> {
                if (args.length == 1) {
                    cockpitMenu.openEnginesDialog(player);
                } else {
                    String a1 = args[1].toLowerCase(Locale.ROOT);
                    if (a1.equals("left") || a1.equals("right") || a1.equals("all") || a1.equals("both") || a1.equals("1") || a1.equals("2")) {
                        String act = args.length >= 3 ? args[2] : "toggle";
                        aircraftManager.controlEngine(player, a1, act);
                    } else {
                        String side = args.length >= 3 ? args[2] : "all";
                        aircraftManager.controlEngine(player, side, a1);
                    }
                }
            }
            case "error", "errors", "fail", "fault" -> {
                if (args.length == 1) {
                    cockpitMenu.openErrorsDialog(player);
                } else {
                    aircraftManager.triggerSystemError(player, args[1]);
                }
            }
            case "abort", "stop" -> aircraftManager.abortFlightOperation(player);
            case "throttle", "thr" -> {
                if (args.length >= 2) {
                    try {
                        double pct = Double.parseDouble(args[1]);
                        aircraftManager.setThrottle(player, pct);
                        player.sendMessage(Component.text(String.format("[Throttle] Set to %.0f%%.", Math.max(0, Math.min(100, pct))), NamedTextColor.YELLOW));
                    } catch (NumberFormatException ex) {
                        cockpitMenu.openThrottleDialog(player);
                    }
                } else {
                    cockpitMenu.openThrottleDialog(player);
                }
            }
            case "autopilot", "ap" -> handleAutopilot(player, args);
            case "fuel" -> cockpitMenu.openFuelDialog(player);
            case "oil" -> {
                int amount = 64;
                if (args.length >= 2) {
                    try {
                        amount = Integer.parseInt(args[1]);
                    } catch (NumberFormatException ex) {
                        player.sendMessage(Component.text("[Oil Fuel] Usage: /airplane oil <amount>", NamedTextColor.RED));
                        return true;
                    }
                }
                int given = oilFuelManager.giveOilFuel(player, amount);
                player.sendMessage(Component.text("[Oil Fuel] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(Component.text("Received " + given + "x Aviation Oil Fuel! Right-click your Boeing 787 (or Shift+Right-Click to pour all) or use /airplane fuel.", NamedTextColor.GREEN)));
            }
            case "passengers", "pax" -> cockpitMenu.openPassengersDialog(player);
            case "rings", "route", "nav" -> {
                Boeing787Aircraft ac = aircraftManager.getAircraftForPlayer(player);
                if (ac == null) ac = aircraftManager.findNearestAircraft(player.getLocation(), 24.0);
                if (ac == null) {
                    player.sendMessage(Component.text("[Navigation] No Boeing 787 nearby.", NamedTextColor.YELLOW));
                    return true;
                }
                ac.setRouteRingsEnabled(!ac.isRouteRingsEnabled());
                player.sendMessage(Component.text("[Navigation] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                        .append(Component.text("3D route navigation circles "
                                + (ac.isRouteRingsEnabled() ? "ENABLED" : "DISABLED") + " for " + ac.getCallsign() + ".", NamedTextColor.WHITE)));
            }
            case "status", "info" -> cockpitMenu.openStatusDialog(player);
            case "runway" -> handleRunwayBuild(player, args);
            case "airport" -> handleAirportCommand(player, args);
            case "undo" -> {
                if (!player.hasPermission("aircrafts.runway.build")) {
                    player.sendMessage(Component.text("[Undo] No permission (aircrafts.runway.build).", NamedTextColor.RED));
                    return true;
                }
                if (airportBuilder.getUndoCount(player.getUniqueId()) > 0 && runwayBuilder.getUndoCount(player.getUniqueId()) == 0) {
                    airportBuilder.undoLastAirport(player);
                } else {
                    runwayBuilder.undoLastBuild(player);
                }
            }
            case "redo" -> {
                if (!player.hasPermission("aircrafts.runway.build")) {
                    player.sendMessage(Component.text("[Redo] No permission (aircrafts.runway.build).", NamedTextColor.RED));
                    return true;
                }
                airportBuilder.redoLastAirport(player);
            }
            case "block", "blocks" -> {
                String name = args.length >= 2 ? args[1] : null;
                RunwayType role = args.length >= 3 ? RunwayType.parseOrDefault(args[2], RunwayType.BOTH) : RunwayType.BOTH;
                runwayRegistry.giveRunwayBlockPair(player, name, role);
            }
            case "runways" -> handleRunwaysManage(player, args);
            case "gpws" -> {
                if (args.length >= 2 && args[1].equalsIgnoreCase("push") && player.hasPermission("aircrafts.admin")) {
                    var res = resourcePackInstaller.pushToResourcePackManager(true);
                    player.sendMessage(Component.text("[787 Pack] ", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                            .append(Component.text(res.message(), res.pushed() ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
                } else {
                    AircraftHud.playTestGpwsAlert(player, plugin.getPluginConfig());
                }
            }
            default -> sendHelp(player);
        }
        return true;
    }

    private void handleAutopilot(Player player, String[] args) {
        if (args.length == 1) {
            cockpitMenu.openAutopilotMenu(player);
            return;
        }
        if (args[1].equalsIgnoreCase("toggle") || args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off")) {
            aircraftManager.toggleAutopilot(player);
            return;
        }
        if (args.length >= 4) {
            try {
                double x = Double.parseDouble(args[1]);
                double y = Double.parseDouble(args[2]);
                double z = Double.parseDouble(args[3]);
                aircraftManager.setAutopilotDestinationXyz(player, x, y, z, true);
                return;
            } catch (NumberFormatException ignored) {
            }
        }
        cockpitMenu.openAutopilotMenu(player);
    }

    private void handleAirportCommand(Player player, String[] args) {
        if (!player.hasPermission("aircrafts.runway.build")) {
            player.sendMessage(Component.text("[Airport] No permission (aircrafts.runway.build).", NamedTextColor.RED));
            return;
        }
        if (args.length == 1) {
            cockpitMenu.openAirportBuilderDialog(player);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "confirm", "build" -> airportBuilder.confirmBuild(player);
            case "cancel" -> airportBuilder.cancelActiveOrPreview(player);
            case "undo" -> airportBuilder.undoLastAirport(player);
            case "redo" -> airportBuilder.redoLastAirport(player);
            case "preview" -> {
                if (args.length < 3) {
                    cockpitMenu.openAirportSetupDialog(player);
                    return;
                }
                boolean clearAbove = true;
                int endIdx = args.length;
                String last = args[args.length - 1].toLowerCase(Locale.ROOT);
                if (args.length >= 4 && (last.equals("true") || last.equals("false") || last.equals("yes") || last.equals("no"))) {
                    clearAbove = last.equals("true") || last.equals("yes");
                    endIdx = args.length - 1;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 2; i < endIdx; i++) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(args[i]);
                }
                var layout = airportBuilder.previewAirport(player, sb.toString(), clearAbove);
                if (layout != null) {
                    cockpitMenu.openAirportConfirmDialog(player);
                }
            }
            default -> {
                // Treat `/aircraft airport <name>` directly as previewing that airport!
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < args.length; i++) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(args[i]);
                }
                var layout = airportBuilder.previewAirport(player, sb.toString(), true);
                if (layout != null) {
                    cockpitMenu.openAirportConfirmDialog(player);
                }
            }
        }
    }

    private void handleRunwayBuild(Player player, String[] args) {
        if (!player.hasPermission("aircrafts.runway.build")) {
            player.sendMessage(Component.text("[Runway] No permission (aircrafts.runway.build).", NamedTextColor.RED));
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("cancel")) {
            runwayBuilder.cancelBuild(player);
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("undo")) {
            runwayBuilder.undoLastBuild(player);
            return;
        }
        int len = RunwayPattern.DEFAULT_LENGTH;
        int wid = RunwayPattern.DEFAULT_WIDTH;
        try {
            if (args.length >= 2) len = Integer.parseInt(args[1]);
            if (args.length >= 3) wid = Integer.parseInt(args[2]);
        } catch (NumberFormatException ex) {
            player.sendMessage(Component.text("[Runway] Usage: /aircraft runway [length=2500] [width=35] | cancel | undo", NamedTextColor.RED));
            return;
        }
        runwayBuilder.startBuild(player, len, wid);
    }

    private void handleRunwaysManage(Player player, String[] args) {
        if (args.length >= 3 && args[1].equalsIgnoreCase("delete")) {
            boolean ok = runwayRegistry.deleteRunway(args[2]);
            player.sendMessage(Component.text(ok ? "[Runways] Deleted '" + args[2] + "'." : "[Runways] Not found.",
                    ok ? NamedTextColor.GREEN : NamedTextColor.RED));
            return;
        }
        if (args.length >= 4 && args[1].equalsIgnoreCase("rename")) {
            boolean ok = runwayRegistry.renameRunway(args[2], args[3]);
            player.sendMessage(Component.text(ok ? "[Runways] Renamed '" + args[2] + "' -> '" + args[3] + "'." : "[Runways] Rename failed.",
                    ok ? NamedTextColor.GREEN : NamedTextColor.RED));
            return;
        }
        if (args.length >= 4 && args[1].equalsIgnoreCase("type")) {
            RunwayType type = RunwayType.parseOrNull(args[3]);
            if (type == null || !runwayRegistry.setRunwayType(args[2], type)) {
                player.sendMessage(Component.text("[Runways] Usage: /aircraft runways type <name> <both|takeoff|landing>", NamedTextColor.RED));
            } else {
                player.sendMessage(Component.text("[Runways] Updated '" + args[2] + "' to " + type.getDisplayName() + ".", NamedTextColor.GREEN));
            }
            return;
        }
        var all = runwayRegistry.getAllRunways();
        player.sendMessage(Component.text("=== Saved Runways (" + all.size() + ") ===", NamedTextColor.AQUA, TextDecoration.BOLD));
        for (SavedRunway r : all) {
            player.sendMessage(Component.text(" - " + r.getName() + " [" + r.getType().getDisplayName() + "] "
                    + (r.isComplete() ? String.format("%.0fm (RWY %s/%s)", r.getLength(), r.getDesignation(false), r.getDesignation(true)) : "INCOMPLETE"),
                    NamedTextColor.WHITE));
        }
    }

    private void sendHelp(Player player) {
        player.sendMessage(Component.text("=== Aircrafts (Boeing 787) Commands ===", NamedTextColor.AQUA, TextDecoration.BOLD));
        player.sendMessage(Component.text("/aircraft — Open Vanilla Glass Cockpit Menu", NamedTextColor.YELLOW));
        player.sendMessage(Component.text("/aircraft spawn [callsign] — Spawn Short Boeing 787 (10 passenger seats)", NamedTextColor.WHITE));
        player.sendMessage(Component.text("/aircraft board [cockpit|cabin] | /aircraft exit — Enter/exit cockpit or cabin", NamedTextColor.WHITE));
        player.sendMessage(Component.text("/aircraft takeoff | land | taxi | gear [up|down] | engine <start|stop|toggle> [left|right|all] | errors", NamedTextColor.WHITE));
        player.sendMessage(Component.text("/aircraft airport [preview <name> [true|false] | confirm | cancel | undo | redo] — 3x 4km Airport Builder", NamedTextColor.AQUA));
        player.sendMessage(Component.text("/aircraft inventory | hud | fuel | passengers | runway [2500] [35] | undo | redo | block [name] | gpws | rpm | reload", NamedTextColor.WHITE));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filterPrefix(args[0], List.of(
                    "cockpit", "spawn", "remove", "board", "exit",
                    "takeoff", "land", "taxi", "gear", "engine", "errors", "inventory", "hud", "abort", "throttle", "autopilot",
                    "fuel", "oil", "passengers", "rings", "status", "airport", "runway", "undo", "redo", "block",
                    "runways", "gpws", "rpm", "reload"
            ));
        }
        if (args.length == 2) {
            return switch (args[0].toLowerCase(Locale.ROOT)) {
                case "board" -> filterPrefix(args[1], List.of("cockpit", "cabin"));
                case "taxi", "autotaxi" -> filterPrefix(args[1], List.of("start", "end", "stop", "other", "cancel"));
                case "gear", "lg" -> filterPrefix(args[1], List.of("toggle", "down", "up"));
                case "engine", "engines", "eng" -> filterPrefix(args[1], List.of("start", "stop", "toggle", "left", "right", "all", "fail"));
                case "error", "errors", "fail", "fault" -> filterPrefix(args[1], List.of("leftfire", "rightfire", "leftfail", "rightfail", "gear", "fuelleak", "ap", "fix"));
                case "oil" -> filterPrefix(args[1], List.of("16", "64", "256", "1000"));
                case "remove", "delete", "despawn" -> filterPrefix(args[1], List.of("all"));
                case "airport" -> filterPrefix(args[1], List.of("preview", "confirm", "cancel", "undo", "redo"));
                case "runway" -> filterPrefix(args[1], List.of("2500", "3000", "undo", "cancel"));
                case "runways" -> filterPrefix(args[1], List.of("list", "rename", "type", "delete"));
                case "gpws" -> filterPrefix(args[1], List.of("test", "push"));
                case "autopilot", "ap" -> filterPrefix(args[1], List.of("toggle"));
                default -> List.of();
            };
        }
        return List.of();
    }

    private static List<String> filterPrefix(String prefix, List<String> options) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String opt : options) {
            if (opt.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(opt);
            }
        }
        return out;
    }
}
