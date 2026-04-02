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
    rendererReady = (() => ElectronModule.ipcRenderer.invoke("app:renderer-ready"))
      .asInstanceOf[js.Function0[js.Promise[js.Any]]],
    consumePendingLaunches = (() => ElectronModule.ipcRenderer.invoke("app:consume-pending-launches"))
      .asInstanceOf[js.Function0[js.Promise[String]]],
    openMediaDialog = (() => ElectronModule.ipcRenderer.invoke("dialog:open-media"))
      .asInstanceOf[js.Function0[js.Promise[String]]],
    openSubtitleDialog = (() => ElectronModule.ipcRenderer.invoke("dialog:open-subtitle"))
      .asInstanceOf[js.Function0[js.Promise[String]]],
    resolveInput = ((input: String) => ElectronModule.ipcRenderer.invoke("source:resolve-input", input))
      .asInstanceOf[js.Function1[String, js.Promise[String]]],
    resolvePaths = ((paths: js.Array[String]) => ElectronModule.ipcRenderer.invoke("source:resolve-paths", paths))
      .asInstanceOf[js.Function1[js.Array[String], js.Promise[String]]],
    selectTorrentFile = ((sessionId: String, fileIndex: Int) =>
      ElectronModule.ipcRenderer.invoke(
        "torrent:select-file",
        js.Dynamic.literal(sessionId = sessionId, fileIndex = fileIndex)
      )).asInstanceOf[js.Function2[String, Int, js.Promise[String]]],
    closeTorrentSession = ((sessionId: String) =>
      ElectronModule.ipcRenderer.invoke("torrent:close-session", sessionId))
      .asInstanceOf[js.Function1[String, js.Promise[js.Any]]],
    inspect = ((itemJson: String) => ElectronModule.ipcRenderer.invoke("media:inspect", itemJson))
      .asInstanceOf[js.Function1[String, js.Promise[String]]],
    setPlaybackState = ((payloadJson: String) =>
      ElectronModule.ipcRenderer.invoke("playback:set-state", payloadJson))
      .asInstanceOf[js.Function1[String, js.Promise[js.Any]]],
    onEvent = ((callback: js.Function1[String, Unit]) =>
      val handler: js.Function2[js.Any, String, Unit] = (_, payload) => callback(payload)
      ElectronModule.ipcRenderer.on("app:event", handler)
      (() => ElectronModule.ipcRenderer.removeListener("app:event", handler)): js.Function0[Unit]
    ).asInstanceOf[js.Function1[js.Function1[String, Unit], js.Function0[Unit]]]
  )

  def main(args: Array[String]): Unit =
    ElectronModule.contextBridge.exposeInMainWorld("mediaShell", mediaShellBridge)
