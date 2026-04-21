package sconeplayer.preload

import sconeplayer.shared.*

import scala.scalajs.js

object PreloadMain:
  private def createMediaShellBridge(
      ipcRenderer: IpcRenderer
  ): MediaShellBridge =
    type IntoAny[A] = A => js.Any

    def invoke0(channel: ShellIpcCall0[String]): js.Promise[String] =
      ipcRenderer.invoke(channel.name).asInstanceOf[js.Promise[String]]

    def invoke1[A](channel: ShellIpcCall1[A, String], arg: A)(
        using into: IntoAny[A]
    ): js.Promise[String] =
      ipcRenderer
        .invoke(channel.name, into(arg))
        .asInstanceOf[js.Promise[String]]

    def call0(channel: ShellIpcCall0[String]): js.Function0[js.Promise[String]] =
      () => invoke0(channel)

    def call1[A](channel: ShellIpcCall1[A, String])(
        using into: IntoAny[A]
    ): js.Function1[A, js.Promise[String]] =
      arg => invoke1(channel, arg)

    def onEvent(callback: js.Function1[String, Unit]): js.Function0[Unit] =
      val handler: js.Function2[js.Any, String, Unit] =
        (_, event) => callback(event)
      ipcRenderer.on(ShellIpcChannels.AppEvent.name, handler)
      val unsubscribe: js.Function0[Unit] =
        () =>
          ipcRenderer.removeListener(ShellIpcChannels.AppEvent.name, handler)
          ()
      unsubscribe

    def selectTorrentFile: js.Function2[String, Int, js.Promise[String]] =
      (sessionId, fileIndex) =>
        invoke1(
          ShellIpcChannels.SelectTorrentFile,
          SelectTorrentFilePayload(sessionId, fileIndex)
        )

    def subscribe: js.Function1[js.Function1[String, Unit], js.Function0[Unit]] =
      callback => onEvent(callback)

    // contextBridge exposes own properties; Scala.js class methods live on the prototype.
    JsNativeLiteral.checked[MediaShellBridge](
      js.Dynamic.literal(
        rendererReady = call0(ShellIpcChannels.RendererReady),
        consumePendingLaunches = call0(ShellIpcChannels.ConsumePendingLaunches),
        openMediaDialog = call0(ShellIpcChannels.OpenMediaDialog),
        openSubtitleDialog = call0(ShellIpcChannels.OpenSubtitleDialog),
        resolveInput = call1(ShellIpcChannels.ResolveInput),
        resolvePaths = call1(ShellIpcChannels.ResolvePaths),
        selectTorrentFile = selectTorrentFile,
        closeTorrentSession = call1(ShellIpcChannels.CloseTorrentSession),
        inspect = call1(ShellIpcChannels.InspectMedia),
        debugLogPath = call0(ShellIpcChannels.DebugLogPath),
        debugUiEnabled = call0(ShellIpcChannels.DebugUiEnabled),
        appendDebugLog = call1(ShellIpcChannels.AppendDebugLog),
        copyText = call1(ShellIpcChannels.CopyText),
        setPlaybackState = call1(ShellIpcChannels.SetPlaybackState),
        listPlayerPluginLoadErrors = call0(ShellIpcChannels.ListPlayerPluginLoadErrors),
        listPlayerPlugins = call0(ShellIpcChannels.ListPlayerPlugins),
        setActivePlayerPlugin = call1(ShellIpcChannels.SetActivePlayerPlugin),
        setPlayerVisible = call1(ShellIpcChannels.SetPlayerVisible),
        preparePlayerItem = call1(ShellIpcChannels.PreparePlayerItem),
        playerPlay = call0(ShellIpcChannels.PlayerPlay),
        playerPause = call0(ShellIpcChannels.PlayerPause),
        playerStop = call0(ShellIpcChannels.PlayerStop),
        playerSeekRelative = call1(ShellIpcChannels.PlayerSeekRelative),
        playerSetTime = call1(ShellIpcChannels.PlayerSetTime),
        playerSetVolume = call1(ShellIpcChannels.PlayerSetVolume),
        playerSetMuted = call1(ShellIpcChannels.PlayerSetMuted),
        playerSelectAudio = call1(ShellIpcChannels.PlayerSelectAudio),
        playerSelectSubtitle = call1(ShellIpcChannels.PlayerSelectSubtitle),
        playerAddSubtitle = call1(ShellIpcChannels.PlayerAddSubtitle),
        playerSnapshot = call1(ShellIpcChannels.PlayerSnapshot),
        toggleFullscreen = call0(ShellIpcChannels.ToggleFullscreen),
        onEvent = subscribe
      )
    )

  private val mediaShellBridge: MediaShellBridge =
    createMediaShellBridge(ElectronModule.ipcRenderer)

  def main(args: Array[String]): Unit =
    ElectronModule.contextBridge.exposeInMainWorld(
      "mediaShell",
      mediaShellBridge
    )
