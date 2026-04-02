import { app } from "electron";
import { fileURLToPath } from "node:url";
import { nativePlayer } from "./native-player.mjs";

app.setAppPath(fileURLToPath(new URL("..", import.meta.url)));
globalThis.__nativePlayer = nativePlayer;

const target = app.isPackaged
  ? new URL("./generated/prod/shell/main.js", import.meta.url)
  : new URL("./generated/dev/shell/main.js", import.meta.url);

await import(target.href);
