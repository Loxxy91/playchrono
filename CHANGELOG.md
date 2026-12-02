# Changelog

## 1.0.0 — first release

- **Playtime, measured honestly**: game open, active and AFK time (5 minutes without input, the whole idle stretch is
  reclassified retroactively), sessions, daily streaks and records. Stats start the day you install the mod.
- **Schedule**: hour-by-hour timeline of each day, weekday × hour heatmap, year calendar, usual start and end time.
- **28 screen states** (title screen, server list, inventory, chests, chat, pause, death screen…), servers, worlds,
  Realms and LAN games, with a detailed page per server or world: first connection, sessions, ping, players online,
  deaths, disconnect reasons, biomes, hours and recent sessions.
- **Versions and loaders**: time per Minecraft version (snapshots included) and per loader, month by month, installed
  mods.
- **Exploration**: distance per movement mode, dimensions, biome collection, weather, in-game time of day, records
  (highest, deepest, farthest, top speed) and a death log with coordinates.
- **Inputs and performance**: keyboard heatmap (QWERTY or AZERTY), clicks, mouse distance, actions per minute,
  favourite commands (name only), FPS, freezes, peak RAM, startup and world-join times.
- **Odd stats**: how many of the death messages you saw in chat were about you, your favourite way to die, what kills
  the most around you, your jumps stacked in Eiffel Towers, AFK time in films, hours sorting chests, loading screens
  in coffee breaks…
- **Backups**: set `backup.dir` (OneDrive, Google Drive, a USB stick…) and a `.zip` of all your stats is written there
  every day and when the game closes. One-click download from the dashboard, or `java -jar playchrono.jar backup`.
- **Restore on a new computer**: drop the `.zip` into `~/.playchrono/restore/` and start the game. Restores merge and
  never overwrite, and a chat message confirms how many sessions came back.
- **Updates keep everything**: your stats live outside the jar. Before a newer version first runs, the whole data
  folder is copied to `~/.playchrono/backups/` (3 kept), then a chat message confirms that all your sessions are
  there.
- **Minecraft-style dashboard** (F8): block-landscape header (day and night), item-slot tiles, a hotbar to switch
  tabs, light and dark themes, seasonal themes (Christmas, New Year, Easter, Halloween), live refresh, your name and
  head in the corner, 10 languages.
- **Private by design**: everything stays on your computer. The only network request downloads your own skin from
  Mojang (`dashboard.skin=false` turns it off). Chat content and command arguments are never recorded.
- One jar for Fabric, Quilt, Forge and NeoForge, Minecraft 1.20 to 26.3, no dependencies, no mixins. GPL-3.0.
