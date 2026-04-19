import { fileURLToPath, URL } from "node:url";
import { defineConfig } from "vite";

const fastOptMain = fileURLToPath(
  new URL("./target/scala-3.8.2/scone-fastopt/main.js", import.meta.url)
);

const fullOptMain = fileURLToPath(
  new URL("./target/scala-3.8.2/scone-opt/main.js", import.meta.url)
);

export default defineConfig(({ command }) => ({
  base: "./",
  resolve: {
    alias: {
      "@scalajs-main": command === "serve" ? fastOptMain : fullOptMain
    }
  },
  server: {
    host: "127.0.0.1",
    port: 5173,
    strictPort: true
  }
}));
