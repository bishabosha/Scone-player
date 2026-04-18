package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import cats.effect.std.{Dispatcher, Queue}
import metalsmediaplayer.shared.*

import scala.scalajs.js

final class ElectronShellRuntime(
    private[shell] val dispatcher: Dispatcher[IO],
    callbackQueue: Queue[IO, IO[Unit]]
):
  private[shell] val app = ElectronModule.app
  private[shell] val ipcMain = ElectronModule.ipcMain
  private[shell] val dialog = ElectronModule.dialog
  private[shell] val menu = ElectronModule.Menu
  private[shell] val powerSaveBlocker = ElectronModule.powerSaveBlocker
  private[shell] val state = ElectronShellState.create()
  private[shell] val support = new ElectronShellRuntimeSupportBridge(state)
  private[shell] val playerPlugins: Vector[ElectronShellPlayerPlugins.PlayerPlugin] =
    BackendPlayerPlugin.maybeCreate(
      support = support,
      nativeAddon =
        Option(js.Dynamic.global.selectDynamic("__playerPluginAddons"))
          .flatMap(addons =>
            Option(addons.asInstanceOf[js.Dynamic].selectDynamic("backend")).filterNot(value => js.isUndefined(value) || value == null)
          )
          .map(_.asInstanceOf[NativePlayerAddon])
    ).toVector

  private[shell] val torrentClient =
    // Disable native uTP on Electron/macOS here. The installed WebTorrent build
    // loads `utp-native` by default, and that's the addon implicated in recent crashes.
    new WebTorrent(js.Dynamic.literal(dht = true, tracker = true, utp = false, maxConns = 55))
  private[shell] val kernel =
    new ElectronShellRuntimeKernel(
      dispatcher = dispatcher,
      callbackQueue = callbackQueue,
      state = state,
      support = support,
      app = app,
      ipcMain = ipcMain,
      dialog = dialog,
      menu = menu,
      powerSaveBlocker = powerSaveBlocker
    )
  private[shell] lazy val torrent = new ElectronShellRuntimeContexts.TorrentContext(this)
  private[shell] lazy val media = new ElectronShellRuntimeContexts.MediaContext(this)
  private[shell] lazy val source = new ElectronShellRuntimeContexts.SourceContext(this)
  private[shell] lazy val player = new ElectronShellRuntimeContexts.PlayerContext(this)
  private[shell] lazy val lifecycle = new ElectronShellRuntimeContexts.LifecycleContext(this)

  export torrent.{
    closeServer,
    closeServerNoWait,
    destroyAllTorrents,
    destroyAllTorrentsFast,
    destroyTorrentSession,
    openTorrent,
    selectTorrentFile
  }

  export media.{
    closeCompatibilitySessions,
    closeCompatibilitySessionsFast,
    closeLocalMediaServer,
    closeLocalMediaServerFast,
    compatibilityItem,
    localDirectItem,
    localSubtitleCandidate,
    resolveLocalPlayableItem
  }

  export source.{
    dispatchOrQueueInputs,
    inspectMediaJson,
    openMediaDialog,
    openSubtitleDialog,
    resolveMany
  }

  export player.{
    attachNativePlayer,
    disposeNativePlayer,
    listPlayerPlugins,
    nativePlayerAddSubtitle,
    nativePlayerPause,
    nativePlayerPlay,
    nativePlayerSeekRelative,
    nativePlayerSelectAudio,
    nativePlayerSelectSubtitle,
    nativePlayerSetMuted,
    nativePlayerSetTime,
    nativePlayerSetVolume,
    nativePlayerSnapshot,
    nativePlayerStop,
    playerCommand,
    prepareNativeItem,
    prioritizeCurrentTorrentRelativeSeek,
    prioritizeCurrentTorrentSeek,
    pushPlaybackSnapshot,
    setActivePlayerPlugin,
    setNativePlayerVisible,
    toggleWindowFullscreen
  }

  export lifecycle.{start, updatePowerSaveBlocker}

  private[shell] def errorText(error: Throwable): String =
    kernel.errorText(error)

  private[shell] def shellDebug(message: String): IO[Unit] =
    kernel.shellDebug(message)

  private[shell] def runDetached(label: String)(effect: IO[Unit]): Unit =
    kernel.runDetached(label)(effect)

  private[shell] def enqueueCallback(effect: IO[Unit]): Unit =
    kernel.enqueueCallback(effect)

  private[shell] def callbackWorker: IO[Unit] =
    kernel.callbackWorker

  private[shell] def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit] =
    kernel.sendRendererEvent(envelope)

  private[shell] def sendShellCommand(name: String): IO[Unit] =
    kernel.sendShellCommand(name)

  private[shell] def copyText(value: String): IO[Unit] =
    kernel.copyText(value)

  private[shell] def appendDebugLog(value: String): IO[Unit] =
    kernel.appendDebugLog(value)

  private[shell] def serveRangedContent(
      request: js.Dynamic,
      response: js.Dynamic,
      name: String,
      length: Long
  )(streamFactory: (Long, Long) => js.Dynamic): Unit =
    kernel.serveRangedContent(request, response, name, length)(streamFactory)

  private[shell] def fastQuitCleanup: IO[Unit] =
    updatePowerSaveBlocker(PlaybackPowerState(playing = false, paused = true)) *>
      disposeNativePlayer *>
      closeCompatibilitySessionsFast *>
      closeLocalMediaServerFast *>
      destroyAllTorrentsFast
