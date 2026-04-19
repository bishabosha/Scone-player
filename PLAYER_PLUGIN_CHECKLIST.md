# Player Plugin Architecture Checklist

Goal: keep the host application Apache-2.0-friendly by making playback backends optional, discovered plugins. The BACKEND implementation now lives behind that boundary in its own sibling repository and builds independently.

## Current Status

This branch has completed the architectural split for the first backend.

Done:

- [x] Host/player boundary is generic rather than BACKEND-specific
- [x] Player plugins are discovered from `player-plugins/*/plugin.json`
- [x] Host runtime stores a discovered plugin registry and active plugin id
- [x] Renderer/preload bridge exposes generic `player:*` operations
- [x] BACKEND implementation moved into sibling repo `../scone-plugin-backend`
- [x] BACKEND plugin has its own `build.sbt`
- [x] BACKEND plugin has its own `project/` sbt metadata
- [x] BACKEND plugin has its own `package.json`
- [x] BACKEND plugin owns its native bridge, node addon sources, runtime fetch scripts, and version pin
- [x] Root build publishes the shared plugin API locally so external plugin builds can depend on it
- [x] Host and BACKEND plugin now build as separate repositories
- [x] Packaged app discovers plugins from `Contents/Resources/player-plugins` rather than bundling them inside `app.asar`
- [x] Plugin repos can emit installable plugin zip archives under their own `dist/` directory
- [x] Packaged app ships a plugin install README under `Contents/Resources/player-plugins`
- [x] Root Scala compile passes through Metals MCP
- [x] BACKEND plugin Scala compile passes through Metals MCP
- [x] BACKEND plugin git history has been split out with root-relative paths

## What The Host Knows

The host should know only this much:

- there is a `player-plugins` directory
- packaged apps look for that directory under the app's resources folder
- plugins are described by `plugin.json`
- plugins expose a JS registration entrypoint
- discovered plugins provide the generic player bridge expected by the shell runtime

The host no longer has direct Scala or native-code knowledge of BACKEND internals.

Relevant files:

- `electron/main.mjs`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerPlugins.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerRuntime.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellLifecycleRuntime.scala`

## What The BACKEND Plugin Owns

Everything backend-specific now lives in the sibling repo `../scone-plugin-backend`:

- `plugin.json`
- `build.sbt`
- `project/*`
- `package.json`
- `src/main/scala/.../BackendPlayerPluginMain.scala`
- `native/*`
- `native-bridge/*`
- `scripts/*`
- `backend-version.txt`

## Build Flow

### Host repo

1. `npm install`
2. `npm run build`

What happens during `npm run build`:

1. Root builds shell/preload/renderer
2. Vite produces the renderer assets

If the external plugin repo needs the shared API published locally first:

1. `npm run plugin-api:publish-local`

### BACKEND plugin repo

From `../scone-plugin-backend`:

1. `npm install`
2. `npm run build`

What happens during `npm run build`:

1. The plugin resolves `scone-plugin-api` from local Ivy
2. BACKEND stages its runtime under its own `runtime/`
3. BACKEND builds its node addon from its own sbt/npm build
4. Installable plugin archives are written into its own `dist/` directory

For packaged apps, the plugin folder is not bundled into `app.asar`. Users install plugins by placing them under the app resources directory, for example on macOS:

- `Scone.app/Contents/Resources/player-plugins/backend`

The packaged app includes `Contents/Resources/player-plugins/README.txt` with the expected folder layout.

### Dev

Host repo:

1. `npm install`
2. `npm run dev`

This runs the host Scala.js watch, Vite, and Electron.

BACKEND plugin repo:

1. `npm install`
2. `npm run prepare:dev`
3. Optionally `npm run watch:dev`

The host dev app does not build BACKEND itself; it discovers an installed plugin from the runtime `player-plugins` directory.

## Verified On This Branch

- `import_build` succeeded for the root worktree
- `compile_full` succeeded for the root worktree
- `import_build` succeeded for `../scone-plugin-backend`
- `compile_full` succeeded for `../scone-plugin-backend`

## Remaining Work

These are the next sensible tasks, in order.

1. Run the packaged app and verify externally installed plugin loading from the app resources directory on a clean machine.
- Check startup, playback, snapshot polling, fullscreen sync, subtitle selection, and torrent seek prioritization.

2. Verify the host still behaves correctly with no installed player plugins.
- Startup should succeed.
- Player commands should fail cleanly.
- UI should not assume a backend exists.

3. Decide how far the plugin API publication should go.
- Current state uses `publishLocal` to make the shared plugin API available to external sbt builds.
- If third-party plugin development is a real target, publish the API artifact somewhere more explicit than local Ivy.

4. Improve plugin developer ergonomics if needed.
- Consider a template or helper for creating new player plugins.
- Consider validating `plugin.json` and entrypoint shape at discovery time.

## Important Constraints For A Pickup Agent

- Use Metals MCP for Scala compilation and tests.
- Do not reintroduce host-side BACKEND knowledge.
- Preserve the generic `player:*` IPC surface unless there is a strong reason to change it.
- Keep backend-specific filesystem paths inside the plugin implementation, not in host Scala code.
- Minimize new `.mjs` surface area unless discovery/bootstrap truly requires it.
