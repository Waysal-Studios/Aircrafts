package dev.aircrafts.cockpit;

import dev.aircrafts.AircraftsPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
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
        COCKPIT_MENU,
        EXIT_COCKPIT
    }

    public static final int CENTER_COCKPIT_SLOT = 4;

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
     * Restores the player's backed-up inventory and clears the disk crash-recovery file.
     */
    public void restoreInventory(Player player) {
        UUID id = player.getUniqueId();
        SavedInventory snapshot = activeBackups.remove(id);
        if (snapshot == null) {
            snapshot = loadSnapshotFromDisk(id);
        }
        if (snapshot == null) {
            return;
        }
        PlayerInventory inv = player.getInventory();
        inv.clear();
        inv.setStorageContents(cloneArray(snapshot.storage()));
        inv.setArmorContents(cloneArray(snapshot.armor()));
        inv.setExtraContents(cloneArray(snapshot.extra()));
        inv.setHeldItemSlot(Math.max(0, Math.min(8, snapshot.heldSlot())));
        deleteSnapshotFile(id);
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
        inv.setItem(0, makeControlItem(Material.RED_DYE, ControlAction.THROTTLE_DOWN,
                Component.text("Throttle Down (-10%)", NamedTextColor.RED, TextDecoration.BOLD),
                List.of(Component.text("Right-click to decrease engine throttle", NamedTextColor.GRAY))));

        // Slot 1 (Key 2): Throttle Up
        inv.setItem(1, makeControlItem(Material.LIME_DYE, ControlAction.THROTTLE_UP,
                Component.text("Throttle Up (+10%)", NamedTextColor.GREEN, TextDecoration.BOLD),
                List.of(Component.text("Right-click to increase engine throttle", NamedTextColor.GRAY))));

        // Slot 4 (Key 5, CENTER): Vanilla Server Dialog Cockpit Menu
        inv.setItem(CENTER_COCKPIT_SLOT, makeControlItem(Material.COMPASS, ControlAction.COCKPIT_MENU,
                Component.text("Boeing 787 Cockpit", NamedTextColor.AQUA, TextDecoration.BOLD),
                List.of(
                        Component.text("Right-click to open the Vanilla Cockpit Menu", NamedTextColor.YELLOW),
                        Component.text("W/S = Pitch Up/Down • A/D = Steer", NamedTextColor.GRAY)
                )));

        // Slot 8 (Key 9): Leave Cockpit
        inv.setItem(8, makeControlItem(Material.OAK_DOOR, ControlAction.EXIT_COCKPIT,
                Component.text("Leave Cockpit", NamedTextColor.RED, TextDecoration.BOLD),
                List.of(Component.text("Right-click to leave cockpit & restore inventory", NamedTextColor.GRAY))));

        inv.setHeldItemSlot(CENTER_COCKPIT_SLOT);
    }

    private ItemStack makeControlItem(Material material, ControlAction action,
                                      Component displayName, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(displayName.decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream().map(c -> c.decoration(TextDecoration.ITALIC, false)).toList());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            if (action == ControlAction.COCKPIT_MENU) {
                meta.setEnchantmentGlintOverride(true);
            }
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
