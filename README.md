# Aircrafts (PaperMC 26.4.1)

Standalone PaperMC 26.4.1 Boeing 787 Dreamliner aircraft plugin with realistic flight physics, independent rigid-body flight (no Elytra required), 10 passenger seats + 1 cockpit seat, temporary pilot inventory swap & 5-icon hotbar controls (including a Real Inventory chest button), Minecraft Vanilla Server Dialog cockpit menus, auto-taxi to the opposite runway end, craftable Aviation Oil Fuel (up to 25,000 tank capacity), 3D navigation route circles, GPWS terrain pull-up alerts, saved runways & 2.5km widebody runway builder with full block-recovering undo, ResourcePackManager auto-push, and 60 FPS BlueMap live tracking.

## Features
- **Short Boeing 787 Dreamliner 3D Model & Resource Pack:** Automatically packages `Aircrafts-Boeing787.zip` (3D ground/airborne models, custom Boeing 787 texture, Aviation Oil Fuel canister texture, and GPWS voice audio) into `plugins/ResourcePackManager/mixer/` and reloads ResourcePackManager on startup.
- **1 Cockpit Seat + 10 Passenger Seats (`1A`–`5B`):** Right-click the front cockpit area to pilot or mid-fuselage to board as a passenger.
- **Pilot Controls:**
  - **On ground:** `W` taxi forward, `S` reverse/pushback, `A`/`D` nose-wheel steering.
  - **In flight:** `W`/`S` pitch nose up/down, `A`/`D` bank & steer, `Shift` airbrakes / wheel brakes on landing rollout.
  - **Hotbar (original inventory safely backed up & restored on exit):** Slot 1 Throttle Down, Slot 2 Throttle Up, Slot 5 (Center) Vanilla Glass Cockpit Menu, Slot 9 Leave Cockpit.
- **Aviation Oil Fuel (25,000 Tank Capacity):**
  - Craft with **1 Coal** (center) + **4 Water Buckets** (top, bottom, left, right), or run `/airplane oil <amount>`.
  - Right-click a Boeing 787 while holding Oil Fuel (or `Shift + Right-Click` to load all) or use `/airplane fuel`.
- **Autopilot, Runways & 3D Route Navigation Circles:**
  - ~1500m takeoff roll, ~1700m landing rollout + post-landing taxi, `Y=500` high-speed jetliner cruise (`85–110 blocks/sec`), 1400m straight-in terrain-checked ILS autoland, glowing 3D route circles in the sky, `/airplane runway` 2000m builder, and automatic one-time runway migration from legacy `plugins/ElytraFly/runways.yml` into `plugins/Aircrafts/runways.yml`.
- **Crash Physics & Smart GPWS:** Crashes trigger fuel-scaled fireballs and permanently destroy the aircraft; GPWS alerts for water, lava, walls, and steep terrain dives while suppressing false ground alarms on safe landing descents.

## Commands (`/airplane` or `/aircraft`)
- `/airplane spawn [callsign]` — Spawn a Boeing 787
- `/airplane remove [all]` — Remove nearest (or all) Boeing 787s
- `/airplane oil [amount]` — Give custom-textured Aviation Oil Fuel
- `/airplane cockpit` — Open the Vanilla Glass Cockpit Menu
- `/airplane fuel` — Manage onboard 25,000-unit fuel tank
- `/airplane rings` — Toggle 3D sky route navigation circles
- `/airplane runway [2000]` / `/airplane block [name]` — Build or mark runways
- `/airplane rpm` — Push Boeing 787 + Oil Fuel resource pack to ResourcePackManager & reload

## Local Build
Requires JDK 25:
```bash
./gradlew clean build
```
Output JAR: `build/libs/Aircrafts-<version>.jar`
