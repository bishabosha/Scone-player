import { app } from "electron";
import { createRequire } from "node:module";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const appRoot = fileURLToPath(new URL("..", import.meta.url));

app.setAppPath(appRoot);
process.env.MESA_BACKEND_ROOT = app.isPackaged
  ? join(process.resourcesPath, "backend")
  : join(appRoot, "vendor", "backend");
globalThis.__backendAddon = require("./native/build/Release/backend_player.node");

const target = app.isPackaged
  ? new URL("./generated/prod/shell/main.js", import.meta.url)
  : new URL("./generated/dev/shell/main.js", import.meta.url);

await import(target.href);
