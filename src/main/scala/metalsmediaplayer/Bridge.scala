package metalsmediaplayer

import cats.effect.{IO, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.JSImport

object ShellBridge:
  private def mediaShell = js.Dynamic.global.window.selectDynamic("mediaShell")

  private def promiseToIO[A](promise: => js.Promise[A]): IO[A] =
    IO.defer(IO.fromFuture(IO(promise.toFuture)))

  private def decodeResponse[A](raw: String)(using io.circe.Decoder[A]): IO[A] =
    IO.fromEither(JsonSupport.fromJson[A](raw).leftMap(new RuntimeException(_)))

  def rendererReady: IO[Unit] =
    promiseToIO(mediaShell.rendererReady().asInstanceOf[js.Promise[js.Any]]).void

  def consumePendingLaunches: IO[ResolveResponse] =
    promiseToIO(mediaShell.consumePendingLaunches().asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[ResolveResponse])

  def openMediaDialog: IO[ResolveResponse] =
    promiseToIO(mediaShell.openMediaDialog().asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[ResolveResponse])

  def openSubtitleDialog: IO[Option[SubtitleCandidate]] =
    promiseToIO(mediaShell.openSubtitleDialog().asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[Option[SubtitleCandidate]])

  def resolveInput(value: String): IO[ResolveResponse] =
    promiseToIO(mediaShell.resolveInput(value).asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[ResolveResponse])

  def resolvePaths(paths: List[String]): IO[ResolveResponse] =
    promiseToIO(mediaShell.resolvePaths(paths.toJSArray).asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[ResolveResponse])

  def selectTorrentFile(sessionId: String, fileIndex: Int): IO[Option[SourceItem]] =
    promiseToIO(mediaShell.selectTorrentFile(sessionId, fileIndex).asInstanceOf[js.Promise[String]])
      .flatMap(decodeResponse[Option[SourceItem]])

  def inspect(item: SourceItem): IO[Option[MediaProbe]] =
    promiseToIO(mediaShell.inspect(JsonSupport.toJson(item)).asInstanceOf[js.Promise[String]])
      .flatMap(decodeResponse[Option[MediaProbe]])

  def debugLogPath: IO[String] =
    promiseToIO(mediaShell.debugLogPath().asInstanceOf[js.Promise[String]])

  def appendDebugLog(value: String): IO[Unit] =
    promiseToIO(mediaShell.appendDebugLog(value).asInstanceOf[js.Promise[js.Any]]).void

  def copyText(value: String): IO[Unit] =
    promiseToIO(mediaShell.copyText(value).asInstanceOf[js.Promise[js.Any]]).void

  def setPlaybackState(state: PlaybackPowerState): IO[Unit] =
    promiseToIO(mediaShell.setPlaybackState(JsonSupport.toJson(state)).asInstanceOf[js.Promise[js.Any]]).void

  def setPlayerVisible(visible: Boolean): IO[Unit] =
    promiseToIO(mediaShell.setPlayerVisible(visible).asInstanceOf[js.Promise[js.Any]]).void

  def loadPlayerItem(item: SourceItem): IO[Unit] =
    promiseToIO(mediaShell.loadPlayerItem(JsonSupport.toJson(item)).asInstanceOf[js.Promise[js.Any]]).void

  def playerPlay: IO[Unit] =
    promiseToIO(mediaShell.playerPlay().asInstanceOf[js.Promise[js.Any]]).void

  def playerPause: IO[Unit] =
    promiseToIO(mediaShell.playerPause().asInstanceOf[js.Promise[js.Any]]).void

  def playerSeekRelative(deltaSeconds: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSeekRelative(deltaSeconds).asInstanceOf[js.Promise[js.Any]]).void

  def playerSetTime(seconds: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSetTime(seconds).asInstanceOf[js.Promise[js.Any]]).void

  def playerSetVolume(volume: Double): IO[Unit] =
    promiseToIO(mediaShell.playerSetVolume(volume).asInstanceOf[js.Promise[js.Any]]).void

  def playerSetMuted(muted: Boolean): IO[Unit] =
    promiseToIO(mediaShell.playerSetMuted(muted).asInstanceOf[js.Promise[js.Any]]).void

  def playerSelectAudio(trackId: String): IO[Unit] =
    promiseToIO(mediaShell.playerSelectAudio(trackId).asInstanceOf[js.Promise[js.Any]]).void

  def playerSelectSubtitle(trackId: String): IO[Unit] =
    promiseToIO(mediaShell.playerSelectSubtitle(trackId).asInstanceOf[js.Promise[js.Any]]).void

  def playerAddSubtitle(candidate: SubtitleCandidate): IO[Unit] =
    promiseToIO(mediaShell.playerAddSubtitle(JsonSupport.toJson(candidate)).asInstanceOf[js.Promise[js.Any]]).void

  def playerSnapshot(includeTracks: Boolean = false): IO[PlaybackSnapshot] =
    promiseToIO(mediaShell.playerSnapshot(includeTracks).asInstanceOf[js.Promise[String]]).flatMap(decodeResponse[PlaybackSnapshot])

  def toggleFullscreen: IO[Unit] =
    promiseToIO(mediaShell.toggleFullscreen().asInstanceOf[js.Promise[js.Any]]).void

  def subscribe(dispatcher: Dispatcher[IO])(handler: String => IO[Unit]): Resource[IO, Unit] =
    Resource.make {
      IO {
        mediaShell
          .onEvent(
            js.Any
              .fromFunction1((raw: String) => dispatcher.unsafeRunAndForget(handler(raw)))
              .asInstanceOf[js.Function1[String, Unit]]
          )
          .asInstanceOf[js.Function0[Unit]]
      }
    }(dispose => IO(dispose())).void

@js.native
@JSImport("hls.js", JSImport.Default)
class Hls(config: js.UndefOr[js.Any] = js.undefined) extends js.Object:
  def attachMedia(media: dom.html.Video): Unit = js.native
  def loadSource(url: String): Unit = js.native
  def startLoad(startPosition: js.UndefOr[Double] = js.undefined): Unit = js.native
  def destroy(): Unit = js.native
  def on(event: String, callback: js.Function2[js.Any, js.Any, Unit]): Unit = js.native
  var audioTrack: Int = js.native
  val audioTracks: js.Array[js.Dynamic] = js.native
  var subtitleTrack: Int = js.native
  val subtitleTracks: js.Array[js.Dynamic] = js.native

@js.native
@JSImport("hls.js", JSImport.Default)
object Hls extends js.Object:
  def isSupported(): Boolean = js.native
  val Events: js.Dynamic = js.native
