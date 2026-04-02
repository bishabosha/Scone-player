import { app } from "electron";

const target = app.isPackaged
  ? new URL("./generated/prod/shell/main.js", import.meta.url)
  : new URL("./generated/dev/shell/main.js", import.meta.url);

await import(target.href);
