package dev.aircrafts;

import dev.aircrafts.airport.AirportBuilder;
import dev.aircrafts.cockpit.CockpitMenu;
import dev.aircrafts.cockpit.PilotInventoryManager;
import dev.aircrafts.command.AircraftCommand;
import dev.aircrafts.config.AircraftsConfig;
import dev.aircrafts.flight.AircraftManager;
import dev.aircrafts.fuel.OilFuelManager;
import dev.aircrafts.integration.AircraftBlueMapBridge;
import dev.aircrafts.integration.AircraftResourcePackInstaller;
import dev.aircrafts.listener.AircraftListener;
import dev.aircrafts.runway.RunwayBuilder;
import dev.aircrafts.runway.RunwayRegistry;
import org.bukkit.NamespacedKey;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Aircrafts — Standalone PaperMC 26.4 Boeing 787 Dreamliner plugin.
 * Features a custom 3D Boeing 787 model & texture pushed automatically to ResourcePackManager,
 * independent aircraft physics (no player Elytra needed), 10 passenger seats + 1 cockpit seat,
 * temporary pilot inventory backup & hotbar flight controls (Center Slot = Vanilla Cockpit Dialog),
 * 25,000-rocket fuel tank, GPWS terrain pull-up alerts, saved runways & 2000m builder, and 60 FPS BlueMap tracking.
 */
public final class AircraftsPlugin extends JavaPlugin {

    private AircraftsConfig pluginConfig;
    private NamespacedKey aircraftIdKey;
    private NamespacedKey aircraftRoleKey;

    private PilotInventoryManager pilotInventoryManager;
    private OilFuelManager oilFuelManager;
    private RunwayRegistry runwayRegistry;
    private RunwayBuilder runwayBuilder;
    private AirportBuilder airportBuilder;
    private AircraftResourcePackInstaller resourcePackInstaller;
    private AircraftManager aircraftManager;
    private CockpitMenu cockpitMenu;
    private AircraftBlueMapBridge blueMapBridge;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.pluginConfig = new AircraftsConfig(getConfig(), getLogger());
        this.aircraftIdKey = new NamespacedKey(this, "aircraft_id");
        this.aircraftRoleKey = new NamespacedKey(this, "aircraft_role");

        this.pilotInventoryManager = new PilotInventoryManager(this);
        this.oilFuelManager = new OilFuelManager(this);
        this.oilFuelManager.registerCraftingRecipe();

        this.runwayRegistry = new RunwayRegistry(this);
        this.runwayRegistry.loadAll();
        this.runwayBuilder = new RunwayBuilder(this);
        this.airportBuilder = new AirportBuilder(this, runwayRegistry);
        this.resourcePackInstaller = new AircraftResourcePackInstaller(this);
        this.aircraftManager = new AircraftManager(this, pilotInventoryManager, runwayRegistry);
        this.cockpitMenu = new CockpitMenu(this, aircraftManager, pilotInventoryManager,
                oilFuelManager, runwayRegistry, runwayBuilder, airportBuilder, resourcePackInstaller);

        AircraftListener listener = new AircraftListener(this, aircraftManager, pilotInventoryManager,
                oilFuelManager, cockpitMenu, runwayRegistry);
        getServer().getPluginManager().registerEvents(listener, this);

        AircraftCommand cmd = new AircraftCommand(this, aircraftManager, pilotInventoryManager, oilFuelManager, cockpitMenu,
                runwayRegistry, runwayBuilder, airportBuilder, resourcePackInstaller);
        PluginCommand pluginCmd = getCommand("aircraft");
        if (pluginCmd != null) {
            pluginCmd.setExecutor(cmd);
            pluginCmd.setTabCompleter(cmd);
        }

        // Restore all persisted Boeing 787 aircraft from aircrafts.yml & start 20Hz simulation loop
        this.aircraftManager.loadSavedAircrafts();
        this.aircraftManager.start();

        // Package & push Aircrafts-Boeing787.zip (texture + 3D models + GPWS audio) to ResourcePackManager/mixer/
        this.resourcePackInstaller.installOnStartup();

        // Optional real-time 60 FPS BlueMap integration
        if (getServer().getPluginManager().getPlugin("BlueMap") != null) {
            try {
                this.blueMapBridge = new AircraftBlueMapBridge(this, aircraftManager);
                this.blueMapBridge.register();
            } catch (Throwable t) {
                getLogger().warning("BlueMap detected but failed to hook: " + t.getMessage());
            }
        }

        getLogger().info("Aircrafts " + getPluginMeta().getVersion()
                + " enabled! Short Boeing 787 ready (10 passenger seats, 25,000 fuel tank, Vanilla Cockpit UI).");
    }

    @Override
    public void onDisable() {
        if (blueMapBridge != null) {
            blueMapBridge.unregister();
            blueMapBridge = null;
        }
        if (runwayBuilder != null) {
            runwayBuilder.cancelAll();
        }
        if (airportBuilder != null) {
            airportBuilder.shutdown();
        }
        if (aircraftManager != null) {
            aircraftManager.stop();
            aircraftManager.saveAllAircrafts();
            aircraftManager.despawnAll();
        }
        if (pilotInventoryManager != null) {
            pilotInventoryManager.restoreAllOnlinePilots();
        }
        if (oilFuelManager != null) {
            oilFuelManager.unregisterCraftingRecipe();
        }
        if (runwayRegistry != null) {
            runwayRegistry.saveAll();
        }
    }

    public void reloadPluginConfig() {
        reloadConfig();
        this.pluginConfig = new AircraftsConfig(getConfig(), getLogger());
        if (blueMapBridge != null) {
            blueMapBridge.restartSyncTask();
        }
    }

    public AircraftsConfig getPluginConfig() {
        return pluginConfig;
    }

    public NamespacedKey getAircraftIdKey() {
        return aircraftIdKey;
    }

    public NamespacedKey getAircraftRoleKey() {
        return aircraftRoleKey;
    }

    public AircraftBlueMapBridge getBlueMapBridge() {
        return blueMapBridge;
    }
}
