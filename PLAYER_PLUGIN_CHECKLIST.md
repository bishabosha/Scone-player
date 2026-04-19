# Player Plugin Architecture Checklist

Goal: keep the host application Apache-2.0-friendly by making playback backends optional, discovered plugins. The external playback backend now lives behind that boundary in its own sibling repository and builds independently.

## Current Status

This branch has completed the architectural split for the first backend.

Done:

- [x] Host/player boundary is generic rather than backend-specific
- [x] Player plugins are discovered from `player-plugins/*/plugin.json`
- [x] Host runtime stores a discovered plugin registry and active plugin id
- [x] Renderer/preload bridge exposes generic `player:*` operations
- [x] External backend implementation moved into a sibling repo
- [x] External backend has its own `build.sbt`
- [x] External backend has its own `project/` sbt metadata
- [x] External backend has its own `package.json`
- [x] External backend owns its native bridge, node addon sources, runtime fetch scripts, and version pin
- [x] Root build publishes the shared plugin API locally so external plugin builds can depend on it
- [x] Host and external backend now build as separate repositories
- [x] Packaged app discovers plugins from `Contents/Resources/player-plugins` rather than bundling them inside `app.asar`
- [x] Plugin repos can emit installable plugin zip archives under their own `dist/` directory
- [x] Packaged app ships a plugin install README under `Contents/Resources/player-plugins`
- [x] Root Scala compile passes through Metals MCP
- [x] External backend Scala compile passes through Metals MCP
- [x] External backend git history has been split out with root-relative paths

## What The Host Knows

The host should know only this much:

- there is a `player-plugins` directory
- packaged apps look for that directory under the app's resources folder
- plugins are described by `plugin.json`
- plugins expose a JS registration entrypoint
- discovered plugins provide the generic player bridge expected by the shell runtime

The host no longer has direct Scala or native-code knowledge of backend internals.

Relevant files:

- `electron/main.mjs`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerPlugins.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellPlayerRuntime.scala`
- `shell/src/main/scala/metalsmediaplayer/shell/ElectronShellLifecycleRuntime.scala`

## What The External Backend Owns

Everything backend-specific now lives in the sibling backend repo:

- `plugin.json`
- `build.sbt`
- `project/*`
- `package.json`
- `src/main/scala/.../PluginMain.scala`
- `native/*`
- `native-bridge/*`
- `scripts/*`
- version pin file

## Build Flow

### Host repo

1. `npm install`
2. `npm run build`

What happens during `npm run build`:

1. Root builds shell/preload/renderer
2. Vite produces the renderer assets

If the external plugin repo needs the shared API published locally first:

1. `npm run plugin-api:publish-local`

### External backend repo

From the sibling backend repo:

1. `npm install`
2. `npm run build`

What happens during `npm run build`:

1. The plugin resolves `scone-plugin-api` from local Ivy
2. The backend stages its runtime under its own `runtime/`
3. The backend builds its node addon from its own sbt/npm build
4. Installable plugin archives are written into its own `dist/` directory

For packaged apps, the plugin folder is not bundled into `app.asar`. Users install plugins by placing them under the app resources directory, for example on macOS:

- `Scone.app/Contents/Resources/player-plugins/<plugin-id>`

The packaged app includes `Contents/Resources/player-plugins/README.txt` with the expected folder layout.

### Dev

Host repo:

1. `npm install`
2. `npm run dev`

This runs the host Scala.js watch, Vite, and Electron.

External backend repo:

1. `npm install`
2. `npm run prepare:dev`
3. Optionally `npm run watch:dev`

The host dev app does not build the external backend itself; it discovers an installed plugin from the runtime `player-plugins` directory.

## Verified On This Branch

- `import_build` succeeded for the root worktree
- `compile_full` succeeded for the root worktree
- `import_build` succeeded for the sibling backend repo
- `compile_full` succeeded for the sibling backend repo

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
- Do not reintroduce host-side backend knowledge.
- Preserve the generic `player:*` IPC surface unless there is a strong reason to change it.
- Keep backend-specific filesystem paths inside the plugin implementation, not in host Scala code.
- Minimize new `.mjs` surface area unless discovery/bootstrap truly requires it.
