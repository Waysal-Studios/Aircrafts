package dev.aircrafts.hud;

import dev.aircrafts.integration.BedrockSupport;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Player;

/**
 * Custom textured aviation HUD & Cockpit Menu glyph helpers backed by {@code assets/aircrafts/font/hud.json}.
 * Automatically uses crisp bitmap sprites on Java Edition and clean Unicode fallbacks on Bedrock Edition (Geyser).
 */
public final class HudTheme {

    public static final Key DEFAULT_FONT = Key.key("minecraft", "default");
    public static final Key HUD_FONT = Key.key("aircrafts", "hud");

    public static final String GLYPH_787_BADGE = "\uE700";
    public static final String GLYPH_SPEED = "\uE701";
    public static final String GLYPH_ALTITUDE = "\uE702";
    public static final String GLYPH_COMPASS = "\uE703";
    public static final String GLYPH_ENGINE = "\uE704";
    public static final String GLYPH_GEAR = "\uE705";
    public static final String GLYPH_FUEL = "\uE706";
    public static final String GLYPH_AUTOPILOT = "\uE707";
    public static final String GLYPH_WARNING = "\uE708";
    public static final String GLYPH_AIRPORT = "\uE709";
    public static final String GLYPH_BAR_CYAN = "\uE70A";
    public static final String GLYPH_BAR_GREEN = "\uE70B";
    public static final String GLYPH_BAR_AMBER = "\uE70C";
    public static final String GLYPH_BAR_EMPTY = "\uE70D";

    // Distinct high-contrast color palette for every telemetry type
    public static final TextColor COL_SPEED = TextColor.color(0x38F2A6);      // Emerald-Cyan
    public static final TextColor COL_ALTITUDE = TextColor.color(0x5CC8FF);   // Sky Blue
    public static final TextColor COL_VS_CLIMB = TextColor.color(0x6EF57A);   // Lime Climb
    public static final TextColor COL_VS_DESC = TextColor.color(0xFFB84D);    // Amber Descent
    public static final TextColor COL_HEADING = TextColor.color(0xD29BFF);    // Lavender Purple
    public static final TextColor COL_ATTITUDE = TextColor.color(0xFFE066);   // Aviation Yellow
    public static final TextColor COL_ENGINE = TextColor.color(0xFFAA33);     // Turbine Orange-Gold
    public static final TextColor COL_GEAR = TextColor.color(0x4ADE80);       // 3-Green
    public static final TextColor COL_FUEL = TextColor.color(0xFF9E2C);       // Jet-A1 Amber
    public static final TextColor COL_CABIN = TextColor.color(0xF9A8D4);      // Soft Cabin Pink
    public static final TextColor COL_ROUTE = TextColor.color(0x38BDF8);      // Nav Aqua
    public static final TextColor COL_TAXI = TextColor.color(0xFACC15);       // Taxiway Yellow
    public static final TextColor COL_ALERT = TextColor.color(0xFF4D4D);      // Master Warning Red

    private HudTheme() {}

    public static boolean useCustomFont(Player player) {
        return player != null && !BedrockSupport.isBedrockPlayer(player);
    }

    public static Component icon(boolean customFont, String glyph, String fallback, TextColor fallbackColor) {
        if (customFont) {
            return Component.empty().font(DEFAULT_FONT)
                    .append(Component.text(glyph, NamedTextColor.WHITE).font(HUD_FONT))
                    .append(Component.text(" "));
        }
        return Component.text(fallback + " ", fallbackColor);
    }

    public static Component progressBar(boolean customFont, double ratio, int segments, String filledGlyph, TextColor fallbackColor) {
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        int filled = (int) Math.round(clamped * segments);
        if (customFont) {
            StringBuilder sb = new StringBuilder(segments);
            for (int i = 0; i < segments; i++) {
                sb.append(i < filled ? filledGlyph : GLYPH_BAR_EMPTY);
            }
            return Component.empty().font(DEFAULT_FONT)
                    .append(Component.text(sb.toString(), NamedTextColor.WHITE).font(HUD_FONT));
        }
        StringBuilder on = new StringBuilder();
        StringBuilder off = new StringBuilder();
        for (int i = 0; i < segments; i++) {
            if (i < filled) on.append("█");
            else off.append("░");
        }
        return Component.text(on.toString(), fallbackColor)
                .append(Component.text(off.toString(), NamedTextColor.DARK_GRAY));
    }
}
