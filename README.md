# Lootr Polymer Patch

A server-side [Polymer](https://modrinth.com/mod/polymer) patch for [Lootr](https://modrinth.com/mod/lootr) 1.23.x on Minecraft 26.1.2. Players without the mod, Polymer or a resource pack can see, place and open Lootr's loot containers. Only the server needs anything installed.

## Install

Server needs Java 25, Fabric Loader 0.19.5+, Fabric API, Polymer 0.16.x and Lootr 1.23.x.

Clients need nothing. Polymer builds the pack from the jar's own assets; enable AutoHost (`config/polymer/auto-host.json`, `"enabled": true`) and restart, or run `/polymer generate-pack` and host the zip yourself. Without the pack the chests still work but render as exposed copper chests.

## Limitations

- Lootr's chest minecart wears Lootr's closed or opened chest art per player, but it is still drawn by the client's own minecart renderer, so its chest has vanilla's chest proportions rather than Lootr's chest block entity model.
- Vanilla single exposed copper chests look like Lootr's exposed copper chest while the pack is loaded, because their sprite is the one blanked for the carrier. This is done instead of using a barrier as a donor to retain the same hitbox as chests as opposed to a full block.
- Lootr's decorated pot is drawn with Lootr's gold-rim looks, per-player opened state, countdown wobble and unopened particles. Its client-side carrier is a barrier, so a vanilla client sees full-block collision for the pot; the server still uses Lootr's own pot shape, interaction and breaking rules.

## Building

```
gradle build
```

The jar lands in `build/libs/`. Lootr has no public maven repository, so the build takes the jar named by `lootr_file` in `gradle.properties` (by default from the sibling dev instance's `run/mods`).
