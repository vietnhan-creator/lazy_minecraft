# BotManager

BotManager is a client-side Fabric mod for Minecraft `1.21.8` focused on visual automation.

Instead of writing scripts, you build small in-game pipelines by connecting nodes such as mining, crafting, smelting, movement, and container transfer. The goal is to make repetitive survival tasks easier to prototype, easier to understand, and easier to tweak while you are still in the game.

## Status

BotManager is currently in **beta**.

The core idea is already working, but the project is still early and not every node is equally mature yet. A few nodes are already usable for real gameplay, while others still need more edge-case handling and polish before they can be called fully reliable.

If something feels rough around the edges, that is expected for now.

## What It Does

- Build automation flows with a drag-and-drop node editor
- Run pipelines in-game with a lightweight orchestrator
- Discover and manage nearby containers
- Move items in and out of supported storage blocks
- Automate mining, crafting, and smelting steps
- Show runtime state through HUD and GUI screens

## What Uses Baritone

BotManager uses **Baritone** for the parts it already does very well, mainly movement, pathing, and navigation support.

The node system itself is not just a thin wrapper around Baritone. Pipeline execution, node state handling, container management, crafting flow, smelting flow, GUI tools, and most automation behavior are implemented inside BotManager itself. In other words, Baritone is an important dependency, but the automation logic and workflow layer are built by this mod.

## Currently Available Nodes

- `Goto`
- `Store Items`
- `Take Items`
- `Auto Mine`
- `Auto Craft`
- `Auto Smelt`

## Current Focus

Right now the project is mainly focused on making a small set of nodes work well in actual survival use before expanding into a much larger node library.

That means stability is more important than feature count at this stage.

## Screenshots

### Overview

![Overview](docs/images/z7726294344033_eb15a0be107d262aa748c700bad863c1.jpg)

A simple control panel for starting or stopping the active pipeline, checking the current node, and watching the current runtime status.

### Containers

![Containers](docs/images/z7726294356277_0a09e0d10f66002a6b034bf399372376.jpg)

Nearby storage discovery, managed container registration, filtering, and quick navigation back to saved locations.

### Settings

![Settings](docs/images/z7726294347521_02b892e868979fb123b40ba52942b87f.jpg)

Scan radius, nametag range, hotkeys, auto-eat settings, and profile-level configuration from one place.

### Node Editor

![Node Editor](docs/images/z7726294347474_d491704e0b5fbcf74c8ec3209fa501fe.jpg)

A visual pipeline layout where nodes can be linked together into a repeatable automation flow with undo and redo support.

## Important Limitations

- This is still a beta build, so some nodes are more stable than others.
- Container transfer automation currently targets the chest-like containers that fit the existing transfer flow, mainly chests and barrels.
- Recipe unlock fallback is designed around integrated singleplayer behavior and may not behave the same on every multiplayer server.
- The project does not currently include an automated test suite.

## Tech Notes

- Minecraft `1.21.8`
- Fabric Loader + Fabric API
- Java `21`
- Baritone API `1.15.0`

## Project Direction

The long-term direction is a practical visual automation tool for Minecraft players who want something more flexible than one-click macros, but much easier to work with than writing a full bot from scratch.

For now, the project is intentionally staying focused: fewer nodes, clearer behavior, and steady iteration.
