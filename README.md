# BotManager

BotManager is a client-side Fabric mod for Minecraft `1.21.8` that lets you build simple automation pipelines in-game with a drag-and-drop node editor.

Current node types:

- `Goto`
- `Store Items`
- `Take Items`
- `Auto Mine`
- `Auto Craft`
- `Auto Smelt`

Current major systems:

- Pipeline execution through `Orchestrator`
- Visual pipeline editing in `NodeEditorScreen`
- Container discovery and registry with saved filter profiles
- HUD/ESP overlays for runtime status and nearby containers
- Baritone-backed movement and pathing

Important current limitations:

- Container transfer automation currently supports the chest-like containers that match the existing transfer flow, primarily chests and barrels.
- Recipe unlock fallback is designed around integrated singleplayer behavior and may not behave the same on every multiplayer server.
- The project currently has no automated test suite.
