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
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Handles Boeing 787 Cockpit & Cabin Interaction clicks, pilot hotbar flight controls,
 * inventory locking while in cockpit mode, dismount guards, crash-safe inventory recovery,
 * and Runway Start/End marker block interactions.
 */
public final class AircraftListener implements Listener {

    private static final long DOUBLE_SHIFT_WINDOW_MS = 2500L;

    private final AircraftsPlugin plugin;
    private final AircraftManager aircraftManager;
    private final PilotInventoryManager pilotInventoryManager;
    private final OilFuelManager oilFuelManager;
    private final CockpitMenu cockpitMenu;
    private final RunwayRegistry runwayRegistry;
    private final Map<UUID, Long> lastShiftExitTapMs = new ConcurrentHashMap<>();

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
            aircraftManager.saveAllAircrafts();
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
            case TOGGLE_GEAR -> aircraftManager.toggleLandingGear(player);
            case COCKPIT_MENU -> cockpitMenu.openCockpit(player);
            case OPEN_INVENTORY -> pilotInventoryManager.openRealInventoryChest(player);
            case EXIT_COCKPIT -> aircraftManager.exitAircraft(player, false);
        }
    }

    // -------------------------------------------------------------------------
    // 3. Protect ONLY the Cockpit Control Items & Sync Pilot Real Inventory Chest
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
            return;
        }

        var top = event.getView().getTopInventory();
        if (pilotInventoryManager.isRealInventoryGui(top)) {
            int rawSlot = event.getRawSlot();
            if (rawSlot >= 0 && rawSlot < top.getSize() && pilotInventoryManager.isLockedSeparatorSlot(rawSlot)) {
                event.setCancelled(true);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> pilotInventoryManager.syncFromRealInventoryGui(p, top));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player p)) return;
        if (pilotInventoryManager.isControlItem(event.getOldCursor())) {
            event.setCancelled(true);
            return;
        }
        var top = event.getView().getTopInventory();
        if (pilotInventoryManager.isRealInventoryGui(top)) {
            for (int rawSlot : event.getRawSlots()) {
                if (rawSlot >= 0 && rawSlot < top.getSize() && pilotInventoryManager.isLockedSeparatorSlot(rawSlot)) {
                    event.setCancelled(true);
                    return;
                }
            }
            Bukkit.getScheduler().runTask(plugin, () -> pilotInventoryManager.syncFromRealInventoryGui(p, top));
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player p)) return;
        if (pilotInventoryManager.isRealInventoryGui(event.getInventory())) {
            pilotInventoryManager.syncFromRealInventoryGui(p, event.getInventory());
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

        // 1. Pilot holding Shift during landing rollout or airborne engages wheel brakes / airbrakes!
        if (ac.isPilot(player) && (ac.getPhase() == FlightPhase.LANDING_ROLL || ac.getPhase() == FlightPhase.AIRBORNE)) {
            event.setCancelled(true);
            aircraftManager.recordShiftBrake(ac);
            return;
        }

        // 2. Nobody (pilot OR passenger) is allowed to exit while flying or moving fast!
        boolean flyingOrMoving = ac.getPhase() == FlightPhase.AIRBORNE
                || ac.getPhase() == FlightPhase.ROTATING
                || (ac.getPhase() != FlightPhase.PARKED && ac.getCurrentSpeedBps() > 4.0);
        if (flyingOrMoving) {
            event.setCancelled(true);
            player.sendActionBar(Component.text(
                    ac.isPilot(player)
                            ? "[Cockpit] Cannot exit while flying! Land and stop on a runway first."
                            : "[Cabin] Fasten seatbelt! Cannot exit while aircraft is in flight.",
                    NamedTextColor.RED, TextDecoration.BOLD));
            return;
        }

        // 3. Parked/stopped on ground: require TWO Shift clicks within 2.5 seconds for both Cockpit & Passenger!
        long now = System.currentTimeMillis();
        Long prevTap = lastShiftExitTapMs.get(player.getUniqueId());
        if (prevTap != null && (now - prevTap) < 180L) {
            // Debounce continuous hold from the first press so it requires a real 2nd Shift tap!
            event.setCancelled(true);
            return;
        }
        if (prevTap == null || (now - prevTap) > DOUBLE_SHIFT_WINDOW_MS) {
            event.setCancelled(true);
            lastShiftExitTapMs.put(player.getUniqueId(), now);
            player.sendActionBar(Component.text(
                    ac.isPilot(player)
                            ? "[Cockpit] Press SHIFT again within 2.5s to leave cockpit!"
                            : "[Cabin] Press SHIFT again within 2.5s to exit aircraft!",
                    NamedTextColor.YELLOW, TextDecoration.BOLD));
            if (plugin.getPluginConfig().isSoundsEnabled()) {
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.2f);
            }
            return;
        }

        // 2nd Shift click confirmed -> allow clean dismount and restore pilot inventory!
        lastShiftExitTapMs.remove(player.getUniqueId());
        boolean wasPilot = ac.isPilot(player);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isInsideVehicle()) {
                aircraftManager.handleForcedCleanup(player);
                if (wasPilot && player.isOnline()) {
                    player.sendMessage(Component.text("[Cockpit] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text("Exited cockpit — original inventory restored!", NamedTextColor.GREEN)));
                } else if (player.isOnline()) {
                    player.sendMessage(Component.text("[Cabin] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                            .append(Component.text("Disembarked from Boeing 787 " + ac.getCallsign() + ".", NamedTextColor.GREEN)));
                }
            }
        });
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        aircraftManager.onWorldLoaded(event.getWorld());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (event.getRightClicked().getPersistentDataContainer().has(plugin.getAircraftIdKey(), PersistentDataType.STRING)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        pilotInventoryManager.recoverIfNeededOnJoin(player);
        player.discoverRecipe(oilFuelManager.getOilRecipeKey());
        // Reveal Bedrock 3D Boeing 787 mirrors immediately and 1s later (after Floodgate/Geyser session settles)
        aircraftManager.syncBedrockVisibilityFor(player);
        Bukkit.getScheduler().runTaskLater(plugin, () -> aircraftManager.syncBedrockVisibilityFor(player), 20L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        lastShiftExitTapMs.remove(event.getPlayer().getUniqueId());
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
