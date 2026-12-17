package dev.aircrafts.fuel;

import dev.aircrafts.AircraftsPlugin;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.Map;

/**
 * Manages the custom textured Aviation Oil Fuel item ({@code aircrafts:oil_fuel}),
 * its shaped crafting recipe (1 Coal center + 4 Water Buckets N/S/E/W),
 * and {@code /airplane oil <amount>} distribution.
 */
public final class OilFuelManager {

    public static final String MODEL_KEY_OIL_FUEL = "oil_fuel";
    public static final int MAX_GIVE_AMOUNT = 25000;

    private final AircraftsPlugin plugin;
    private final NamespacedKey oilFuelKey;
    private final NamespacedKey oilRecipeKey;

    public OilFuelManager(AircraftsPlugin plugin) {
        this.plugin = plugin;
        this.oilFuelKey = new NamespacedKey(plugin, "oil_fuel");
        this.oilRecipeKey = new NamespacedKey(plugin, "oil_fuel_recipe");
    }

    public NamespacedKey getOilRecipeKey() {
        return oilRecipeKey;
    }

    /**
     * Creates a stack of custom-textured Aviation Oil Fuel canisters.
     */
    public ItemStack createOilFuelItem(int amount) {
        int clamped = Math.max(1, Math.min(64, amount));
        ItemStack stack = new ItemStack(Material.PAPER, clamped);
        stack.setData(DataComponentTypes.ITEM_MODEL, Key.key("aircrafts", MODEL_KEY_OIL_FUEL));

        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("Aviation Oil Fuel", NamedTextColor.GOLD, TextDecoration.BOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("Jet-A1 Fuel for Boeing 787 Aircraft", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("Right-click a Boeing 787 or use /airplane fuel to refuel!", NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("Craft: 1 Coal (Center) + 4 Water Buckets (Top/Bottom/Left/Right)", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false)
            ));
            meta.getPersistentDataContainer().set(oilFuelKey, PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /**
     * Returns true if {@code stack} is a custom Aviation Oil Fuel item.
     */
    public boolean isOilFuel(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return false;
        Byte tag = meta.getPersistentDataContainer().get(oilFuelKey, PersistentDataType.BYTE);
        return tag != null && tag == (byte) 1;
    }

    /**
     * Registers the shaped recipe:
     * <pre>
     *   [ ] [W] [ ]
     *   [W] [C] [W]
     *   [ ] [W] [ ]
     * </pre>
     * where C = Coal (or Charcoal) and W = Water Bucket.
     */
    public void registerCraftingRecipe() {
        Bukkit.removeRecipe(oilRecipeKey);
        ShapedRecipe recipe = new ShapedRecipe(oilRecipeKey, createOilFuelItem(1));
        recipe.shape(" W ", "WCW", " W ");
        recipe.setIngredient('C', new RecipeChoice.MaterialChoice(Material.COAL, Material.CHARCOAL));
        recipe.setIngredient('W', Material.WATER_BUCKET);
        Bukkit.addRecipe(recipe);
    }

    public void unregisterCraftingRecipe() {
        Bukkit.removeRecipe(oilRecipeKey);
    }

    /**
     * Gives {@code amount} Aviation Oil Fuel items to {@code player} across 64-stacks.
     */
    public int giveOilFuel(Player player, int requestedAmount) {
        int amount = Math.max(1, Math.min(MAX_GIVE_AMOUNT, requestedAmount));
        int remaining = amount;
        int addedTotal = 0;

        while (remaining > 0) {
            int batch = Math.min(64, remaining);
            Map<Integer, ItemStack> overflow = player.getInventory().addItem(createOilFuelItem(batch));
            int notFit = overflow.values().stream().mapToInt(ItemStack::getAmount).sum();
            addedTotal += (batch - notFit);
            remaining -= batch;
            if (notFit > 0) {
                break;
            }
        }
        return addedTotal;
    }
}
