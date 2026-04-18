# Player Plugin Architecture Checklist

Goal: keep the host application Apache-2.0-friendly by making playback backends optional, discovered plugins. The BACKEND implementation should live behind that boundary and be buildable on its own.

## Current Status

This branch has completed the architectural split for the first backend.

Done:

- [x] Host/player boundary is generic rather than BACKEND-specific
- [x] Player plugins are discovered from `player-plugins/*/plugin.json`
- [x] Host runtime stores a discovered plugin registry and active plugin id
- [x] Renderer/preload bridge exposes generic `player:*` operations
- [x] BACKEND implementation moved under `player-plugins/backend`
- [x] BACKEND plugin has its own `build.sbt`
- [x] BACKEND plugin has its own `project/` sbt metadata
- [x] BACKEND plugin has its own `package.json`
- [x] BACKEND plugin owns its native bridge, node addon sources, runtime fetch scripts, and version pin
- [x] Root build publishes the shared plugin API locally so external plugin builds can depend on it
- [x] Root npm build invokes plugin builds generically rather than knowing about BACKEND directly
- [x] Packaged app discovers plugins from `Contents/Resources/player-plugins` rather than bundling them inside `app.asar`
- [x] Plugin repos can emit installable plugin zip archives under their own `dist/` directory
- [x] Packaged app ships a plugin install README under `Contents/Resources/player-plugins`
- [x] Root Scala compile passes through Metals MCP
- [x] BACKEND plugin Scala compile passes through Metals MCP
- [x] Production build completes with the split plugin build path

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

Everything backend-specific now lives under `player-plugins/backend`:

- `player-plugins/backend/plugin.json`
- `player-plugins/backend/build.sbt`
- `player-plugins/backend/project/*`
- `player-plugins/backend/package.json`
- `player-plugins/backend/src/main/scala/.../BackendPlayerPluginMain.scala`
- `player-plugins/backend/native/*`
- `player-plugins/backend/native-bridge/*`
- `player-plugins/backend/scripts/*`
- `player-plugins/backend/backend-version.txt`

## Build Flow

### Clean checkout

1. `npm install`
2. `npm run build`

What happens during `npm run build`:

1. Root publishes `metals-media-player-plugin-api` to local Ivy
2. Each plugin package under `player-plugins/*` runs its own `prepare:prod`
3. BACKEND stages its runtime under `player-plugins/backend/runtime`
4. BACKEND builds its node addon from its own sbt/npm build
5. Root builds shell/preload/renderer
6. Vite produces the renderer assets
7. Installable plugin archives are written by each plugin repo into its own `dist/` directory

For packaged apps, the plugin folder is not bundled into `app.asar`. Users install plugins by placing them under the app resources directory, for example on macOS:

- `Metals Media Player.app/Contents/Resources/player-plugins/backend`

The packaged app includes `Contents/Resources/player-plugins/README.txt` with the expected folder layout.

### Dev

1. `npm install`
2. `npm run dev`

This runs:

- plugin API local publish
- per-plugin dev build/watch
- host Scala.js watch
- Vite
- Electron

## Verified On This Branch

- `import_build` succeeded for the root worktree
- `compile_full` succeeded for the root worktree
- `import_build` succeeded for `player-plugins/backend`
- `compile_full` succeeded for `player-plugins/backend`
- `npm run plugins:prepare-dev` succeeded
- `npm run build` succeeded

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

5. If the goal becomes “move BACKEND to a separate repo,” finish the last repo-bound assumptions.
- Right now the plugin declares its own npm dependency on `node-gyp`, and npm workspaces make it available from the root install.
- That is good enough for a mono-repo split.
- A fully separate repo would want its own lockfile and standalone install/test docs.

## Important Constraints For A Pickup Agent

- Use Metals MCP for Scala compilation and tests.
- Do not reintroduce host-side BACKEND knowledge.
- Preserve the generic `player:*` IPC surface unless there is a strong reason to change it.
- Keep backend-specific filesystem paths inside the plugin implementation, not in host Scala code.
- Minimize new `.mjs` surface area unless discovery/bootstrap truly requires it.
