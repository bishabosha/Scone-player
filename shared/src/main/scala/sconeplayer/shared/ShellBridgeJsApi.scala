package sconeplayer.shared

import scala.scalajs.js

final class ShellIpcCall0[Result] private[shared] (val name: String)      extends AnyVal
final class ShellIpcCall1[Arg, Result] private[shared] (val name: String) extends AnyVal
final class ShellIpcEvent[Payload] private[shared] (val name: String)     extends AnyVal

object ShellIpcChannels:
  private def call0[Result](name: String): ShellIpcCall0[Result] =
    new ShellIpcCall0(name)

  private def call1[Arg, Result](name: String): ShellIpcCall1[Arg, Result] =
    new ShellIpcCall1(name)

  private def event[Payload](name: String): ShellIpcEvent[Payload] =
    new ShellIpcEvent(name)

  val RendererReady: ShellIpcCall0[String]          = call0("app:renderer-ready")
  val ConsumePendingLaunches: ShellIpcCall0[String] = call0(
    "app:consume-pending-launches"
  )
  val OpenMediaDialog: ShellIpcCall0[String]      = call0("dialog:open-media")
  val OpenSubtitleDialog: ShellIpcCall0[String]   = call0("dialog:open-subtitle")
  val ResolveInput: ShellIpcCall1[String, String] = call1(
    "source:resolve-input"
  )
  val ResolvePaths: ShellIpcCall1[js.Array[String], String] = call1(
    "source:resolve-paths"
  )
  val SelectTorrentFile: ShellIpcCall1[SelectTorrentFilePayload, String] =
    call1("torrent:select-file")
  val CloseTorrentSession: ShellIpcCall1[String, String] = call1(
    "torrent:close-session"
  )
  val DebugLogPath: ShellIpcCall0[String]           = call0("app:debug-log-path")
  val DebugUiEnabled: ShellIpcCall0[String]         = call0("app:debug-ui-enabled")
  val AppendDebugLog: ShellIpcCall1[String, String] = call1(
    "app:append-debug-log"
  )
  val CopyText: ShellIpcCall1[String, String]         = call1("app:copy-text")
  val InspectMedia: ShellIpcCall1[String, String]     = call1("media:inspect")
  val SetPlaybackState: ShellIpcCall1[String, String] = call1(
    "playback:set-state"
  )
  val ListPlayerPluginLoadErrors: ShellIpcCall0[String] = call0(
    "player:list-plugin-load-errors"
  )
  val ListPlayerPlugins: ShellIpcCall0[String]             = call0("player:list-plugins")
  val SetActivePlayerPlugin: ShellIpcCall1[String, String] = call1(
    "player:set-active-plugin"
  )
  val SetPlayerVisible: ShellIpcCall1[Boolean, String] = call1(
    "player:set-visible"
  )
  val PreparePlayerItem: ShellIpcCall1[String, String] = call1(
    "player:prepare-item"
  )
  val PlayerPlay: ShellIpcCall0[String]                 = call0("player:play")
  val PlayerPause: ShellIpcCall0[String]                = call0("player:pause")
  val PlayerStop: ShellIpcCall0[String]                 = call0("player:stop")
  val PlayerSeekRelative: ShellIpcCall1[Double, String] = call1(
    "player:seek-relative"
  )
  val PlayerSetTime: ShellIpcCall1[Double, String]   = call1("player:set-time")
  val PlayerSetVolume: ShellIpcCall1[Double, String] = call1(
    "player:set-volume"
  )
  val PlayerSetMuted: ShellIpcCall1[Boolean, String]   = call1("player:set-muted")
  val PlayerSelectAudio: ShellIpcCall1[String, String] = call1(
    "player:select-audio"
  )
  val PlayerSelectSubtitle: ShellIpcCall1[String, String] = call1(
    "player:select-subtitle"
  )
  val PlayerAddSubtitle: ShellIpcCall1[String, String] = call1(
    "player:add-subtitle"
  )
  val PlayerSnapshot: ShellIpcCall1[Boolean, String] = call1("player:snapshot")
  val ToggleFullscreen: ShellIpcCall0[String]        = call0(
    "window:toggle-fullscreen"
  )
  val AppEvent: ShellIpcEvent[String] = event("app:event")

@js.native
trait SelectTorrentFilePayload extends js.Object:
  val sessionId: String = js.native
  val fileIndex: Int    = js.native

object SelectTorrentFilePayload:
  def apply(sessionId: String, fileIndex: Int): SelectTorrentFilePayload =
    js.Dynamic
      .literal(sessionId = sessionId, fileIndex = fileIndex)
      .asInstanceOf[SelectTorrentFilePayload]

@js.native
trait MediaShellBridge extends js.Object:
  def rendererReady(): js.Promise[String]                       = js.native
  def consumePendingLaunches(): js.Promise[String]              = js.native
  def openMediaDialog(): js.Promise[String]                     = js.native
  def openSubtitleDialog(): js.Promise[String]                  = js.native
  def resolveInput(input: String): js.Promise[String]           = js.native
  def resolvePaths(paths: js.Array[String]): js.Promise[String] = js.native
  def selectTorrentFile(
      sessionId: String,
      fileIndex: Int
  ): js.Promise[String]                                                 = js.native
  def closeTorrentSession(sessionId: String): js.Promise[String]        = js.native
  def inspect(itemJson: String): js.Promise[String]                     = js.native
  def debugLogPath(): js.Promise[String]                                = js.native
  def debugUiEnabled(): js.Promise[String]                              = js.native
  def appendDebugLog(text: String): js.Promise[String]                  = js.native
  def copyText(text: String): js.Promise[String]                        = js.native
  def setPlaybackState(payloadJson: String): js.Promise[String]         = js.native
  def listPlayerPluginLoadErrors(): js.Promise[String]                  = js.native
  def listPlayerPlugins(): js.Promise[String]                           = js.native
  def setActivePlayerPlugin(pluginId: String): js.Promise[String]       = js.native
  def setPlayerVisible(visible: Boolean): js.Promise[String]            = js.native
  def preparePlayerItem(itemJson: String): js.Promise[String]           = js.native
  def playerPlay(): js.Promise[String]                                  = js.native
  def playerPause(): js.Promise[String]                                 = js.native
  def playerStop(): js.Promise[String]                                  = js.native
  def playerSeekRelative(deltaSeconds: Double): js.Promise[String]      = js.native
  def playerSetTime(seconds: Double): js.Promise[String]                = js.native
  def playerSetVolume(volume: Double): js.Promise[String]               = js.native
  def playerSetMuted(muted: Boolean): js.Promise[String]                = js.native
  def playerSelectAudio(trackId: String): js.Promise[String]            = js.native
  def playerSelectSubtitle(trackId: String): js.Promise[String]         = js.native
  def playerAddSubtitle(candidateJson: String): js.Promise[String]      = js.native
  def playerSnapshot(includeTracks: Boolean): js.Promise[String]        = js.native
  def toggleFullscreen(): js.Promise[String]                            = js.native
  def onEvent(callback: js.Function1[String, Unit]): js.Function0[Unit] =
    js.native

@js.native
trait MediaShellWindow extends js.Object:
  val mediaShell: js.UndefOr[MediaShellBridge] = js.native
