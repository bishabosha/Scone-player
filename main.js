import "./styles.css";

const appRoot = document.getElementById("app");

window.addEventListener("error", (event) => {
  console.error("[window-error]", event.error ?? event.message);
});

window.addEventListener("unhandledrejection", (event) => {
  console.error("[unhandled-rejection]", event.reason);
});

import("@scalajs-main")
  .catch((error) => {
    console.error("[renderer-entry] failed to import Scala.js app", error);

    if (appRoot) {
      appRoot.innerHTML = `
        <div style="padding: 24px; color: #ecf4ff; font-family: sans-serif;">
          <h2 style="margin: 0 0 12px;">Renderer failed to start</h2>
          <pre style="white-space: pre-wrap;">${String(error?.stack ?? error)}</pre>
        </div>
      `;
    }
  });
