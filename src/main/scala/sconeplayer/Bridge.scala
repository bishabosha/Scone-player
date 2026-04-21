package sconeplayer

import cats.effect.{IO, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import sconeplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object ShellBridge:
  private def mediaShell: MediaShellBridge =
    js.Dynamic.global.window
      .asInstanceOf[MediaShellWindow]
      .mediaShell
      .getOrElse(
        throw new RuntimeException("mediaShell bridge is not available")
      )

  private def promiseToIO[A](promise: => js.Promise[A]): IO[A] =
    IO.defer(IO.fromFuture(IO(promise.toFuture)))

  private def decodeResponse[A](raw: String)(using io.circe.Decoder[A]): IO[A] =
    IO.fromEither(JsonSupport.fromJson[A](raw).leftMap(new RuntimeException(_)))

  def rendererReady: IO[Unit] =
    promiseToIO(mediaShell.rendererReady()).void

  def consumePendingLaunches: IO[ResolveResponse] =
    promiseToIO(mediaShell.consumePendingLaunches())
      .flatMap(decodeResponse[ResolveResponse])

  def openMediaDialog: IO[ResolveResponse] =
    promiseToIO(mediaShell.openMediaDialog())
      .flatMap(decodeResponse[ResolveResponse])

  def openSubtitleDialog: IO[Option[SubtitleCandidate]] =
    promiseToIO(mediaShell.openSubtitleDialog())
      .flatMap(decodeResponse[Option[SubtitleCandidate]])

  def resolveInput(value: String): IO[ResolveResponse] =
    promiseToIO(mediaShell.resolveInput(value))
      .flatMap(decodeResponse[ResolveResponse])

  def resolvePaths(paths: List[String]): IO[ResolveResponse] =
    promiseToIO(mediaShell.resolvePaths(paths.toJSArray))
      .flatMap(decodeResponse[ResolveResponse])

  def selectTorrentFile(
      sessionId: String,
      fileIndex: Int
  ): IO[Option[SourceItem]] =
    promiseToIO(mediaShell.selectTorrentFile(sessionId, fileIndex))
      .flatMap(decodeResponse[Option[SourceItem]])

  def closeTorrentSession(sessionId: String): IO[Unit] =
    promiseToIO(mediaShell.closeTorrentSession(sessionId)).void

  def inspect(item: SourceItem): IO[Option[MediaProbe]] =
    promiseToIO(mediaShell.inspect(JsonSupport.toJson(item)))
      .flatMap(decodeResponse[Option[MediaProbe]])

  def debugLogPath: IO[String] =
    promiseToIO(mediaShell.debugLogPath())

  def debugUiEnabled: IO[Boolean] =
    promiseToIO(mediaShell.debugUiEnabled()).map(_ == "true")

  def appendDebugLog(value: String): IO[Unit] =
    promiseToIO(mediaShell.appendDebugLog(value)).void

  def copyText(value: String): IO[Unit] =
    promiseToIO(mediaShell.copyText(value)).void

  def setPlaybackState(state: PlaybackPowerState): IO[Unit] =
    promiseToIO(mediaShell.setPlaybackState(JsonSupport.toJson(state))).void

  def listPlayerPluginLoadErrors: IO[List[String]] =
    promiseToIO(mediaShell.listPlayerPluginLoadErrors())
      .flatMap(decodeResponse[List[String]])

  def listPlayerPlugins: IO[List[PlayerPluginDescriptor]] =
    promiseToIO(mediaShell.listPlayerPlugins())
      .flatMap(decodeResponse[List[PlayerPluginDescriptor]])

  def setActivePlayerPlugin(pluginId: String): IO[Unit] =
    promiseToIO(mediaShell.setActivePlayerPlugin(pluginId)).void

  def setPlayerVisible(visible: Boolean): IO[Unit] =
    promiseToIO(mediaShell.setPlayerVisible(visible)).void

  def preparePlayerItem(
      item: SourceItem,
      loadRequestId: Long,
      pluginId: Option[String] = None
  ): IO[PlayerReadyAck] =
    promiseToIO(
      mediaShell.preparePlayerItem(
        JsonSupport.toJson(PlayerPrepareRequest(item, loadRequestId, pluginId))
      )
    )
      .flatMap(decodeResponse[PlayerReadyAck])

  def playerPlay: IO[Unit] =
    promiseToIO(mediaShell.playerPlay()).void

  def playerPause: IO[Unit] =
    promiseToIO(mediaShell.playerPause()).void

  def playerStop: IO[Unit] =
    promiseToIO(mediaShell.playerStop()).void

  def playerSeekRelative(deltaSeconds: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSeekRelative(deltaSeconds)).void

  def playerSetTime(seconds: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSetTime(seconds)).void

  def playerSetVolume(volume: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSetVolume(volume)).void

  def playerSetMuted(muted: Boolean): IO[Unit] =
    promiseToIO(mediaShell.playerSetMuted(muted)).void

  def playerSelectAudio(trackId: String): IO[Unit] =
    promiseToIO(mediaShell.playerSelectAudio(trackId)).void

  def playerSelectSubtitle(trackId: String): IO[Unit] =
    promiseToIO(mediaShell.playerSelectSubtitle(trackId)).void

  def playerAddSubtitle(candidate: SubtitleCandidate): IO[Unit] =
    promiseToIO(
      mediaShell.playerAddSubtitle(JsonSupport.toJson(candidate))
    ).void

  def playerSnapshot(includeTracks: Boolean = false): IO[PlaybackSnapshot] =
    promiseToIO(mediaShell.playerSnapshot(includeTracks))
      .flatMap(decodeResponse[PlaybackSnapshot])

  def toggleFullscreen: IO[Unit] =
    promiseToIO(mediaShell.toggleFullscreen()).void

  def subscribe(
      dispatcher: Dispatcher[IO]
  )(handler: String => IO[Unit]): Resource[IO, Unit] =
    Resource.make {
      IO {
        val callback: js.Function1[String, Unit] =
          raw => dispatcher.unsafeRunAndForget(handler(raw))
        mediaShell.onEvent(callback)
      }
    }(dispose => IO(dispose())).void
