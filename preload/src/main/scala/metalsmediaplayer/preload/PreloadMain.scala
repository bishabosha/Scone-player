package metalsmediaplayer.preload

import scala.scalajs.js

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
    debugLogPath = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("app:debug-log-path")),
    debugUiEnabled = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("app:debug-ui-enabled")),
    appendDebugLog = js.Any.fromFunction1((text: String) => ElectronModule.ipcRenderer.invoke("app:append-debug-log", text)),
    copyText = js.Any.fromFunction1((text: String) => ElectronModule.ipcRenderer.invoke("app:copy-text", text)),
    setPlaybackState = js.Any.fromFunction1((payloadJson: String) =>
      ElectronModule.ipcRenderer.invoke("playback:set-state", payloadJson)),
    listPlayerPluginLoadErrors = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("player:list-plugin-load-errors")),
    listPlayerPlugins = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("player:list-plugins")),
    setActivePlayerPlugin = js.Any.fromFunction1((pluginId: String) =>
      ElectronModule.ipcRenderer.invoke("player:set-active-plugin", pluginId)),
    setPlayerVisible = js.Any.fromFunction1((visible: Boolean) =>
      ElectronModule.ipcRenderer.invoke("player:set-visible", visible)),
    preparePlayerItem = js.Any.fromFunction1((itemJson: String) =>
      ElectronModule.ipcRenderer.invoke("player:prepare-item", itemJson)),
    playerPlay = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("player:play")),
    playerPause = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("player:pause")),
    playerStop = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("player:stop")),
    playerSeekRelative = js.Any.fromFunction1((deltaSeconds: Double) =>
      ElectronModule.ipcRenderer.invoke("player:seek-relative", deltaSeconds)),
    playerSetTime = js.Any.fromFunction1((seconds: Double) =>
      ElectronModule.ipcRenderer.invoke("player:set-time", seconds)),
    playerSetVolume = js.Any.fromFunction1((volume: Double) =>
      ElectronModule.ipcRenderer.invoke("player:set-volume", volume)),
    playerSetMuted = js.Any.fromFunction1((muted: Boolean) =>
      ElectronModule.ipcRenderer.invoke("player:set-muted", muted)),
    playerSelectAudio = js.Any.fromFunction1((trackId: String) =>
      ElectronModule.ipcRenderer.invoke("player:select-audio", trackId)),
    playerSelectSubtitle = js.Any.fromFunction1((trackId: String) =>
      ElectronModule.ipcRenderer.invoke("player:select-subtitle", trackId)),
    playerAddSubtitle = js.Any.fromFunction1((candidateJson: String) =>
      ElectronModule.ipcRenderer.invoke("player:add-subtitle", candidateJson)),
    playerSnapshot = js.Any.fromFunction1((includeTracks: Boolean) =>
      ElectronModule.ipcRenderer.invoke("player:snapshot", includeTracks)),
    toggleFullscreen = js.Any.fromFunction0(() => ElectronModule.ipcRenderer.invoke("window:toggle-fullscreen")),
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
