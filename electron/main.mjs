import { app } from "electron";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);

app.setAppPath(fileURLToPath(new URL("..", import.meta.url)));
globalThis.__backendAddon = require("./native/build/Release/backend_player.node");

const target = app.isPackaged
  ? new URL("./generated/prod/shell/main.js", import.meta.url)
  : new URL("./generated/dev/shell/main.js", import.meta.url);

await import(target.href);
