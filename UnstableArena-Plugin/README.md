# UnstableArena 1.1.0

An Unstable SMP-inspired PvP battle arena plugin for Paper 1.21.11 (Java 21).

## Features

- `/spawn` opens a menu to choose enemy count (1–10), teammate count (0–5), and a creator-inspired kit.
- `/fightstop` ends the current battle and restores the player's original location, inventory, game mode, health, food, and experience.
- Enemy and ally fighters use five combat roles: sword, ranged, axe, tank, and crystal PvP.
- Bots acquire targets, strafe, occasionally dodge, recover health, and ranged bots fire arrows. Crystal specialists place a brief visual end-crystal attack on arena obsidian pads.
- Teammates prioritize enemies that have recently attacked the player or a teammate. Shield fighters can reduce incoming damage with timed blocks.
- Friendly-fire protection applies to bot melee and bot-fired projectiles.
- A generated city-style arena includes several buildings, rooftops, cover, roads, and a watchtower.

## Real player models and skins (recommended)

Install **Citizens** on the Paper server alongside this plugin. Citizens is an optional soft dependency, so the arena still starts without it. When Citizens is enabled, the plugin creates player-type NPCs and asks Citizens to apply the Minecraft skins configured in `src/main/resources/config.yml`.

The default skin names are `Wemmbu`, `ParrotX2`, `SpokeIsHere`, and `FlameFrags`. These are Minecraft account-name lookups, not custom skin files. If a creator uses a different Minecraft username, edit the matching value under `skins:`. Skin fetching depends on Citizens/Mojang profile availability.

Without Citizens, the plugin uses equipped adult zombie fallback fighters with creator player-head helmets. The fallback still has combat roles, targeting, strafing/dodging, ranged arrows, ally support, and friendly-fire handling, but it does not display a full player skin/model.

Citizens API docs: https://wiki.citizensnpcs.co/API
Citizens skin docs: https://wiki.citizensnpcs.co/Skins

## Build

1. Upload the contents of this folder to a GitHub repository (keep `.github/workflows/build.yml`).
2. Open the repository's **Actions** tab.
3. Run **Build UnstableArena Plugin**, or push a commit to `main`.
4. Open the successful workflow run and download the `UnstableArena-Plugin` artifact.
5. Put `UnstableArena-1.1.0.jar` in the server's `plugins` folder.
6. Also install Citizens if you want the full player-shaped NPCs and creator skins.
7. Restart the server.

The plugin creates a separate world named `unstable_arena` the first time it starts. It does not replace the server's normal spawn world.

## Commands

- `/spawn` — configure and start a battle.
- `/fightstop` — stop your current battle.

Permission: `unstablearena.play` (default: everyone).

## Notes

- Only one battle can run at a time in this version.
- The creator kits are fan-made gameplay interpretations, not official kits endorsed by the creators.
- Run a test battle on a backup/test server before using it on a live server.
