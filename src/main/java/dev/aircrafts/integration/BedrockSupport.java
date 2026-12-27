package dev.aircrafts.integration;

import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Lightweight Floodgate / Geyser Bedrock player detector (zero hard dependency).
 * Detects both linked Bedrock accounts (via FloodgateApi) and unlinked Floodgate UUIDs.
 */
public final class BedrockSupport {

    private static volatile boolean floodgateChecked = false;
    private static Object floodgateApiInstance = null;
    private static Method isFloodgatePlayerMethod = null;

    private BedrockSupport() {}

    public static boolean isBedrockPlayer(Player player) {
        if (player == null) return false;
        return isBedrockUuid(player.getUniqueId());
    }

    public static boolean isBedrockUuid(UUID uuid) {
        if (uuid == null) return false;
        initFloodgateIfNeeded();
        if (floodgateApiInstance != null && isFloodgatePlayerMethod != null) {
            try {
                Object result = isFloodgatePlayerMethod.invoke(floodgateApiInstance, uuid);
                if (Boolean.TRUE.equals(result)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        // Fallback for unlinked Floodgate players (UUID prefix 00000000-0000-0000-...)
        return uuid.getMostSignificantBits() == 0L;
    }

    private static void initFloodgateIfNeeded() {
        if (floodgateChecked) return;
        synchronized (BedrockSupport.class) {
            if (floodgateChecked) return;
            try {
                Class<?> apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                Method getInstance = apiClass.getMethod("getInstance");
                Object instance = getInstance.invoke(null);
                if (instance != null) {
                    floodgateApiInstance = instance;
                    isFloodgatePlayerMethod = apiClass.getMethod("isFloodgatePlayer", UUID.class);
                }
            } catch (Throwable ignored) {
                // Floodgate not installed — fallback UUID check remains active
            } finally {
                floodgateChecked = true;
            }
        }
    }
}
