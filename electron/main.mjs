import { app } from "electron";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const appRoot = fileURLToPath(new URL("..", import.meta.url));

app.setAppPath(appRoot);
const loaderTarget = app.isPackaged
  ? new URL("./generated/prod/plugin-loader/main.js", import.meta.url)
  : new URL("./generated/dev/plugin-loader/main.js", import.meta.url);

const { discoverPlayerPlugins } = await import(loaderTarget.href);
const discoveredPlugins = await discoverPlayerPlugins({
  app,
  appRoot,
  importModule: (specifier) => import(specifier),
  isPackaged: app.isPackaged,
  process,
  require,
  resourcesPath: process.resourcesPath,
});
globalThis.__playerPlugins = discoveredPlugins.plugins;
globalThis.__playerPluginLoadErrors = discoveredPlugins.loadErrors;

const target = app.isPackaged
  ? new URL("./generated/prod/shell/main.js", import.meta.url)
  : new URL("./generated/dev/shell/main.js", import.meta.url);

await import(target.href);
