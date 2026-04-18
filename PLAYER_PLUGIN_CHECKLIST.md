# Player Plugin Architecture Checklist

Goal: make playback backend selection a real plugin boundary so the app can keep a clean Apache-2.0 core while a BACKEND-backed player can live as an optional add-on.

## Handoff Status

This repo is currently mid-refactor. Another agent should assume the branch does not compile yet.

Already done:

- [x] Added shared plugin payload shapes in `shared/model.scala`
- [x] Added a shell plugin SPI in `shell/ElectronShellPlayerPlugins.scala`
- [x] Added a first-cut BACKEND plugin wrapper in `shell/BackendPlayerPlugin.scala`
- [x] Added runtime state for attached/active player plugin ids
- [x] Rewired `ElectronShellRuntime.scala` to build a `playerPlugins` registry instead of storing a direct BACKEND addon
- [x] Rewired `ElectronShellRuntimeContexts.scala` and `ElectronShellRuntimeKernel.scala` away from the direct addon field

Compile blockers right now:

- [ ] `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerRuntime.scala` was deleted and must be reintroduced as the generic plugin manager
- [ ] `shell/src/main/scala/metalsmediaplayer/shell/BackendPlayerPlugin.scala` still needs a quick compile pass and likely needs `import scala.scalajs.js`
- [ ] `electron/main.mjs` still eagerly assumes the old BACKEND global and has not yet been made plugin-aware
- [ ] `ElectronShellLifecycleRuntime.scala` still needs to be rewired to the new manager API

Immediate next actions for a pickup agent:

1. Recreate `ElectronShellPlayerRuntime.scala` as a generic manager over `PlayerPlugin`.
2. Make `ElectronShellLifecycleRuntime.scala` call manager-backed methods instead of BACKEND-specific ones.
3. Make `electron/main.mjs` register optional player add-ons through a neutral global such as `__playerPluginAddons`.
4. Compile with MCP and fix fallout in shell/preload/renderer decoding.

## Current State

- The shell runtime hard-codes BACKEND as the player backend.
- Electron bootstrap eagerly loads the BACKEND native addon:
  - `electron/main.mjs`
- Shell runtime stores the addon directly:
  - `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntime.scala`
- Generic IPC commands (`player:*`) route straight to BACKEND-native operations:
  - `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellLifecycleRuntime.scala`
  - `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerRuntime.scala`
- The JS facade type is BACKEND-shaped, not plugin-shaped:
  - `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellInterop.scala`
- Shared playback models do not identify which backend produced a snapshot:
  - `shared/src/main/scala/metalsmediaplayer/shared/model.scala`
- Packaging still bundles `target/backend/**/*` wholesale:
  - `package.json`
  - `scripts/fetch_backend.sh`

## Constraints

- Use MCP for Scala compilation.
- Keep current renderer-facing playback commands working unless there is a strong reason to change them.
- Minimize UI churn; this task is about architecture first.
- Do not break current BACKEND playback while extracting the boundary.

## Proposed Architecture

### 1. Shared model changes

- Add a small plugin descriptor type in `shared/model.scala`, for example:
  - `PlayerPluginDescriptor(id, name, kind, bundled, available)`
- Add plugin identity to playback lifecycle payloads:
  - `PlaybackSnapshot.pluginId: Option[String]`
  - `PlayerPrepareRequest.pluginId: Option[String]`
  - `PlayerReadyAck.pluginId: String`

Notes:
- Keep fields additive so most existing call sites only need defaults.
- Renderer can ignore the new fields at first.

### 2. Shell plugin SPI

Create a real shell-side plugin contract, likely in a new file such as:

- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerPlugins.scala`

Suggested pieces:

- `trait PlayerPlugin`
- `trait PlayerPluginHostContext`
- `trait PlayerPluginInstance`

Minimum plugin operations:

- `descriptor`
- `attach(window)`
- `dispose()`
- `setVisible(visible)`
- `prepare(request)`
- `play/pause/stop`
- `seekRelative/setTime`
- `setVolume/setMuted`
- `selectAudio/selectSubtitle`
- `addSubtitle`
- `snapshot(includeTracks)`
- optional `syncToHost()` hook

Implementation note:
- Keep torrent-prioritization and snapshot normalization in the shell manager if possible.
- Keep backend-specific track-id parsing inside each plugin implementation.

### 3. Runtime registry/selection

Add a player plugin registry to the shell runtime/state.

Likely touch:

- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellState.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntime.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntimeContexts.scala`

Need state for:

- available plugin descriptors
- active plugin id
- active plugin instance
- current player item/load request id (can stay where it is if manager owns it)

Behavior:

- Resolve the active plugin when preparing an item.
- If `PlayerPrepareRequest.pluginId` is present, honor it when available.
- Otherwise pick default backend (initially BACKEND if installed).
- Generic player commands should fail cleanly if no plugin is available.

### 4. Move BACKEND behind the plugin boundary

Extract current BACKEND logic from `ElectronShellPlayerRuntime.scala` into a BACKEND plugin implementation.

Likely new file:

- `shell/src/main/scala/metalsmediaplayer/shell/BackendPlayerPlugin.scala`

Move these BACKEND-specific concerns there:

- direct `nativeAddon.*` calls
- attach/sync/dispose behavior
- source target preparation
- BACKEND media options
- BACKEND subtitle URI injection
- `backend-audio-` / `backend-subtitle-` track id parsing
- `subtitle-off` mapping to BACKEND `-1`

Leave generic concerns outside if possible:

- shell event emission
- current torrent seek prioritization
- main-window/fullscreen normalization
- load request id stamping

### 5. Route IPC through plugin manager

After the registry exists, `ElectronShellLifecycleRuntime.scala` should stop knowing about BACKEND.

Replace direct calls like:

- `nativePlayerPlay`
- `nativePlayerPause`
- `nativePlayerSnapshot`

with manager-backed calls like:

- `playerPlay`
- `playerPause`
- `playerSnapshot`

The existing IPC channel names can stay:

- `player:prepare-item`
- `player:play`
- `player:pause`
- `player:stop`
- etc.

Optional but useful new channels:

- `player:list-plugins`
- `player:get-active-plugin`
- `player:set-active-plugin`

These are not required for the first cut if selection only happens on prepare.

### 6. Bootstrap for optional add-ons

Make Electron bootstrap tolerant of the BACKEND addon being absent.

Touch:

- `electron/main.mjs`
- possibly `shell/ElectronShellRuntime.scala`

Target behavior:

- Try to load BACKEND plugin wiring only if present.
- Do not crash at startup if the addon is missing.
- Expose plugin add-ons to the shell through a neutral global or registration hook rather than `__backendAddon` alone.

Smallest acceptable first step:

- load the native addon conditionally
- only register the BACKEND plugin when the addon exists

Better later step:

- support external plugin registration via a global plugin host/bootstrap list

## Suggested File Order

1. `shared/src/main/scala/metalsmediaplayer/shared/model.scala`
2. new shell plugin SPI file
3. `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellState.scala`
4. `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntime.scala`
5. `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntimeContexts.scala`
6. new `BackendPlayerPlugin.scala`
7. trim/rework `ElectronShellPlayerRuntime.scala`
8. `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellLifecycleRuntime.scala`
9. `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellInterop.scala`
10. `preload/src/main/scala/metalsmediaplayer/preload/PreloadMain.scala`
11. `src/main/scala/metalsmediaplayer/Bridge.scala`
12. `electron/main.mjs`

## Exact WIP Edits Present In The Branch

These are already partially applied and should be preserved unless the implementation direction changes.

- `shared/src/main/scala/metalsmediaplayer/shared/model.scala`
  - Added `PlayerPluginDescriptor`
  - Added `PlaybackSnapshot.pluginId: Option[String]`
  - Added `PlayerPrepareRequest.pluginId: Option[String]`
  - Added `PlayerReadyAck.pluginId: String`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerPlugins.scala`
  - New `PlayerPlugin` trait with descriptor, lifecycle, transport controls, subtitle selection, and snapshot methods
- `shell/src/main/scala/metalsmediaplayer/shell/BackendPlayerPlugin.scala`
  - New BACKEND-backed implementation that wraps the old native addon behavior
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellState.scala`
  - Added `attachedPlayerPluginId` and `activePlayerPluginId`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntimeContexts.scala`
  - Contexts now expose plugin ids and `availablePlayerPlugins`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntime.scala`
  - Runtime now constructs `playerPlugins`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntimeKernel.scala`
  - Removed direct `nativeAddon` constructor dependency
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellRuntimeSupportBridge.scala`
  - Bridge now extends BACKEND plugin support instead of exporting all old playback helpers

## Definition Of Done For This Slice

- [ ] A clean checkout without the BACKEND addon still starts
- [ ] A checkout with the BACKEND addon still plays media through the same renderer-facing commands
- [ ] The runtime chooses a plugin via prepare request or active/default selection
- [ ] Snapshots and ready acks include plugin identity
- [ ] The core app no longer requires direct BACKEND knowledge outside the BACKEND plugin implementation and bootstrap registration

## Validation Checklist

- [ ] Scala shared/shell/preload modules compile through MCP
- [ ] Renderer still launches
- [ ] Existing `player:*` commands still work with BACKEND installed
- [ ] App startup does not crash if BACKEND addon is absent
- [ ] Preparing playback reports the chosen plugin id in the ack/snapshot
- [ ] Snapshot polling still works
- [ ] Fullscreen transitions still sync to playback snapshot
- [ ] Torrent seek prioritization still runs before backend seek calls

## Known Risks

- `ElectronShellLifecycleRuntime.Context` and `ElectronShellRuntime` exports are currently very flat; introducing a manager can create a lot of rename churn.
- `PlaybackSnapshot` changes will ripple into renderer code and JSON decoding.
- The current `NativePlayerAddon` type is BACKEND-shaped; renaming it too early may create more churn than value.
- Packaging still assumes the native addon exists. Making startup optional is easier than making packaging fully pluginized in the same pass.

## Good First Shipping Point

A good first landing is:

- plugin SPI exists
- BACKEND is one plugin implementation
- runtime commands talk to an active plugin
- startup tolerates no BACKEND plugin
- no UI for choosing plugins yet

That is enough to unblock a second repo that provides a BACKEND plugin or a different backend.
