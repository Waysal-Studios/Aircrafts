package dev.aircrafts.cockpit;

import dev.aircrafts.AircraftsPlugin;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Temporarily backs up and clears a player's inventory when entering the Boeing 787 cockpit area,
 * replacing their hotbar with locked flight control items (with the center slot 4 opening the
 * Minecraft Vanilla Dialog Cockpit Menu), and restores their exact original inventory on exit,
 * disconnect, death, or server restart.
 */
public final class PilotInventoryManager {

    public enum ControlAction {
        THROTTLE_DOWN,
        THROTTLE_UP,
        TOGGLE_GEAR,
        COCKPIT_MENU,
        OPEN_INVENTORY,
        EXIT_COCKPIT
    }

    public static final int GEAR_LEVER_SLOT = 2;
    public static final int CENTER_COCKPIT_SLOT = 4;
    public static final int INVENTORY_CHEST_SLOT = 7;

    /** Custom InventoryHolder tagging the 54-slot chest view of a pilot's backed-up real game inventory. */
    public static final class PilotRealInventoryHolder implements InventoryHolder {
        private final UUID ownerId;
        private Inventory inventory;

        public PilotRealInventoryHolder(UUID ownerId) {
            this.ownerId = ownerId;
        }

        public UUID getOwnerId() {
            return ownerId;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record SavedInventory(
            ItemStack[] storage,
            ItemStack[] armor,
            ItemStack[] extra,
            int heldSlot
    ) {}

    private final AircraftsPlugin plugin;
    private final NamespacedKey controlKey;
    private final File backupDir;
    private final Map<UUID, SavedInventory> activeBackups = new ConcurrentHashMap<>();

    public PilotInventoryManager(AircraftsPlugin plugin) {
        this.plugin = plugin;
        this.controlKey = new NamespacedKey(plugin, "cockpit_control");
        this.backupDir = new File(plugin.getDataFolder(), "saved-inventories");
        if (!backupDir.exists()) {
            backupDir.mkdirs();
        }
    }

    public boolean isInPilotHotbarMode(UUID playerId) {
        return activeBackups.containsKey(playerId);
    }

    /**
     * Backs up and temporarily clears the player's inventory, then installs the 9 flight control
     * hotbar items with the Vanilla Cockpit Menu centered in slot 4.
     */
    public void enterCockpitHotbar(Player player) {
        UUID id = player.getUniqueId();
        if (activeBackups.containsKey(id)) {
            installFlightControls(player);
            return;
        }

        PlayerInventory inv = player.getInventory();
        SavedInventory snapshot = new SavedInventory(
                cloneArray(inv.getStorageContents()),
                cloneArray(inv.getArmorContents()),
                cloneArray(inv.getExtraContents()),
                inv.getHeldItemSlot()
        );
        activeBackups.put(id, snapshot);
        saveSnapshotToDisk(id, snapshot);

        inv.clear();
        inv.setArmorContents(new ItemStack[inv.getArmorContents().length]);
        inv.setExtraContents(new ItemStack[inv.getExtraContents().length]);
        installFlightControls(player);
    }

    /**
     * Opens a 54-slot chest menu displaying the pilot's real backed-up game inventory
     * (slots 0-35 main + hotbar, slots 45-48 armor, slot 49 offhand) so they can freely
     * take or store items while onboard the aircraft.
     */
    public boolean openRealInventoryChest(Player player) {
        UUID id = player.getUniqueId();
        SavedInventory snapshot = activeBackups.get(id);
        if (snapshot == null) {
            player.sendMessage(Component.text("[Inventory] ", NamedTextColor.YELLOW, TextDecoration.BOLD)
                    .append(Component.text("You are not currently in cockpit pilot mode — your normal inventory is already active!", NamedTextColor.YELLOW)));
            return false;
        }

        PilotRealInventoryHolder holder = new PilotRealInventoryHolder(id);
        Inventory gui = Bukkit.createInventory(holder, 54,
                Component.text("✈ Your Real Game Inventory", NamedTextColor.DARK_AQUA, TextDecoration.BOLD));
        holder.setInventory(gui);

        ItemStack[] storage = snapshot.storage();
        for (int i = 0; i < 36 && i < storage.length; i++) {
            gui.setItem(i, storage[i] == null ? null : storage[i].clone());
        }

        ItemStack sep = makeSeparatorPane(Component.text("▲ Real Inventory | ▼ Armor (Helm-Boots) & Offhand", NamedTextColor.GRAY));
        for (int s = 36; s <= 44; s++) {
            gui.setItem(s, sep);
        }

        ItemStack[] armor = snapshot.armor();
        // Bukkit armor array: [0]=boots, [1]=leggings, [2]=chestplate, [3]=helmet
        if (armor.length > 3 && armor[3] != null) gui.setItem(45, armor[3].clone());
        if (armor.length > 2 && armor[2] != null) gui.setItem(46, armor[2].clone());
        if (armor.length > 1 && armor[1] != null) gui.setItem(47, armor[1].clone());
        if (armor.length > 0 && armor[0] != null) gui.setItem(48, armor[0].clone());

        ItemStack[] extra = snapshot.extra();
        if (extra.length > 0 && extra[0] != null) {
            gui.setItem(49, extra[0].clone());
        }

        ItemStack infoPane = makeSeparatorPane(Component.text("Real Inventory Auto-Saves on Close", NamedTextColor.GREEN));
        for (int s = 50; s <= 53; s++) {
            gui.setItem(s, infoPane);
        }

        player.openInventory(gui);
        if (plugin.getPluginConfig().isSoundsEnabled()) {
            player.playSound(player.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.7f, 1.05f);
        }
        return true;
    }

    public boolean isRealInventoryGui(Inventory inv) {
        return inv != null && inv.getHolder() instanceof PilotRealInventoryHolder;
    }

    public boolean isLockedSeparatorSlot(int rawSlot) {
        return (rawSlot >= 36 && rawSlot <= 44) || (rawSlot >= 50 && rawSlot <= 53);
    }

    /**
     * Persists any edits made in the real-inventory chest GUI back into the pilot's active backup
     * and crash-recovery disk file.
     */
    public void syncFromRealInventoryGui(Player player, Inventory gui) {
        if (player == null || !isRealInventoryGui(gui)) return;
        PilotRealInventoryHolder holder = (PilotRealInventoryHolder) gui.getHolder();
        UUID id = holder.getOwnerId();
        SavedInventory current = activeBackups.get(id);
        if (current == null) return;

        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < 36; i++) {
            ItemStack item = gui.getItem(i);
            storage[i] = (item == null || item.getType().isAir() || isControlItem(item)) ? null : item.clone();
        }

        ItemStack[] armor = new ItemStack[Math.max(4, current.armor().length)];
        armor[3] = sanitizeRealItem(gui.getItem(45));
        armor[2] = sanitizeRealItem(gui.getItem(46));
        armor[1] = sanitizeRealItem(gui.getItem(47));
        armor[0] = sanitizeRealItem(gui.getItem(48));

        ItemStack[] extra = cloneArray(current.extra());
        if (extra.length == 0) {
            extra = new ItemStack[1];
        }
        extra[0] = sanitizeRealItem(gui.getItem(49));

        SavedInventory updated = new SavedInventory(storage, armor, extra, current.heldSlot());
        activeBackups.put(id, updated);
        saveSnapshotToDisk(id, updated);
    }

    private ItemStack sanitizeRealItem(ItemStack item) {
        if (item == null || item.getType().isAir() || isControlItem(item)) {
            return null;
        }
        return item.clone();
    }

    private static ItemStack makeSeparatorPane(Component name) {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            pane.setItemMeta(meta);
        }
        return pane;
    }

    /**
     * Restores the player's backed-up inventory (merging back any non-control items taken or picked up
     * during the flight so nothing is ever lost) and clears the disk crash-recovery file.
     */
    public void restoreInventory(Player player) {
        UUID id = player.getUniqueId();
        Inventory openTop = player.getOpenInventory().getTopInventory();
        if (isRealInventoryGui(openTop)) {
            syncFromRealInventoryGui(player, openTop);
            player.closeInventory();
        }

        SavedInventory snapshot = activeBackups.remove(id);
        if (snapshot == null) {
            snapshot = loadSnapshotFromDisk(id);
        }
        if (snapshot == null) {
            return;
        }

        // Preserve any non-control items the pilot took out of their real inventory chest or picked up
        PlayerInventory inv = player.getInventory();
        List<ItemStack> carryOver = new ArrayList<>();
        collectNonControlItems(inv.getStorageContents(), carryOver);
        collectNonControlItems(inv.getArmorContents(), carryOver);
        collectNonControlItems(inv.getExtraContents(), carryOver);

        inv.clear();
        inv.setStorageContents(cloneArray(snapshot.storage()));
        inv.setArmorContents(cloneArray(snapshot.armor()));
        inv.setExtraContents(cloneArray(snapshot.extra()));
        inv.setHeldItemSlot(Math.max(0, Math.min(8, snapshot.heldSlot())));

        for (ItemStack extraItem : carryOver) {
            Map<Integer, ItemStack> overflow = inv.addItem(extraItem);
            for (ItemStack drop : overflow.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), drop);
            }
        }
        deleteSnapshotFile(id);
    }

    private void collectNonControlItems(ItemStack[] items, List<ItemStack> out) {
        if (items == null) return;
        for (ItemStack item : items) {
            if (item != null && !item.getType().isAir() && !isControlItem(item)) {
                out.add(item.clone());
            }
        }
    }

    /**
     * Called on PlayerJoinEvent to recover a player's inventory if the server crashed while they were piloting.
     */
    public void recoverIfNeededOnJoin(Player player) {
        UUID id = player.getUniqueId();
        if (activeBackups.containsKey(id)) {
            return;
        }
        File file = snapshotFile(id);
        if (file.exists()) {
            restoreInventory(player);
            player.sendMessage(Component.text("[Aircrafts] ", NamedTextColor.AQUA, TextDecoration.BOLD)
                    .append(Component.text("Restored your saved inventory from your previous cockpit session.", NamedTextColor.GREEN)));
        }
    }

    /**
     * Restores inventories for all online pilots on plugin disable.
     */
    public void restoreAllOnlinePilots() {
        for (UUID id : List.copyOf(activeBackups.keySet())) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null && p.isOnline()) {
                restoreInventory(p);
            }
        }
    }

    /**
     * Extracts the flight control action from a hotbar item, or null if not a control item.
     */
    public ControlAction getControlAction(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        String raw = meta.getPersistentDataContainer().get(controlKey, PersistentDataType.STRING);
        if (raw == null) {
            return null;
        }
        try {
            return ControlAction.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public boolean isControlItem(ItemStack stack) {
        return getControlAction(stack) != null;
    }

    private void installFlightControls(Player player) {
        PlayerInventory inv = player.getInventory();
        inv.clear();

        // Slot 0 (Key 1): Throttle Down
        inv.setItem(0, makeControlItem(Material.RED_DYE, "throttle_down", ControlAction.THROTTLE_DOWN,
                Component.text("Throttle Down (-10%)", NamedTextColor.RED, TextDecoration.BOLD),
                List.of(Component.text("Right-click to decrease engine throttle", NamedTextColor.GRAY))));

        // Slot 1 (Key 2): Throttle Up
        inv.setItem(1, makeControlItem(Material.LIME_DYE, "throttle_up", ControlAction.THROTTLE_UP,
                Component.text("Throttle Up (+10%)", NamedTextColor.GREEN, TextDecoration.BOLD),
                List.of(Component.text("Right-click to increase engine throttle", NamedTextColor.GRAY))));

        // Slot 2 (Key 3): Landing Gear Lever
        inv.setItem(GEAR_LEVER_SLOT, makeControlItem(Material.LEVER, "gear_lever", ControlAction.TOGGLE_GEAR,
                Component.text("Landing Gear Lever", NamedTextColor.YELLOW, TextDecoration.BOLD),
                List.of(
                        Component.text("Right-click to deploy / retract landing gear", NamedTextColor.YELLOW),
                        Component.text("Must be DOWN to land safely!", NamedTextColor.GRAY)
                )));

        // Slot 4 (Key 5, CENTER): Vanilla Server Dialog Cockpit Menu
        inv.setItem(CENTER_COCKPIT_SLOT, makeControlItem(Material.COMPASS, "cockpit_mfd", ControlAction.COCKPIT_MENU,
                Component.text("Boeing 787 Cockpit", NamedTextColor.AQUA, TextDecoration.BOLD),
                List.of(
                        Component.text("Right-click to open the Vanilla Cockpit Menu", NamedTextColor.YELLOW),
                        Component.text("W/S = Pitch Up/Down • A/D = Steer", NamedTextColor.GRAY)
                )));

        // Slot 7 (Key 8): Real Game Inventory Chest
        inv.setItem(INVENTORY_CHEST_SLOT, makeControlItem(Material.CHEST, "pilot_flight_bag", ControlAction.OPEN_INVENTORY,
                Component.text("Real Inventory", NamedTextColor.GOLD, TextDecoration.BOLD),
                List.of(
                        Component.text("Right-click to access your real game inventory", NamedTextColor.YELLOW),
                        Component.text("Take or store items freely while onboard", NamedTextColor.GRAY)
                )));

        // Slot 8 (Key 9): Leave Cockpit
        inv.setItem(8, makeControlItem(Material.OAK_DOOR, "exit_cockpit", ControlAction.EXIT_COCKPIT,
                Component.text("Leave Cockpit", NamedTextColor.RED, TextDecoration.BOLD),
                List.of(Component.text("Right-click to leave cockpit & restore inventory", NamedTextColor.GRAY))));

        inv.setHeldItemSlot(CENTER_COCKPIT_SLOT);
    }

    private ItemStack makeControlItem(Material material, String customModelKey, ControlAction action,
                                      Component displayName, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        if (customModelKey != null && !customModelKey.isBlank()) {
            stack.setData(DataComponentTypes.ITEM_MODEL, Key.key("aircrafts", customModelKey));
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(displayName.decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream().map(c -> c.decoration(TextDecoration.ITALIC, false)).toList());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            meta.getPersistentDataContainer().set(controlKey, PersistentDataType.STRING, action.name());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack[] cloneArray(ItemStack[] src) {
        if (src == null) return new ItemStack[0];
        ItemStack[] copy = new ItemStack[src.length];
        for (int i = 0; i < src.length; i++) {
            copy[i] = src[i] == null ? null : src[i].clone();
        }
        return copy;
    }

    private File snapshotFile(UUID id) {
        return new File(backupDir, id.toString() + ".yml");
    }

    private void saveSnapshotToDisk(UUID id, SavedInventory snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("held-slot", snapshot.heldSlot());
        yaml.set("storage", List.of(replaceNulls(snapshot.storage())));
        yaml.set("armor", List.of(replaceNulls(snapshot.armor())));
        yaml.set("extra", List.of(replaceNulls(snapshot.extra())));
        try {
            yaml.save(snapshotFile(id));
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save pilot inventory backup for " + id, ex);
        }
    }

    private SavedInventory loadSnapshotFromDisk(UUID id) {
        File file = snapshotFile(id);
        if (!file.exists()) return null;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        int held = yaml.getInt("held-slot", 0);
        ItemStack[] storage = readStackList(yaml.getList("storage"), 36);
        ItemStack[] armor = readStackList(yaml.getList("armor"), 4);
        ItemStack[] extra = readStackList(yaml.getList("extra"), 1);
        return new SavedInventory(storage, armor, extra, held);
    }

    private void deleteSnapshotFile(UUID id) {
        File file = snapshotFile(id);
        if (file.exists()) {
            file.delete();
        }
    }

    private static ItemStack[] replaceNulls(ItemStack[] items) {
        ItemStack[] out = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) {
            out[i] = items[i] == null ? new ItemStack(Material.AIR) : items[i];
        }
        return out;
    }

    private static ItemStack[] readStackList(List<?> raw, int fallbackLen) {
        if (raw == null) return new ItemStack[fallbackLen];
        ItemStack[] out = new ItemStack[raw.size()];
        for (int i = 0; i < raw.size(); i++) {
            Object obj = raw.get(i);
            if (obj instanceof ItemStack is && !is.getType().isAir()) {
                out[i] = is;
            }
        }
        return out;
    }
}
