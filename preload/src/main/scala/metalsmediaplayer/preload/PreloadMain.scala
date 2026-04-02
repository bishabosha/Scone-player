package metalsmediaplayer.preload

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val contextBridge: js.Dynamic = js.native
  val ipcRenderer: js.Dynamic = js.native

object PreloadMain:
  private val mediaShellBridge = js.Dynamic.literal(
    rendererReady = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("app:renderer-ready")),
    consumePendingLaunches = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("app:consume-pending-launches")),
    openMediaDialog = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("dialog:open-media")),
    openSubtitleDialog = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("dialog:open-subtitle")),
    resolveInput = js.Any.fromFunction1((input: String) => ElectronModule.ipcRenderer.invoke("source:resolve-input", input)),
    resolvePaths = js.Any.fromFunction1((paths: js.Array[String]) => ElectronModule.ipcRenderer.invoke("source:resolve-paths", paths)),
    selectTorrentFile = js.Any.fromFunction2((sessionId: String, fileIndex: Int) =>
      ElectronModule.ipcRenderer.invoke(
        "torrent:select-file",
        js.Dynamic.literal(sessionId = sessionId, fileIndex = fileIndex)
      )),
    closeTorrentSession = js.Any.fromFunction1((sessionId: String) =>
      ElectronModule.ipcRenderer.invoke("torrent:close-session", sessionId)),
    inspect = js.Any.fromFunction1((itemJson: String) => ElectronModule.ipcRenderer.invoke("media:inspect", itemJson)),
    setPlaybackState = js.Any.fromFunction1((payloadJson: String) =>
      ElectronModule.ipcRenderer.invoke("playback:set-state", payloadJson)),
    onEvent = js.Any.fromFunction1((callback: js.Function1[String, Unit]) =>
      val handler = js.Any.fromFunction2((_: js.Any, payload: String) => callback(payload))
        .asInstanceOf[js.Function2[js.Any, String, Unit]]
      ElectronModule.ipcRenderer.on("app:event", handler)
      js.Any.fromFunction0(() => ElectronModule.ipcRenderer.removeListener("app:event", handler))
        .asInstanceOf[js.Function0[Unit]]
    ).asInstanceOf[js.Function1[js.Function1[String, Unit], js.Function0[Unit]]]
  )

  def main(args: Array[String]): Unit =
    ElectronModule.contextBridge.exposeInMainWorld("mediaShell", mediaShellBridge)
