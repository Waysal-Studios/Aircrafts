package dev.aircrafts.model;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Pure YAML persistence helper for saving and restoring spawned Boeing 787 aircraft
 * across server restarts ({@code plugins/Aircrafts/aircrafts.yml}).
 */
public final class AircraftStorage {

    public record SavedAircraftRecord(
            UUID aircraftId,
            String callsign,
            UUID ownerId,
            String ownerName,
            String worldName,
            double x,
            double y,
            double z,
            float yaw,
            int fuelCount,
            boolean routeRingsEnabled,
            String selectedTakeoffRunwayName,
            boolean selectedTakeoffRunwayReverse,
            String destinationRunwayName,
            boolean destinationRunwayReverse,
            boolean autopilotTargetSet,
            double autopilotTargetX,
            double autopilotTargetY,
            double autopilotTargetZ
    ) {
        public static SavedAircraftRecord fromLive(Boeing787Aircraft ac) {
            return new SavedAircraftRecord(
                    ac.getAircraftId(),
                    ac.getCallsign(),
                    ac.getOwnerId(),
                    ac.getOwnerName(),
                    ac.getWorld() != null ? ac.getWorld().getName() : "world",
                    ac.getX(),
                    ac.getY(),
                    ac.getZ(),
                    ac.getYaw(),
                    ac.getFuelCount(),
                    ac.isRouteRingsEnabled(),
                    ac.getSelectedTakeoffRunwayName(),
                    ac.isSelectedTakeoffRunwayReverse(),
                    ac.getDestinationRunwayName(),
                    ac.isDestinationRunwayReverse(),
                    ac.isAutopilotTargetSet(),
                    ac.getAutopilotTargetX(),
                    ac.getAutopilotTargetY(),
                    ac.getAutopilotTargetZ()
            );
        }
    }

    private AircraftStorage() {}

    public static List<SavedAircraftRecord> readAll(File file) {
        List<SavedAircraftRecord> result = new ArrayList<>();
        if (file == null || !file.exists()) {
            return result;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("aircrafts");
        if (section == null) {
            return result;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(key);
            if (s == null) continue;
            try {
                UUID aircraftId = UUID.fromString(s.getString("id", key));
                String callsign = s.getString("callsign", "B787-780");
                UUID ownerId = UUID.fromString(s.getString("ownerId", new UUID(0, 0).toString()));
                String ownerName = s.getString("ownerName", "Unknown");
                String worldName = s.getString("world", "world");
                double x = s.getDouble("x", 0.0);
                double y = s.getDouble("y", 64.0);
                double z = s.getDouble("z", 0.0);
                float yaw = (float) s.getDouble("yaw", 0.0);
                int fuel = Math.max(0, s.getInt("fuel", 0));
                boolean rings = s.getBoolean("routeRingsEnabled", true);
                String takeoffRwy = s.getString("takeoffRunway", null);
                boolean takeoffRev = s.getBoolean("takeoffRunwayReverse", false);
                String destRwy = s.getString("destinationRunway", null);
                boolean destRev = s.getBoolean("destinationRunwayReverse", false);
                boolean apSet = s.getBoolean("autopilotTargetSet", false);
                double apX = s.getDouble("autopilotTarget.x", 0.0);
                double apY = s.getDouble("autopilotTarget.y", 64.0);
                double apZ = s.getDouble("autopilotTarget.z", 0.0);

                result.add(new SavedAircraftRecord(
                        aircraftId, callsign, ownerId, ownerName, worldName,
                        x, y, z, yaw, fuel, rings,
                        takeoffRwy, takeoffRev, destRwy, destRev,
                        apSet, apX, apY, apZ
                ));
            } catch (IllegalArgumentException ignored) {
                // Skip corrupted UUID entry
            }
        }
        return result;
    }

    public static boolean writeAll(File file, Collection<SavedAircraftRecord> records) {
        if (file == null) return false;
        if (file.getParentFile() != null && !file.getParentFile().exists()) {
            file.getParentFile().mkdirs();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (SavedAircraftRecord r : records) {
            String p = "aircrafts." + r.aircraftId();
            yaml.set(p + ".id", r.aircraftId().toString());
            yaml.set(p + ".callsign", r.callsign());
            yaml.set(p + ".ownerId", r.ownerId().toString());
            yaml.set(p + ".ownerName", r.ownerName());
            yaml.set(p + ".world", r.worldName());
            yaml.set(p + ".x", r.x());
            yaml.set(p + ".y", r.y());
            yaml.set(p + ".z", r.z());
            yaml.set(p + ".yaw", r.yaw());
            yaml.set(p + ".fuel", r.fuelCount());
            yaml.set(p + ".routeRingsEnabled", r.routeRingsEnabled());
            if (r.selectedTakeoffRunwayName() != null) {
                yaml.set(p + ".takeoffRunway", r.selectedTakeoffRunwayName());
                yaml.set(p + ".takeoffRunwayReverse", r.selectedTakeoffRunwayReverse());
            }
            if (r.destinationRunwayName() != null) {
                yaml.set(p + ".destinationRunway", r.destinationRunwayName());
                yaml.set(p + ".destinationRunwayReverse", r.destinationRunwayReverse());
            }
            yaml.set(p + ".autopilotTargetSet", r.autopilotTargetSet());
            if (r.autopilotTargetSet()) {
                yaml.set(p + ".autopilotTarget.x", r.autopilotTargetX());
                yaml.set(p + ".autopilotTarget.y", r.autopilotTargetY());
                yaml.set(p + ".autopilotTarget.z", r.autopilotTargetZ());
            }
        }
        try {
            yaml.save(file);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }
}
