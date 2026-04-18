package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import cats.effect.std.Dispatcher
import metalsmediaplayer.shared.*

import scala.scalajs.js

private[shell] object ElectronShellRuntimeContexts:
  private[shell] sealed abstract class RuntimeContext(protected val runtime: ElectronShellRuntime):
    protected final val kernel: ElectronShellRuntimeKernel = runtime.kernel
    protected final val state: ElectronShellState = runtime.state

    final def mainWindow: Option[js.Dynamic] =
      state.mainWindow

  private[shell] trait UsesLaunchState:
    this: RuntimeContext =>

    final val rendererReady: Ref[IO, Boolean] = state.rendererReady
    final val pendingLaunchInputs: Ref[IO, List[String]] = state.pendingLaunchInputs

  private[shell] trait UsesKernelCallbacks:
    this: RuntimeContext =>

    export kernel.{enqueueCallback, sendRendererEvent}

  private[shell] trait UsesKernelLogging:
    this: RuntimeContext =>

    export kernel.{errorText, shellDebug}

  private[shell] trait UsesKernelServing:
    this: RuntimeContext =>

    export kernel.serveRangedContent

  private[shell] trait UsesKernelDetached:
    this: RuntimeContext =>

    export kernel.runDetached

  private[shell] trait UsesMediaState:
    this: RuntimeContext =>

    final def localMediaToken: String =
      state.localMediaToken

    final def localMediaServer: Option[js.Dynamic] =
      state.localMediaServer

    final def setLocalMediaServer(value: Option[js.Dynamic]): Unit =
      state.localMediaServer = value

    final def localMediaBaseUrl: Option[String] =
      state.localMediaBaseUrl

    final def setLocalMediaBaseUrl(value: Option[String]): Unit =
      state.localMediaBaseUrl = value

    final def compatibilitySessions: Map[String, CompatibilitySession] =
      state.compatibilitySessions

    final def setCompatibilitySessions(value: Map[String, CompatibilitySession]): Unit =
      state.compatibilitySessions = value

    final def compatibilitySourceIndex: Map[String, String] =
      state.compatibilitySourceIndex

    final def setCompatibilitySourceIndex(value: Map[String, String]): Unit =
      state.compatibilitySourceIndex = value

  private[shell] trait UsesPlayerState:
    this: RuntimeContext =>

    final def attachedWindow: Option[js.Dynamic] =
      state.attachedWindow

    final def setAttachedWindow(value: Option[js.Dynamic]): Unit =
      state.attachedWindow = value

    final def attachedPlayerPluginId: Option[String] =
      state.attachedPlayerPluginId

    final def setAttachedPlayerPluginId(value: Option[String]): Unit =
      state.attachedPlayerPluginId = value

    final def attachedListeners: List[() => Unit] =
      state.attachedListeners

    final def setAttachedListeners(value: List[() => Unit]): Unit =
      state.attachedListeners = value

    final def activePlayerPluginId: Option[String] =
      state.activePlayerPluginId

    final def setActivePlayerPluginId(value: Option[String]): Unit =
      state.activePlayerPluginId = value

    final def currentPlayerItem: Option[SourceItem] =
      state.currentPlayerItem

    final def setCurrentPlayerItem(value: Option[SourceItem]): Unit =
      state.currentPlayerItem = value

    final def currentPlayerLoadRequestId: Option[Long] =
      state.currentPlayerLoadRequestId

    final def setCurrentPlayerLoadRequestId(value: Option[Long]): Unit =
      state.currentPlayerLoadRequestId = value

  private[shell] trait UsesLifecycleState:
    this: RuntimeContext =>

    final def setMainWindow(value: Option[js.Dynamic]): Unit =
      state.mainWindow = value

    final def quitRequested: Boolean =
      state.quitRequested

    final def setQuitRequested(value: Boolean): Unit =
      state.quitRequested = value

  private[shell] final class TorrentContext(runtime: ElectronShellRuntime)
      extends RuntimeContext(runtime),
        ElectronShellTorrentRuntime.Context,
        UsesKernelCallbacks,
        UsesKernelServing:
    val support: ElectronShellTorrentRuntime.Support = runtime.support
    val sessions: Ref[IO, Map[String, TorrentSession]] = state.sessions
    val torrentClient: WebTorrent = runtime.torrentClient

  private[shell] final class MediaContext(runtime: ElectronShellRuntime)
      extends RuntimeContext(runtime),
        ElectronShellMediaRuntime.Context,
        UsesMediaState,
        UsesKernelDetached,
        UsesKernelLogging,
        UsesKernelServing:
    val support: ElectronShellMediaRuntime.Support = runtime.support

    export runtime.{closeServer, closeServerNoWait}

    def stat(value: String): IO[Option[js.Dynamic]] =
      runtime.source.stat(value)

    def isDirectory(entry: js.Dynamic): Boolean =
      runtime.source.isDirectory(entry)

  private[shell] final class SourceContext(runtime: ElectronShellRuntime)
      extends RuntimeContext(runtime),
        ElectronShellSourceRuntime.Context,
        UsesLaunchState:
    val support: ElectronShellSourceRuntime.Support = runtime.support
    val dialog: js.Dynamic = kernel.dialog

    export kernel.sendRendererEvent

    def openTorrent(input: String): IO[ResolveResponse] =
      runtime.torrent.openTorrent(input)

    def localSubtitleCandidate(value: String): IO[SubtitleCandidate] =
      runtime.media.localSubtitleCandidate(value)

    def resolveLocalPlayableItem(value: String): IO[SourceItem] =
      runtime.media.resolveLocalPlayableItem(value)

  private[shell] final class PlayerContext(runtime: ElectronShellRuntime)
      extends RuntimeContext(runtime),
        ElectronShellPlayerRuntime.Context,
        UsesPlayerState,
        UsesKernelCallbacks,
        UsesKernelLogging:
    val support: ElectronShellPlayerRuntime.Support = runtime.support
    val sessions: Ref[IO, Map[String, TorrentSession]] = state.sessions
    val availablePlayerPlugins: Vector[ElectronShellPlayerPlugins.PlayerPlugin] = runtime.playerPlugins
    val availablePlayerPluginLoadErrors: Vector[String] = runtime.playerPluginLoadErrors

  private[shell] final class LifecycleContext(runtime: ElectronShellRuntime)
      extends RuntimeContext(runtime),
        ElectronShellLifecycleRuntime.Context,
        UsesLifecycleState,
        UsesLaunchState,
        UsesKernelDetached:
    val support: ElectronShellLifecycleRuntime.Support = runtime.support
    val app: js.Dynamic = kernel.app
    val ipcMain: js.Dynamic = kernel.ipcMain
    val menu: js.Dynamic = kernel.menu
    val powerSaveBlocker: js.Dynamic = kernel.powerSaveBlocker
    val dispatcher: Dispatcher[IO] = kernel.dispatcher
    val powerBlockerId: Ref[IO, Option[Int]] = state.powerBlockerId

    export kernel.{appendDebugLog, callbackWorker, copyText, enqueueCallback, sendShellCommand, shellDebug}
    export runtime.fastQuitCleanup
    export runtime.player.{
      attachNativePlayer,
      disposeNativePlayer,
      listPlayerPluginLoadErrors,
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
      prepareNativeItem,
      prioritizeCurrentTorrentRelativeSeek,
      prioritizeCurrentTorrentSeek,
      setActivePlayerPlugin,
      setNativePlayerVisible,
      toggleWindowFullscreen
    }
    export runtime.source.{dispatchOrQueueInputs, inspectMediaJson, openMediaDialog, openSubtitleDialog, resolveMany}
    export runtime.torrent.{destroyTorrentSession, selectTorrentFile}

    def pushPlaybackSnapshot(includeTracks: Boolean): IO[Unit] =
      runtime.player.pushPlaybackSnapshot(includeTracks).void

    def playerCommand(effect: IO[Unit], normalize: PlaybackSnapshot => PlaybackSnapshot): IO[String] =
      runtime.player.playerCommand(effect, normalize = normalize)
