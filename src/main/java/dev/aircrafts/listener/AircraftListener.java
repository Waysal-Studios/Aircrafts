package dev.aircrafts.listener;

import dev.aircrafts.AircraftsPlugin;
import dev.aircrafts.cockpit.CockpitMenu;
import dev.aircrafts.cockpit.PilotInventoryManager;
import dev.aircrafts.flight.AircraftManager;
import dev.aircrafts.flight.FlightPhase;
import dev.aircrafts.fuel.OilFuelManager;
import dev.aircrafts.model.Boeing787Aircraft;
import dev.aircrafts.runway.RunwayRegistry;
import dev.aircrafts.runway.RunwayType;
import dev.aircrafts.runway.SavedRunway;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Optional;
import java.util.UUID;

/**
 * Handles Boeing 787 Cockpit & Cabin Interaction clicks, pilot hotbar flight controls,
 * inventory locking while in cockpit mode, dismount guards, crash-safe inventory recovery,
 * and Runway Start/End marker block interactions.
 */
public final class AircraftListener implements Listener {

    private final AircraftsPlugin plugin;
    private final AircraftManager aircraftManager;
    private final PilotInventoryManager pilotInventoryManager;
    private final OilFuelManager oilFuelManager;
    private final CockpitMenu cockpitMenu;
    private final RunwayRegistry runwayRegistry;

    public AircraftListener(AircraftsPlugin plugin, AircraftManager aircraftManager,
                            PilotInventoryManager pilotInventoryManager,
                            OilFuelManager oilFuelManager,
                            CockpitMenu cockpitMenu, RunwayRegistry runwayRegistry) {
        this.plugin = plugin;
        this.aircraftManager = aircraftManager;
        this.pilotInventoryManager = pilotInventoryManager;
        this.oilFuelManager = oilFuelManager;
        this.cockpitMenu = cockpitMenu;
        this.runwayRegistry = runwayRegistry;
    }

    // -------------------------------------------------------------------------
    // 1. Clicking Cockpit Area / Passenger Cabin Hitboxes
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Entity clicked = event.getRightClicked();
        if (!(clicked instanceof Interaction)) return;

        PersistentDataContainer pdc = clicked.getPersistentDataContainer();
        String idStr = pdc.get(plugin.getAircraftIdKey(), PersistentDataType.STRING);
        if (idStr == null) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        UUID aircraftId;
        try {
            aircraftId = UUID.fromString(idStr);
        } catch (IllegalArgumentException ex) {
            return;
        }
        Boeing787Aircraft ac = aircraftManager.getAircraft(aircraftId);
        if (ac == null) return;

        // Holding Aviation Oil Fuel while right-clicking the Boeing 787 directly refuels its tank!
        ItemStack handItem = player.getInventory().getItemInMainHand();
        if (!pilotInventoryManager.isInPilotHotbarMode(player.getUniqueId()) && oilFuelManager.isOilFuel(handItem)) {
            int maxCap = plugin.getPluginConfig().getFuelMaxCapacity();
            int space = Math.max(0, maxCap - ac.getFuelCount());
            if (space <= 0) {
                player.sendMessage(Component.text("[Fuel] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                        .append(Component.text("Boeing 787 " + ac.getCallsign() + " fuel tank is already FULL ("
                                + ac.getFuelCount() + "/" + maxCap + ")!", NamedTextColor.YELLOW)));
                return;
            }
            int loaded;
            if (player.isSneaking()) {
                loaded = cockpitMenu.transferInventoryToTank(player, ac, space, maxCap);
            } else {
                int take = Math.min(handItem.getAmount(), space);
                if (take >= handItem.getAmount()) {
                    player.getInventory().setItemInMainHand(null);
                } else {
                    handItem.setAmount(handItem.getAmount() - take);
                }
                loaded = ac.addFuel(take, maxCap);
            }
            player.sendMessage(Component.text("[Fuel] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Added " + loaded + " Aviation Oil Fuel to " + ac.getCallsign()
                            + " -> Tank: " + ac.getFuelCount() + "/" + maxCap, NamedTextColor.WHITE)));
            if (plugin.getPluginConfig().isSoundsEnabled()) {
                player.playSound(player.getLocation(), Sound.ITEM_BUCKET_EMPTY, 0.9f, 0.85f);
            }
            return;
        }

        String role = pdc.get(plugin.getAircraftRoleKey(), PersistentDataType.STRING);
        if (Boeing787Aircraft.ROLE_COCKPIT.equals(role)) {
            if (ac.isPilot(player)) {
                cockpitMenu.openCockpit(player);
            } else {
                aircraftManager.boardCockpit(player, ac);
            }
        } else if (Boeing787Aircraft.ROLE_CABIN.equals(role)) {
            aircraftManager.boardPassenger(player, ac);
        }
    }

    // -------------------------------------------------------------------------
    // 2. Pilot Hotbar Flight Control Items (Including Center Slot 4 Cockpit Menu!)
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        Player player = event.getPlayer();
        ItemStack held = event.getItem();

        PilotInventoryManager.ControlAction control = pilotInventoryManager.getControlAction(held);
        if (control != null) {
            event.setCancelled(true);
            if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
                handlePilotControlClick(player, control);
            }
            return;
        }

        // Right-clicking a placed Runway Start/End marker block opens its rename/role dialog
        if (action == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null && !player.isSneaking()) {
            Optional<RunwayRegistry.BlockMarkerMatch> match = runwayRegistry.findMarkerAtBlock(event.getClickedBlock().getLocation());
            if (match.isPresent()) {
                event.setCancelled(true);
                cockpitMenu.openRenameRunwayDialog(player, match.get().runway());
            }
        }
    }

    private void handlePilotControlClick(Player player, PilotInventoryManager.ControlAction action) {
        switch (action) {
            case THROTTLE_DOWN -> aircraftManager.adjustThrottle(player, -10.0);
            case THROTTLE_UP -> aircraftManager.adjustThrottle(player, 10.0);
            case COCKPIT_MENU -> cockpitMenu.openCockpit(player);
            case EXIT_COCKPIT -> aircraftManager.exitAircraft(player, true);
        }
    }

    // -------------------------------------------------------------------------
    // 3. Protect ONLY the 4 Cockpit Control Items (Other items work & drop normally!)
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player p)) return;
        boolean touchesControl = pilotInventoryManager.isControlItem(event.getCurrentItem())
                || pilotInventoryManager.isControlItem(event.getCursor());
        if (!touchesControl && event.getHotbarButton() >= 0) {
            touchesControl = pilotInventoryManager.isControlItem(p.getInventory().getItem(event.getHotbarButton()));
        }
        if (touchesControl) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDrop(PlayerDropItemEvent event) {
        // Only prevent dropping the 4 airplane control buttons; all other items drop normally!
        if (pilotInventoryManager.isControlItem(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (pilotInventoryManager.isControlItem(event.getMainHandItem())
                || pilotInventoryManager.isControlItem(event.getOffHandItem())) {
            event.setCancelled(true);
        }
    }

    // -------------------------------------------------------------------------
    // 4. Seat Dismount, Join Recovery, Quit & Death Cleanup
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDismount(EntityDismountEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        Boeing787Aircraft ac = aircraftManager.getAircraftForPlayer(player);
        if (ac == null || !ac.isSeatEntity(event.getDismounted())) return;

        // Pilot holding Shift during landing rollout or airborne approach engages wheel brakes / airbrakes!
        if (ac.isPilot(player) && (ac.getPhase() == FlightPhase.LANDING_ROLL || ac.getPhase() == FlightPhase.AIRBORNE)) {
            event.setCancelled(true);
            aircraftManager.recordShiftBrake(ac);
            return;
        }

        // If moving fast or airborne, block accidental Shift dismount (use Slot 9 or /aircraft exit!)
        if (ac.getPhase() != FlightPhase.PARKED && ac.getCurrentSpeedBps() > 4.0) {
            event.setCancelled(true);
            player.sendActionBar(Component.text(
                    ac.isPilot(player)
                            ? "[Cockpit] Aircraft in motion! Use Slot 9 (Leave Cockpit) or /aircraft exit to leave."
                            : "[Cabin] Fasten seatbelt! Use /aircraft exit to disembark.",
                    NamedTextColor.YELLOW, TextDecoration.BOLD));
            return;
        }

        // Parked/stopped -> allow clean dismount and restore pilot inventory on next tick
        boolean wasPilot = ac.isPilot(player);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isInsideVehicle()) {
                aircraftManager.handleForcedCleanup(player);
                if (wasPilot && player.isOnline()) {
                    player.sendMessage(Component.text("[Cockpit] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text("Exited cockpit — original inventory restored!", NamedTextColor.GREEN)));
                }
            }
        });
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        pilotInventoryManager.recoverIfNeededOnJoin(event.getPlayer());
        event.getPlayer().discoverRecipe(oilFuelManager.getOilRecipeKey());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        aircraftManager.handleForcedCleanup(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        if (pilotInventoryManager.isInPilotHotbarMode(p.getUniqueId())) {
            // Never drop temporary flight control items on death; restore real inventory cleanly!
            event.getDrops().removeIf(pilotInventoryManager::isControlItem);
            aircraftManager.handleForcedCleanup(p);
        } else {
            aircraftManager.handleForcedCleanup(p);
        }
    }

    // -------------------------------------------------------------------------
    // 5. Runway Start/End Marker Block Place & Break
    // -------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        ItemStack stack = event.getItemInHand();
        String markerType = runwayRegistry.getMarkerType(stack);
        if (markerType == null) return;

        Player player = event.getPlayer();
        boolean isStart = RunwayRegistry.TYPE_START.equals(markerType);
        String name = runwayRegistry.resolveMarkerName(stack);
        RunwayType role = runwayRegistry.resolveMarkerRole(stack);
        SavedRunway updated = runwayRegistry.setMarker(name, isStart, event.getBlockPlaced().getLocation(), role);

        player.sendMessage(Component.text("[Runway] ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.text("Placed " + (isStart ? "START" : "END") + " marker for '", NamedTextColor.WHITE))
                .append(Component.text(updated.getName(), NamedTextColor.AQUA, TextDecoration.BOLD))
                .append(Component.text(updated.isComplete()
                                ? String.format("' — COMPLETE! (%.0fm, RWY %s/%s)",
                                updated.getLength(), updated.getDesignation(false), updated.getDesignation(true))
                                : "' — Now place the " + (isStart ? "END" : "START") + " block at the far end!",
                        updated.isComplete() ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Optional<RunwayRegistry.BlockMarkerMatch> removed = runwayRegistry.removeMarkerAtBlock(event.getBlock().getLocation());
        if (removed.isPresent()) {
            var m = removed.get();
            event.getPlayer().sendMessage(Component.text("[Runway] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("Removed " + (m.isStart() ? "START" : "END")
                            + " marker for '" + m.runway().getName() + "'.", NamedTextColor.YELLOW)));
        }
    }
}
