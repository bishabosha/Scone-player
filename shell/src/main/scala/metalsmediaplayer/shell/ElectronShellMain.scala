package metalsmediaplayer.shell

import cats.effect.{IO, IOApp, Ref}
import cats.effect.std.{Dispatcher, Queue}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Decoder
import metalsmediaplayer.shared.*

import scala.concurrent.duration.DurationInt
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val app: js.Dynamic = js.native
  val BrowserWindow: js.Dynamic = js.native
  val Menu: js.Dynamic = js.native
  val clipboard: js.Dynamic = js.native
  val dialog: js.Dynamic = js.native
  val ipcMain: js.Dynamic = js.native
  val powerSaveBlocker: js.Dynamic = js.native

@js.native
@JSImport("webtorrent", JSImport.Default)
class WebTorrent(options: js.UndefOr[js.Any] = js.undefined) extends js.Object:
  def add(torrentId: js.Any): js.Dynamic = js.native
  def destroy(callback: js.Function0[Unit]): Unit = js.native

@js.native
@JSImport("youtube-dl-exec", JSImport.Default)
object YoutubeDl extends js.Object:
  def apply(url: String, options: js.Any): js.Promise[String] = js.native

@js.native
@JSImport("ffprobe-static", JSImport.Default)
object FFProbeStatic extends js.Object:
  val path: js.UndefOr[String] = js.native

@js.native
@JSImport("removed-package", JSImport.Default)
object FFmpegStatic extends js.Any

@js.native
@JSImport("mime-types", JSImport.Namespace)
object MimeModule extends js.Object:
  def lookup(name: String): js.Any = js.native

@js.native
@JSImport("node:crypto", "randomUUID")
object RandomUUID extends js.Function0[String]:
  override def apply(): String = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
object NodePathModule extends js.Object

@js.native
@JSImport("node:fs/promises", JSImport.Namespace)
object FsPromisesModule extends js.Object

@js.native
@JSImport("node:fs", JSImport.Namespace)
object FsModule extends js.Object

@js.native
@JSImport("node:http", JSImport.Namespace)
object HttpModule extends js.Object

@js.native
@JSImport("node:os", JSImport.Namespace)
object OsModule extends js.Object

@js.native
@JSImport("node:child_process", JSImport.Namespace)
object ChildProcessModule extends js.Object

@js.native
@JSImport("node:url", JSImport.Namespace)
object UrlModule extends js.Object

@js.native
trait NativePlayerAddon extends js.Object:
  def attach(handle: js.Any): Unit = js.native
  def syncToHost(): Unit = js.native
  def dispose(): Unit = js.native
  def setVisible(visible: Boolean): Unit = js.native
  def load(targetType: Int, target: String, options: js.Array[String], subtitleUris: js.Array[String]): Unit = js.native
  def play(): Unit = js.native
  def pause(): Unit = js.native
  def stop(): Unit = js.native
  def seekRelative(deltaSeconds: Double): Unit = js.native
  def setTime(seconds: Double): Unit = js.native
  def setVolume(volume: Double): Unit = js.native
  def setMuted(muted: Boolean): Unit = js.native
  def selectAudio(trackId: Int): Unit = js.native
  def selectSubtitle(trackId: Int): Unit = js.native
  def addSubtitle(uri: String): Unit = js.native
  def snapshot(includeTracks: Boolean): String = js.native

final case class TorrentSession(
    sessionId: String,
    torrent: js.Dynamic,
    var server: Option[js.Dynamic],
    var baseUrl: Option[String],
    var activeFileIndex: Int,
    var playableItems: List[SourceItem],
    var status: TorrentStatus,
    var lastStatusEmitAt: Long,
    var cachedAvailableRanges: List[ProgressSpan],
    var lastAvailableRangesAt: Long,
    var availableRangesFileIndex: Int,
    var pendingStatusRefresh: Option[(String, String, Long)],
    var statusRefreshWorkerScheduled: Boolean
)

final case class CompatibilitySession(
    sessionId: String,
    sourcePath: String,
    tempDir: String,
    outputPath: String,
    process: js.Dynamic,
    stderr: StringBuilder
)

object ElectronShellMain extends IOApp.Simple:
  private val pathModule = NodePathModule.asInstanceOf[js.Dynamic]
  private val fsPromises = FsPromisesModule.asInstanceOf[js.Dynamic]
  private val fsModule = FsModule.asInstanceOf[js.Dynamic]
  private val httpModule = HttpModule.asInstanceOf[js.Dynamic]
  private val osModule = OsModule.asInstanceOf[js.Dynamic]
  private val childProcessModule = ChildProcessModule.asInstanceOf[js.Dynamic]
  private val urlModule = UrlModule.asInstanceOf[js.Dynamic]

  private val videoExtensions = Set(
    ".3gp",
    ".avi",
    ".flv",
    ".m2ts",
    ".m4v",
    ".mkv",
    ".mov",
    ".mp4",
    ".mpeg",
    ".mpg",
    ".ogv",
    ".ts",
    ".webm",
    ".wmv"
  )

  private val directMediaExtensions = videoExtensions ++ Set(".aac", ".flac", ".m4a", ".mp3", ".ogg", ".opus", ".wav")
  private val subtitleExtensions = Set(".ass", ".srt", ".ssa", ".sub", ".ttml", ".vtt")
  private val playlistExtensions = Set(".m3u")
  private val hlsExtensions = Set(".m3u8")
  private val torrentExtensions = Set(".torrent")
  private val bonusHints = List("sample", "trailer", "extras", "featurette", "behind", "preview")
  private val browserFriendlyVideoCodecs = Set("av1", "h264", "hevc", "vp8", "vp9")
  private val browserFriendlyAudioCodecs = Set("aac", "alac", "flac", "mp3", "opus", "pcm_s16le", "pcm_s24le", "vorbis")

  private def promiseToIO[A](promise: js.Promise[A]): IO[A] =
    IO.fromFuture(IO(promise.toFuture))

  private def optString(dynamic: js.Dynamic, field: String): Option[String] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[String])

  private def optDouble(dynamic: js.Dynamic, field: String): Option[Double] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[Double])

  private def optInt(dynamic: js.Dynamic, field: String): Option[Int] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[Int])

  private def optDynamic(dynamic: js.Dynamic, field: String): Option[js.Dynamic] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[js.Dynamic])

  private def nonBlank(value: String): Option[String] =
    Option(value).filter(_.nonEmpty)

  private def clamp01(value: Double): Double =
    value.max(0d).min(1d)

  private def newUrl(value: String, base: Option[String] = None): js.Dynamic =
    base match
      case Some(baseValue) => js.Dynamic.newInstance(js.Dynamic.global.URL)(value, baseValue)
      case None => js.Dynamic.newInstance(js.Dynamic.global.URL)(value)

  private def decodeIO[A: Decoder](raw: String): IO[A] =
    IO.fromEither(JsonSupport.fromJson[A](raw).leftMap(new RuntimeException(_)))

  private def lowerExt(value: String): String =
    pathModule.extname(value).asInstanceOf[String].toLowerCase

  private def basename(value: String): String =
    pathModule.basename(value).asInstanceOf[String]

  private def dirname(value: String): String =
    pathModule.dirname(value).asInstanceOf[String]

  private def resolvePath(base: String, value: String): String =
    pathModule.resolve(base, value).asInstanceOf[String]

  private def joinPath(first: String, second: String, third: String, fourth: String = ""): String =
    if fourth.nonEmpty then pathModule.join(first, second, third, fourth).asInstanceOf[String]
    else pathModule.join(first, second, third).asInstanceOf[String]

  private def fileUrlToPath(value: String): String =
    urlModule.fileURLToPath(value).asInstanceOf[String]

  private def encodeUrlPathSegment(value: String): String =
    js.Dynamic.global.encodeURIComponent(value).asInstanceOf[String]

  private def decodeUrlPathSegment(value: String): String =
    js.Dynamic.global.decodeURIComponent(value).asInstanceOf[String]

  private def ffmpegPath: Option[String] =
    FFmpegStatic.asInstanceOf[js.UndefOr[String]].toOption.filter(_.nonEmpty)

  private def tmpDir: String =
    osModule.tmpdir().asInstanceOf[String]

  private def normalizeCodecName(value: Option[String]): String =
    value.getOrElse("").trim.toLowerCase

  private def isBrowserFriendlyVideoCodec(value: Option[String]): Boolean =
    browserFriendlyVideoCodecs.contains(normalizeCodecName(value))

  private def isBrowserFriendlyAudioCodec(value: Option[String]): Boolean =
    browserFriendlyAudioCodecs.contains(normalizeCodecName(value))

  private def needsCompatibilityTranscode(probe: MediaProbe): Boolean =
    val hasSupportedVideo =
      probe.streams.exists(stream => stream.codecType.contains("video") && isBrowserFriendlyVideoCodec(stream.codecName))
    val hasUnsupportedAudio =
      probe.streams.exists(stream => stream.codecType.contains("audio") && !isBrowserFriendlyAudioCodec(stream.codecName))

    hasSupportedVideo && hasUnsupportedAudio

  private val debugLogPath = "/tmp/metals-media-player-debug.log"

  private def defaultTorrentStatus(sessionId: String): TorrentStatus =
    TorrentStatus(
      phase = "opening",
      message = "Opening torrent…",
      sessionId = sessionId,
      name = None,
      currentFileName = None,
      progress = 0,
      currentFileProgress = 0,
      availableRanges = Nil,
      downloadSpeed = 0,
      uploadSpeed = 0,
      peers = 0,
      infoHash = None
    )

  private def directItem(
      name: String,
      playbackUrl: String,
      sourceType: String,
      path: Option[String] = None,
      uri: Option[String] = None,
      isHls: Boolean = false,
      requestHeaders: Map[String, String] = Map.empty
  ): SourceItem =
    SourceItem(
      id = RandomUUID(),
      kind = if path.nonEmpty then "file" else "url",
      name = name,
      path = path,
      uri = uri,
      playbackUrl = playbackUrl,
      sourceType = sourceType,
      streamSessionId = None,
      streamIndex = None,
      subtitleCandidates = Nil,
      requestHeaders = requestHeaders,
      isHls = isHls
    )

  private final class ShellRuntime(
      dispatcher: Dispatcher[IO],
      callbackQueue: Queue[IO, IO[Unit]]
  ):
    private val app = ElectronModule.app
    private val ipcMain = ElectronModule.ipcMain
    private val dialog = ElectronModule.dialog
    private val menu = ElectronModule.Menu
    private val powerSaveBlocker = ElectronModule.powerSaveBlocker
    private val nativeAddon = js.Dynamic.global.selectDynamic("__backendAddon").asInstanceOf[NativePlayerAddon]

    private val rendererReady = Ref.unsafe[IO, Boolean](false)
    private val pendingLaunchInputs = Ref.unsafe[IO, List[String]](Nil)
    private val sessions = Ref.unsafe[IO, Map[String, TorrentSession]](Map.empty)
    private val powerBlockerId = Ref.unsafe[IO, Option[Int]](None)
    private val localMediaToken = RandomUUID()

    private val torrentClient =
      // Disable native uTP on Electron/macOS here. The installed WebTorrent build
      // loads `utp-native` by default, and that's the addon implicated in recent crashes.
      new WebTorrent(js.Dynamic.literal(dht = true, tracker = true, utp = false, maxConns = 55))

    private var mainWindow: Option[js.Dynamic] = None
    private var localMediaServer: Option[js.Dynamic] = None
    private var localMediaBaseUrl: Option[String] = None
    private var compatibilitySessions: Map[String, CompatibilitySession] = Map.empty
    private var compatibilitySourceIndex: Map[String, String] = Map.empty
    private var attachedWindow: Option[js.Dynamic] = None
    private var attachedListeners: List[() => Unit] = Nil
    private var quitRequested: Boolean = false
    private var currentPlayerItem: Option[SourceItem] = None
    private var currentPlayerLoadRequestId: Option[Long] = None

    private def errorText(error: Throwable): String =
      Option(error.getMessage).filter(_.nonEmpty).getOrElse(error.toString)

    private def clearCurrentPlayerSession(): Unit =
      currentPlayerItem = None
      currentPlayerLoadRequestId = None

    private def shellDebug(message: String): IO[Unit] =
      IO {
        val stamp = new js.Date().toISOString().substring(11, 23)
        s"$stamp shell $message"
      }.flatMap { entry =>
        appendDebugLog(entry).handleErrorWith { error =>
          IO(js.Dynamic.global.console.error("[metals-media-player] shell debug log append failed", error.asInstanceOf[js.Any]))
        }
      }

    private def runDetached(label: String)(effect: IO[Unit]): Unit =
      dispatcher.unsafeRunAndForget(
        effect.handleErrorWith { error =>
          IO(js.Dynamic.global.console.error(s"[metals-media-player] $label failed: ${errorText(error)}", error.asInstanceOf[js.Any]))
            .handleErrorWith(_ => IO.unit) *>
            shellDebug(s"$label failed: ${errorText(error)}").handleErrorWith(_ => IO.unit)
        }
      )

    private def enqueueCallback(effect: IO[Unit]): Unit =
      runDetached("callback enqueue")(callbackQueue.offer(effect))

    private def callbackWorker: IO[Unit] =
      callbackQueue.take
        .flatMap { task =>
          task.handleErrorWith { error =>
            shellDebug(s"callback failure: ${errorText(error)}")
          }
        }
        .foreverM

    private def emptyPlaybackSnapshot: PlaybackSnapshot =
      PlaybackSnapshot(
        active = false,
        loaded = false,
        currentTime = 0d,
        duration = 0d,
        paused = true,
        muted = false,
        volume = 1d,
        seekable = false,
        fullscreen = false,
        ended = false,
        buffered = 0d,
        audioTracks = Nil,
        subtitleTracks = List(TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = true))
      )

    private def withMainWindow[A](label: String)(use: js.Dynamic => A): IO[A] =
      IO.fromOption(mainWindow)(new RuntimeException(s"$label requires an open application window.")).map(use)

    private def clearAttachedListeners(): Unit =
      attachedListeners.foreach(_.apply())
      attachedListeners = Nil

    private def syncNativePlayerToHost(): Unit =
      try nativeAddon.syncToHost()
      catch case _: Throwable => ()

    private def bindNativeWindowEvent(window: js.Dynamic, eventName: String, afterSync: IO[Unit] = IO.unit): Unit =
      val listener =
        js.Any
          .fromFunction0(() => {
            syncNativePlayerToHost()
            enqueueCallback(afterSync)
          })
          .asInstanceOf[js.Function0[Unit]]
      window.on(eventName, listener)
      attachedListeners = (() => window.removeListener(eventName, listener)) :: attachedListeners

    private def ensureNativePlayerAttached(window: js.Dynamic): IO[Unit] =
      IO {
        if window == null then
          throw new RuntimeException("A BrowserWindow is required for native playback.")

        val alreadyAttached =
          attachedWindow.exists(current =>
            current.selectDynamic("id").asInstanceOf[Int] == window.selectDynamic("id").asInstanceOf[Int]
          )

        if !alreadyAttached then
          clearAttachedListeners()
          nativeAddon.attach(window.getNativeWindowHandle())
          attachedWindow = Some(window)
          bindNativeWindowEvent(window, "resize")
          bindNativeWindowEvent(window, "enter-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
          bindNativeWindowEvent(window, "leave-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
          bindNativeWindowEvent(window, "show")
          syncNativePlayerToHost()
      }

    private def withAttachedNativeWindow[A](label: String)(use: js.Dynamic => IO[A]): IO[A] =
      withMainWindow(label)(identity).flatMap(window => ensureNativePlayerAttached(window) *> use(window))

    private def normalizeHeaders(headers: Map[String, String]): Map[String, String] =
      headers.iterator.map { case (name, value) => name.toLowerCase -> value }.toMap

    private def sourceTarget(item: SourceItem): (String, String) =
      item.path.filter(_.nonEmpty) match
        case Some(path) => "path" -> path
        case None =>
          val target =
            Option(item.playbackUrl)
              .filter(_.nonEmpty)
              .orElse(item.uri.filter(_.nonEmpty))
              .getOrElse(throw new RuntimeException("No playable target was provided for the native player."))
          "url" -> target

    private def mediaOptions(item: SourceItem): List[String] =
      val headers = normalizeHeaders(item.requestHeaders)
      val isLocal = item.path.exists(_.nonEmpty)
      List(
        Some(":no-video-title-show"),
        Some(":sub-margin=120"),
        Some(if isLocal then ":file-caching=300" else ":network-caching=1000"),
        headers.get("user-agent").map(value => s":http-user-agent=$value"),
        headers.get("referer").orElse(headers.get("referrer")).map(value => s":http-referrer=$value"),
        headers.get("cookie").map(value => s":http-cookies=$value")
      ).flatten

    private def subtitleUris(item: SourceItem): List[String] =
      item.subtitleCandidates.iterator
        .flatMap(candidate => Option(candidate.sourceUrl).filter(_.nonEmpty))
        .toList
        .distinct

    private def decodePlaybackSnapshot(raw: String, window: js.Dynamic): IO[PlaybackSnapshot] =
      decodeIO[PlaybackSnapshot](raw).map { snapshot =>
        val subtitlesEnabled = snapshot.subtitleTracks.exists(_.selected)

        snapshot.copy(
          fullscreen = window.isFullScreen().asInstanceOf[Boolean],
          subtitleTracks =
            TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = !subtitlesEnabled) ::
              snapshot.subtitleTracks.filterNot(_.id == "subtitle-off"),
          itemId = currentPlayerItem.map(_.id),
          loadRequestId = currentPlayerLoadRequestId
        )
      }

    private def parseTrackId(trackId: String, prefix: String): Option[Int] =
      trackId.stripPrefix(prefix).toIntOption

    private def attachNativePlayer(window: js.Dynamic): IO[Unit] =
      ensureNativePlayerAttached(window)

    private def disposeNativePlayer: IO[Unit] =
      IO {
        clearAttachedListeners()
        attachedWindow = None
        clearCurrentPlayerSession()
        nativeAddon.dispose()
      }.void

    private def setNativePlayerVisible(visible: Boolean): IO[Unit] =
      withAttachedNativeWindow("Setting native player visibility") { _ =>
        IO {
          if visible then syncNativePlayerToHost()
          nativeAddon.setVisible(visible)
        }.void
      }

    private def prepareSnapshot(window: js.Dynamic, item: SourceItem): IO[PlaybackSnapshot] =
      decodePlaybackSnapshot(nativeAddon.snapshot(true), window).flatTap { snapshot =>
        if snapshot.loaded then IO.unit
        else shellDebug(s"native prepare snapshot not yet loaded for ${item.name}; normalizing initial playback state")
      }.map(
        _.copy(
          active = true,
          loaded = true,
          currentTime = 0d,
          duration = 0d,
          paused = false,
          ended = false,
          buffered = 0d,
          audioTracks = Nil,
          subtitleTracks = List(TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = true))
        )
      )

    private def prepareNativeItem(raw: String): IO[PlayerReadyAck] =
      decodeIO[PlayerPrepareRequest](raw).flatMap { request =>
        val item = request.item
        withAttachedNativeWindow("Preparing native media") { window =>
          val (targetType, target) = sourceTarget(item)
          val options = mediaOptions(item)
          val subtitles = subtitleUris(item)
          val targetTypeCode = if targetType == "path" then 0 else 1

          IO {
            clearCurrentPlayerSession()
            syncNativePlayerToHost()
            nativeAddon.setVisible(true)
          } *>
            IO {
              nativeAddon.load(
                targetTypeCode,
                target,
                options.toJSArray,
                subtitles.toJSArray
              )
            }.handleErrorWith { error =>
              shellDebug(s"native prepare failed item=${item.name}: ${errorText(error)}") *> IO.raiseError(error)
            } *>
            IO {
              currentPlayerItem = Some(item)
              currentPlayerLoadRequestId = Some(request.loadRequestId)
            } *>
            prepareSnapshot(window, item).map { snapshot =>
              PlayerReadyAck(
                attached = true,
                visible = true,
                snapshot = snapshot
              )
            }
        }
      }

    private def nativePlayerPlay: IO[Unit] =
      IO(nativeAddon.play()).void

    private def nativePlayerPause: IO[Unit] =
      IO(nativeAddon.pause()).void

    private def nativePlayerStop: IO[Unit] =
      IO(nativeAddon.stop()).void

    private def nativePlayerSeekRelative(deltaSeconds: Double): IO[Unit] =
      IO(nativeAddon.seekRelative(deltaSeconds)).void

    private def nativePlayerSetTime(seconds: Double): IO[Unit] =
      IO(nativeAddon.setTime(seconds)).void

    private def torrentFiles(session: TorrentSession): js.Array[js.Dynamic] =
      session.torrent.selectDynamic("files").asInstanceOf[js.Array[js.Dynamic]]

    private def torrentFile(session: TorrentSession, fileIndex: Int): Option[js.Dynamic] =
      val files = torrentFiles(session)
      Option.when(fileIndex >= 0 && fileIndex < files.length)(files(fileIndex))

    private def currentTorrentSelection: IO[Option[(TorrentSession, Int)]] =
      IO(currentPlayerItem.flatMap(item => item.streamSessionId.zip(item.streamIndex).headOption)).flatMap {
        case Some((sessionId, fileIndex)) =>
          sessions.get.map(_.get(sessionId).map(_ -> fileIndex))
        case None => IO.pure(None)
      }

    private def clampTorrentTargetSeconds(targetSeconds: Double, duration: Double): Double =
      if duration > 0d then targetSeconds.max(0d).min(duration)
      else targetSeconds.max(0d)

    private def clearTorrentRangeCache(session: TorrentSession): Unit =
      session.availableRangesFileIndex = -1
      session.cachedAvailableRanges = Nil
      session.lastAvailableRangesAt = 0L

    private def updateSelectedTorrentFile(session: TorrentSession, fileIndex: Int, selected: Option[SourceItem]): Unit =
      session.activeFileIndex = fileIndex
      clearTorrentRangeCache(session)
      selected.foreach { item =>
        session.status = session.status.copy(currentFileName = Some(item.name), availableRanges = Nil)
      }

    private def torrentCurrentFileProgress(session: TorrentSession, currentFile: Option[js.Dynamic]): Double =
      currentFile.fold(0d) { file =>
        val downloaded = optDouble(file, "downloaded").getOrElse(0d)
        val length = optDouble(file, "length").getOrElse(0d)
        if length > 0 then downloaded / length else optDouble(session.torrent, "progress").getOrElse(0d)
      }

    private def shouldRefreshTorrentStatus(
        session: TorrentSession,
        phase: String,
        message: String,
        minimumEmitGapMillis: Long
    ): Boolean =
      session.status.phase != phase ||
        session.status.message != message ||
        minimumEmitGapMillis <= 0L ||
        System.currentTimeMillis() - session.lastStatusEmitAt >= minimumEmitGapMillis

    private def prioritizeTorrentSeek(
        session: TorrentSession,
        fileIndex: Int,
        targetSeconds: Double,
        duration: Double
    ): IO[Unit] =
      if duration <= 0d then IO.unit
      else
        IO {
          torrentFile(session, fileIndex).foreach { file =>
            val startPiece = file.selectDynamic("_startPiece").asInstanceOf[Int]
            val endPiece = file.selectDynamic("_endPiece").asInstanceOf[Int]

            if endPiece >= startPiece then
              session.activeFileIndex = fileIndex
              val pieceSpan = (endPiece - startPiece + 1).max(1)
              val ratio = clamp01(targetSeconds / duration)
              val targetPiece = startPiece + math.min(pieceSpan - 1, math.floor(ratio * pieceSpan).toInt)
              val criticalStart = math.max(startPiece, targetPiece - 6)
              val criticalEnd = math.min(endPiece, targetPiece + 24)

              val select = file.selectDynamic("select")
              if !js.isUndefined(select) && select != null then select.call(file, 80)

              val critical = session.torrent.selectDynamic("critical")
              if !js.isUndefined(critical) && critical != null then critical.call(session.torrent, criticalStart, criticalEnd)
          }
        }

    private def prioritizeCurrentTorrentSeek(targetSeconds: Double, duration: Double): IO[Unit] =
      currentTorrentSelection.flatMap {
        case Some((session, fileIndex)) => prioritizeTorrentSeek(session, fileIndex, targetSeconds, duration)
        case None => IO.unit
      }

    private def prioritizeCurrentTorrentSeek(targetSeconds: Double): IO[Unit] =
      nativePlayerSnapshot(includeTracks = false).attempt.flatMap {
        case Right(snapshot) => prioritizeCurrentTorrentSeek(targetSeconds, snapshot.duration)
        case Left(_) => IO.unit
      }

    private def prioritizeCurrentTorrentRelativeSeek(deltaSeconds: Double): IO[Unit] =
      nativePlayerSnapshot(includeTracks = false).attempt.flatMap {
        case Right(snapshot) =>
          val duration = snapshot.duration
          val targetSeconds = clampTorrentTargetSeconds(snapshot.currentTime + deltaSeconds, duration)
          prioritizeCurrentTorrentSeek(targetSeconds, duration)
        case Left(_) => IO.unit
      }

    private def nativePlayerSetVolume(volume: Double): IO[Unit] =
      IO(nativeAddon.setVolume(volume)).void

    private def nativePlayerSetMuted(muted: Boolean): IO[Unit] =
      IO(nativeAddon.setMuted(muted)).void

    private def nativePlayerSelectAudio(trackId: String): IO[Unit] =
      parseTrackId(trackId, "backend-audio-").fold(IO.unit)(track => IO(nativeAddon.selectAudio(track)).void)

    private def nativePlayerSelectSubtitle(trackId: String): IO[Unit] =
      if trackId == "subtitle-off" then IO(nativeAddon.selectSubtitle(-1)).void
      else parseTrackId(trackId, "backend-subtitle-").fold(IO.unit)(track => IO(nativeAddon.selectSubtitle(track)).void)

    private def nativePlayerAddSubtitle(raw: String): IO[Unit] =
      decodeIO[SubtitleCandidate](raw).flatMap(candidate =>
        Option(candidate.sourceUrl).filter(_.nonEmpty).fold(IO.unit)(uri => IO(nativeAddon.addSubtitle(uri)).void)
      )

    private def emitPlaybackSnapshot(snapshot: PlaybackSnapshot, includeTracks: Boolean): IO[Unit] =
      sendRendererEvent(
        ShellEventEnvelope(
          `type` = "playback",
          playback = Some(snapshot),
          playbackTracksIncluded = Some(includeTracks)
        )
      )

    private def nativePlayerSnapshot(includeTracks: Boolean): IO[PlaybackSnapshot] =
      mainWindow match
        case None => IO.pure(emptyPlaybackSnapshot)
        case Some(window) =>
          ensureNativePlayerAttached(window) *> decodePlaybackSnapshot(nativeAddon.snapshot(includeTracks), window)

    private def pushPlaybackSnapshot(includeTracks: Boolean = true): IO[PlaybackSnapshot] =
      nativePlayerSnapshot(includeTracks).flatTap(snapshot => emitPlaybackSnapshot(snapshot, includeTracks))

    private def playerCommand(
        effect: IO[Unit],
        includeTracks: Boolean = true,
        normalize: PlaybackSnapshot => PlaybackSnapshot = identity
    ): IO[String] =
      (effect *> nativePlayerSnapshot(includeTracks).map(normalize).flatTap { snapshot =>
        emitPlaybackSnapshot(snapshot, includeTracks)
      }.void).as("true")

    private def toggleWindowFullscreen: IO[Unit] =
      IO {
        mainWindow.foreach { window =>
          val next = !window.isFullScreen().asInstanceOf[Boolean]
          window.setFullScreen(next)
        }
      }

    def start: IO[Unit] =
      for
        _ <- resetDebugLogFile
        _ <- callbackWorker.start.void
        _ <- IO(app.commandLine.appendSwitch("autoplay-policy", "no-user-gesture-required"))
        _ <- IO(registerSingleInstance())
        _ <- IO(registerAppEvents())
        _ <- IO(registerIpcHandlers())
        _ <- awaitReady
        _ <- IO(createApplicationMenu())
        _ <- createMainWindow
        _ <- dispatchOrQueueInputs(parseLaunchArguments())
      yield ()

    private def registerSingleInstance(): Unit =
      if !app.requestSingleInstanceLock().asInstanceOf[Boolean] then app.quit()

    private def awaitReady: IO[Unit] =
      promiseToIO(app.whenReady().asInstanceOf[js.Promise[js.Any]]).void

    private def processArguments: List[String] =
      js.Dynamic.global.process.selectDynamic("argv").asInstanceOf[js.Array[String]].toList

    private def hasLaunchFlag(flag: String): Boolean =
      processArguments.contains(flag)

    private lazy val debugUiEnabled: Boolean =
      hasLaunchFlag("--debug-ui")

    private def parseLaunchArguments(): List[String] =
      processArguments
        .drop(1)
        .filterNot(_.startsWith("--"))
        .filterNot(_.endsWith("electron/main.mjs"))
        .filterNot(_.endsWith("/electron"))
        .filterNot(_.endsWith("\\electron.exe"))

    private def appBasePath: String =
      val raw = app.getAppPath().asInstanceOf[String]
      if basename(raw) == "electron" then dirname(raw) else raw

    private def preloadPath: String =
      val mode = if app.isPackaged.asInstanceOf[Boolean] then "prod" else "dev"
      joinPath(appBasePath, "electron", "generated", s"$mode/preload/main.js")

    private def loadRenderer(window: js.Dynamic): IO[Unit] =
      if app.isPackaged.asInstanceOf[Boolean] then
        promiseToIO(
          window.loadFile(joinPath(appBasePath, "dist", "index.html")).asInstanceOf[js.Promise[js.Any]]
        ).void
      else promiseToIO(window.loadURL("http://127.0.0.1:5173").asInstanceOf[js.Promise[js.Any]]).void

    private def createMainWindow: IO[Unit] =
      val options = js.Dynamic.literal(
        width = 1480,
        height = 920,
        minWidth = 720,
        minHeight = 460,
        backgroundColor = "#00000000",
        transparent = true,
        autoHideMenuBar = true,
        titleBarStyle = (if js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin" then "hiddenInset" else "hidden"),
        titleBarOverlay =
          (if js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin" then
             false
           else
             js.Dynamic.literal(color = "#07101c", symbolColor = "#ecf4ff", height = 46)),
        webPreferences = js.Dynamic.literal(
          preload = preloadPath,
          contextIsolation = true,
          nodeIntegration = false,
          spellcheck = false
        )
      )

      val window = js.Dynamic.newInstance(ElectronModule.BrowserWindow)(options)
      mainWindow = Some(window)

      IO {
        window.on(
          "closed",
          js.Any
            .fromFunction0(() =>
              enqueueCallback(
                IO {
                  mainWindow = None
                } *> disposeNativePlayer *> rendererReady.set(false)
              )
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      } *> attachNativePlayer(window).attempt.void *> loadRenderer(window)

    private def createApplicationMenu(): Unit =
      val template = js.Array[js.Any]()

      if isMac then
        template.push(js.Dynamic.literal(role = "appMenu"))

      template.push(
        js.Dynamic.literal(
          label = "File",
          submenu = js.Array(
            menuItem("Open Files", ShellCommands.OpenFiles, "CmdOrCtrl+O"),
            menuItem("Open URL", ShellCommands.OpenUrl, "CmdOrCtrl+L"),
            menuItem("Add Subtitle", ShellCommands.OpenSubtitle, "CmdOrCtrl+Shift+O"),
            js.Dynamic.literal(`type` = "separator"),
            js.Dynamic.literal(role = "quit")
          )
        )
      )

      template.push(
        js.Dynamic.literal(
          label = "Edit",
          submenu = js.Array(
            js.Dynamic.literal(role = "undo"),
            js.Dynamic.literal(role = "redo"),
            js.Dynamic.literal(`type` = "separator"),
            js.Dynamic.literal(role = "cut"),
            js.Dynamic.literal(role = "copy"),
            js.Dynamic.literal(role = "paste"),
            js.Dynamic.literal(role = "pasteAndMatchStyle"),
            js.Dynamic.literal(role = "delete"),
            js.Dynamic.literal(role = "selectAll")
          )
        )
      )

      template.push(
        js.Dynamic.literal(
          label = "Playback",
          submenu = js.Array(
            menuItem("Return Home", ShellCommands.GoHome, "CmdOrCtrl+Shift+H"),
            menuItem("Play or Pause", ShellCommands.TogglePlayback),
            menuItem("Toggle Fullscreen", ShellCommands.ToggleFullscreen, fullscreenAccelerator)
          )
        )
      )

      template.push(js.Dynamic.literal(role = "windowMenu"))

      menu.setApplicationMenu(menu.buildFromTemplate(template))

    private def isMac: Boolean =
      js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin"

    private def fullscreenAccelerator: String =
      if isMac then "Ctrl+Command+F" else "F11"

    private def menuItem(
        label: String,
        commandName: String,
        accelerator: js.UndefOr[String] = js.undefined
    ): js.Dynamic =
      js.Dynamic.literal(
        label = label,
        accelerator = accelerator,
        click = js.Any
          .fromFunction0(() => enqueueCallback(sendShellCommand(commandName)))
          .asInstanceOf[js.Function0[Unit]]
      )

    private def registerAppEvents(): Unit =
      app.on(
        "second-instance",
        js.Any
          .fromFunction2((_: js.Any, argv: js.Array[String]) =>
            mainWindow.foreach { window =>
              if window.isMinimized().asInstanceOf[Boolean] then window.restore()
              window.focus()
            }
            enqueueCallback(dispatchOrQueueInputs(argv.toList))
          )
          .asInstanceOf[js.Function2[js.Any, js.Array[String], Unit]]
      )

      app.on(
        "open-file",
        js.Any
          .fromFunction2((event: js.Dynamic, filePath: String) =>
            event.preventDefault()
            enqueueCallback(dispatchOrQueueInputs(List(filePath)))
          )
          .asInstanceOf[js.Function2[js.Dynamic, String, Unit]]
      )

      app.on(
        "activate",
        js.Any
          .fromFunction0(() =>
            if ElectronModule.BrowserWindow.getAllWindows().length.asInstanceOf[Int] == 0 then
              enqueueCallback(createMainWindow.void)
          )
          .asInstanceOf[js.Function0[Unit]]
      )

      app.on(
        "window-all-closed",
        js.Any
          .fromFunction0(() =>
            if js.Dynamic.global.process.platform.asInstanceOf[String] != "darwin" then app.quit()
          )
          .asInstanceOf[js.Function0[Unit]]
      )

      app.on(
        "before-quit",
        js.Any
          .fromFunction1((event: js.Dynamic) =>
            if !quitRequested then
              quitRequested = true
              event.preventDefault()
              mainWindow.foreach(window =>
                try window.hide()
                catch case _: Throwable => ()
              )
              runDetached("quit cleanup")(
                fastQuitCleanup
                  .timeoutTo(1.second, shellDebug("quit cleanup timed out; forcing exit"))
                  .attempt *>
                  IO(app.exit(0))
              )
          )
          .asInstanceOf[js.Function1[js.Dynamic, Unit]]
      )

    private def registerIpcHandlers(): Unit =
      handle0("app:renderer-ready")(rendererReady.set(true).as("true"))
      handle0("app:consume-pending-launches")(
        for
          queued <- pendingLaunchInputs.get
          _ <- pendingLaunchInputs.set(Nil)
          response <- resolveMany(queued)
        yield JsonSupport.toJson(response)
      )
      handle0("dialog:open-media")(openMediaDialog.map(JsonSupport.toJson))
      handle0("dialog:open-subtitle")(openSubtitleDialog.map(value => JsonSupport.toJson(value)))
      handle1[String]("source:resolve-input")(value => resolveMany(List(value)).map(JsonSupport.toJson))
      handle1[js.Array[String]]("source:resolve-paths")(values => resolveMany(values.toList).map(JsonSupport.toJson))
      handle1[js.Dynamic]("torrent:select-file")(payload =>
        selectTorrentFile(
          payload.selectDynamic("sessionId").asInstanceOf[String],
          payload.selectDynamic("fileIndex").asInstanceOf[Int]
        ).map(value => JsonSupport.toJson(value))
      )
      handle1[String]("torrent:close-session")(destroyTorrentSession(_).as("null"))
      handle0("app:debug-log-path")(IO.pure(debugLogPath))
      handle0("app:debug-ui-enabled")(IO.pure(debugUiEnabled.toString))
      handle1[String]("app:append-debug-log")(appendDebugLog(_).as("true"))
      handle1[String]("app:copy-text")(copyText(_).as("true"))
      handle1[String]("media:inspect")(inspectMediaJson)
      handle1[String]("playback:set-state")(raw =>
        decodeIO[PlaybackPowerState](raw).flatMap(updatePowerSaveBlocker).as("true")
      )
      handle1[Boolean]("player:set-visible")(visible =>
        if visible then setNativePlayerVisible(true) *> pushPlaybackSnapshot(includeTracks = true).as("true")
        else setNativePlayerVisible(false).as("true")
      )
      handle1[String]("player:prepare-item")(raw => prepareNativeItem(raw).map(JsonSupport.toJson))
      handle0("player:play")(
        playerCommand(
          nativePlayerPlay,
          normalize = snapshot => snapshot.copy(active = snapshot.loaded || snapshot.active, paused = false, ended = false)
        )
      )
      handle0("player:pause")(
        playerCommand(
          nativePlayerPause,
          normalize = snapshot => snapshot.copy(paused = true, active = snapshot.loaded || snapshot.active)
        )
      )
      handle0("player:stop")(playerCommand(nativePlayerStop))
      handle1[Double]("player:seek-relative")(deltaSeconds =>
        playerCommand(prioritizeCurrentTorrentRelativeSeek(deltaSeconds) *> nativePlayerSeekRelative(deltaSeconds))
      )
      handle1[Double]("player:set-time")(seconds =>
        playerCommand(prioritizeCurrentTorrentSeek(seconds) *> nativePlayerSetTime(seconds))
      )
      handle1[Double]("player:set-volume")(volume => playerCommand(nativePlayerSetVolume(volume)))
      handle1[Boolean]("player:set-muted")(muted => playerCommand(nativePlayerSetMuted(muted)))
      handle1[String]("player:select-audio")(trackId => playerCommand(nativePlayerSelectAudio(trackId)))
      handle1[String]("player:select-subtitle")(trackId => playerCommand(nativePlayerSelectSubtitle(trackId)))
      handle1[String]("player:add-subtitle")(raw => playerCommand(nativePlayerAddSubtitle(raw)))
      handle1[Boolean]("player:snapshot")(includeTracks => nativePlayerSnapshot(includeTracks).map(JsonSupport.toJson))
      handle0("window:toggle-fullscreen")(toggleWindowFullscreen *> pushPlaybackSnapshot(includeTracks = true).as("true"))

    private def handle0(channel: String)(effect: => IO[String]): Unit =
      ipcMain.handle(
        channel,
        js.Any
          .fromFunction1((_: js.Any) => dispatcher.unsafeToPromise(effect))
          .asInstanceOf[js.Function1[js.Any, js.Promise[String]]]
      )

    private def handle1[A](channel: String)(effect: A => IO[String]): Unit =
      ipcMain.handle(
        channel,
        js.Any
          .fromFunction2((_: js.Any, arg: A) => dispatcher.unsafeToPromise(effect(arg)))
          .asInstanceOf[js.Function2[js.Any, A, js.Promise[String]]]
      )

    private def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit] =
      rendererReady.get.flatMap { ready =>
        IO {
          if ready then
            mainWindow.foreach(_.webContents.send("app:event", JsonSupport.toJson(envelope)))
        }
      }

    private def sendShellCommand(name: String): IO[Unit] =
      sendRendererEvent(ShellEventEnvelope(`type` = "command", name = Some(name)))

    private def copyText(value: String): IO[Unit] =
      IO(ElectronModule.clipboard.writeText(value)).void

    private def resetDebugLogFile: IO[Unit] =
      promiseToIO(fsPromises.writeFile(debugLogPath, "", "utf8").asInstanceOf[js.Promise[js.Any]]).void

    private def appendDebugLog(value: String): IO[Unit] =
      promiseToIO(fsPromises.appendFile(debugLogPath, s"$value\n", "utf8").asInstanceOf[js.Promise[js.Any]]).void

    private def dispatchResolvedInputs(inputs: List[String], prepMessage: Option[String]): IO[Unit] =
      prepMessage.traverse_(message =>
        sendRendererEvent(ShellEventEnvelope(`type` = "notice", name = Some("Preparing Media"), message = Some(message)))
      ) *> resolveMany(inputs).flatMap { response =>
        sendRendererEvent(
          ShellEventEnvelope(
            `type` = "launch-items",
            items = Some(response.items),
            errors = Some(response.errors)
          )
        )
      }

    private def dispatchOrQueueInputs(inputs: List[String]): IO[Unit] =
      val clean = inputs.map(_.trim).filter(_.nonEmpty)
      if clean.isEmpty then IO.unit
      else
        rendererReady.get.flatMap {
          case false => pendingLaunchInputs.update(_ ++ clean)
          case true => dispatchResolvedInputs(clean, None)
        }

    private def openMediaDialog: IO[ResolveResponse] =
      val options = js.Dynamic.literal(
        title = "Open Media",
        properties = js.Array("openFile", "multiSelections"),
        filters = js.Array(
          js.Dynamic.literal(
            name = "Media and Sources",
            extensions = js.Array(
              "3gp",
              "avi",
              "flac",
              "m3u",
              "m3u8",
              "m4a",
              "m4v",
              "mkv",
              "mov",
              "mp3",
              "mp4",
              "ogg",
              "opus",
              "torrent",
              "wav",
              "webm",
              "wmv"
            )
          ),
          js.Dynamic.literal(name = "All Files", extensions = js.Array("*"))
        )
      )

      promiseToIO(dialog.showOpenDialog(mainWindow.orNull, options).asInstanceOf[js.Promise[js.Dynamic]]).flatMap {
        result =>
          if result.canceled.asInstanceOf[Boolean] then IO.pure(ResolveResponse(Nil, Nil))
          else resolveMany(result.filePaths.asInstanceOf[js.Array[String]].toList)
      }

    private def openSubtitleDialog: IO[Option[SubtitleCandidate]] =
      val options = js.Dynamic.literal(
        title = "Add Subtitle",
        properties = js.Array("openFile"),
        filters = js.Array(
          js.Dynamic.literal(name = "Subtitles", extensions = js.Array("ass", "srt", "ssa", "sub", "ttml", "vtt"))
        )
      )

      promiseToIO(dialog.showOpenDialog(mainWindow.orNull, options).asInstanceOf[js.Promise[js.Dynamic]]).flatMap {
        result =>
          if result.canceled.asInstanceOf[Boolean] then IO.pure(None)
          else
            result.filePaths
              .asInstanceOf[js.Array[String]]
              .headOption
              .traverse(localSubtitleCandidate)
      }

    private def resolveMany(inputs: List[String]): IO[ResolveResponse] =
      inputs.foldLeft(IO.pure(ResolveResponse(Nil, Nil))) { (accIO, input) =>
        for
          acc <- accIO
          next <- resolveSingle(input).handleError(error =>
            ResolveResponse(Nil, List(nonBlank(error.getMessage).getOrElse(s"Couldn't open $input")))
          )
        yield ResolveResponse(acc.items ++ next.items, acc.errors ++ next.errors)
      }

    private def resolveSingle(input: String): IO[ResolveResponse] =
      if input.startsWith("magnet:?") then openTorrent(input)
      else if input.startsWith("http://") || input.startsWith("https://") then resolveRemoteUrl(input)
      else if input.startsWith("file:") then resolveLocalPath(fileUrlToPath(input))
      else resolveLocalPath(input)

    private def resolveRemoteUrl(input: String): IO[ResolveResponse] =
      IO {
        val url = newUrl(input)
        val ext = lowerExt(url.pathname.toString)

        if torrentExtensions.contains(ext) then openTorrent(input)
        else if hlsExtensions.contains(ext) then
          IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-hls", uri = Some(input), isHls = true)), Nil))
        else if playlistExtensions.contains(ext) then resolveRemotePlaylist(input)
        else if directMediaExtensions.contains(ext) then
          IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-url", uri = Some(input))), Nil))
        else
          headContentType(input).flatMap {
            case Some(contentType) if contentType.startsWith("video/") || contentType.startsWith("audio/") =>
              IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-url", uri = Some(input))), Nil))
            case Some(contentType) if contentType.contains("mpegurl") =>
              IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-hls", uri = Some(input), isHls = true)), Nil))
            case _ => extractWebStream(input)
          }
      }.flatten

    private def resolveLocalPath(value: String): IO[ResolveResponse] =
      stat(value).flatMap {
        case None => IO.pure(ResolveResponse(Nil, List(s"Couldn't find $value")))
        case Some(entry) if isDirectory(entry) =>
          IO.pure(ResolveResponse(Nil, List(s"Ignored folder $value")))
        case Some(_) =>
          val ext = lowerExt(value)
          if torrentExtensions.contains(ext) then openTorrent(value)
          else if playlistExtensions.contains(ext) then resolveLocalPlaylist(value)
          else if hlsExtensions.contains(ext) then
            localDirectItem(basename(value), value, "local-hls", isHls = true).map { item =>
              ResolveResponse(List(item), Nil)
            }
          else if subtitleExtensions.contains(ext) then
            IO.pure(
              ResolveResponse(
                Nil,
                List(s"${basename(value)} is a subtitle sidecar. Use Add Subtitle while an item is active.")
              )
            )
          else
            resolveLocalPlayableItem(value).map { item =>
              ResolveResponse(List(item), Nil)
            }
      }

    private def resolveLocalPlaylist(value: String): IO[ResolveResponse] =
      readTextFile(value).flatMap { text =>
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else resolvePath(dirname(value), entry)
        }
        resolveMany(entries)
      }

    private def resolveRemotePlaylist(value: String): IO[ResolveResponse] =
      fetchText(value).flatMap { text =>
        val base = value
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else newUrl(entry, Some(base)).toString
        }
        resolveMany(entries)
      }

    private def playlistEntries(value: String): List[String] =
      value
        .split("\n")
        .toList
        .map(_.trim)
        .filter(line => line.nonEmpty && !line.startsWith("#"))

    private def isLikelyUrl(value: String): Boolean =
      value.startsWith("http://") || value.startsWith("https://") || value.startsWith("file:") || value.startsWith("magnet:?")

    private def stat(value: String): IO[Option[js.Dynamic]] =
      IO.async_[Option[js.Dynamic]] { callback =>
        fsModule.stat(
          value,
          js.Any
            .fromFunction2((error: js.Any, stats: js.Dynamic) =>
              if js.isUndefined(error) || error == null then
                if js.isUndefined(stats) || stats == null then callback(Right(None))
                else callback(Right(Some(stats)))
              else callback(Right(None))
            )
            .asInstanceOf[js.Function2[js.Any, js.Dynamic, Unit]]
        )
      }

    private def isDirectory(entry: js.Dynamic): Boolean =
      entry.selectDynamic("isDirectory").asInstanceOf[js.Dynamic].call(entry).asInstanceOf[Boolean]

    private def readTextFile(value: String): IO[String] =
      promiseToIO(fsPromises.readFile(value, "utf8").asInstanceOf[js.Promise[String]])

    private def fetchText(url: String): IO[String] =
      promiseToIO(js.Dynamic.global.fetch(url).asInstanceOf[js.Promise[js.Dynamic]]).flatMap { response =>
        promiseToIO(response.text().asInstanceOf[js.Promise[String]])
      }

    private def headContentType(url: String): IO[Option[String]] =
      promiseToIO(
        js.Dynamic.global
          .fetch(url, js.Dynamic.literal(method = "HEAD", redirect = "follow"))
          .asInstanceOf[js.Promise[js.Dynamic]]
      ).attempt.flatMap {
        case Right(response) =>
          IO(response.headers.get("content-type").asInstanceOf[js.UndefOr[String]].toOption)
        case Left(_) => IO.pure(None)
      }

    private def extractWebStream(url: String): IO[ResolveResponse] =
      promiseToIO(
        YoutubeDl(
          url,
          js.Dynamic.literal(
            dumpSingleJson = true,
            noWarnings = true,
            noPlaylist = true,
            skipDownload = true,
            preferFreeFormats = true
          )
        )
      ).attempt.map {
        case Left(error) =>
          ResolveResponse(Nil, List(s"Couldn't extract a playable stream from $url: ${nonBlank(error.getMessage).getOrElse("unknown error")}"))
        case Right(stdout) =>
          val payload = js.JSON.parse(stdout).asInstanceOf[js.Dynamic]
          val chosen = chooseBestFormat(payload)
          val streamUrl = chosen.flatMap(f => optString(f, "url"))
          streamUrl match
            case None => ResolveResponse(Nil, List(s"No playable stream could be extracted from $url"))
            case Some(playbackUrl) =>
              val headers = collectHeaders(
                Option(payload.selectDynamic("http_headers")).getOrElse(chosen.orNull.selectDynamic("http_headers"))
              )
              val isHls =
                chosen.exists { format =>
                  val protocol = optString(format, "protocol").getOrElse("")
                  val ext = optString(format, "ext").getOrElse("")
                  protocol.contains("m3u8") || ext.contains("m3u8")
                } || playbackUrl.contains(".m3u8")

              ResolveResponse(
                List(
                  directItem(
                    name = optString(payload, "title").getOrElse(url),
                    playbackUrl = playbackUrl,
                    sourceType = "extracted-url",
                    uri = Some(url),
                    isHls = isHls,
                    requestHeaders = headers
                  )
                ),
                Nil
              )
      }

    private def chooseBestFormat(payload: js.Dynamic): Option[js.Dynamic] =
      payload
        .selectDynamic("formats")
        .asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
        .toOption
        .map(_.toList.filter(format => optString(format, "url").nonEmpty))
        .flatMap { formats =>
          formats.sortBy(format => -formatScore(format)).headOption
        }
        .orElse(Option(payload))

    private def formatScore(format: js.Dynamic): Double =
      val hasVideo = optString(format, "vcodec").exists(_ != "none")
      val hasAudio = optString(format, "acodec").exists(_ != "none")
      val height = optDouble(format, "height").getOrElse(0d)
      val bitrate = optDouble(format, "tbr").getOrElse(0d)
      (if hasVideo then 2_000_000d else 0d) + (if hasAudio then 400_000d else 0d) + height * 1000d + bitrate

    private def collectHeaders(any: js.Any): Map[String, String] =
      any match
        case value if js.isUndefined(value) || value == null => Map.empty
        case dynamic =>
          js.Object
            .entries(dynamic.asInstanceOf[js.Object])
            .toList
            .map(entry => entry(0).toString -> entry(1).toString)
            .toMap

    private def openTorrent(input: String): IO[ResolveResponse] =
      IO.async_[ResolveResponse] { callback =>
        val sessionId = RandomUUID()
        val torrent = torrentClient.add(input)
        val session = TorrentSession(
          sessionId = sessionId,
          torrent = torrent,
          server = None,
          baseUrl = None,
          activeFileIndex = 0,
          playableItems = Nil,
          status = defaultTorrentStatus(sessionId),
          lastStatusEmitAt = 0L,
          cachedAvailableRanges = Nil,
          lastAvailableRangesAt = 0L,
          availableRangesFileIndex = -1,
          pendingStatusRefresh = None,
          statusRefreshWorkerScheduled = false
        )

        enqueueCallback(sessions.update(_ + (sessionId -> session)) *> emitTorrentStatus(session))

        torrent.on(
          "infoHash",
          js.Any
            .fromFunction0(() => enqueueTorrentStatusRefresh(session, "opening", "Info hash resolved."))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "metadata",
          js.Any
            .fromFunction0(() => enqueueTorrentStatusRefresh(session, "metadata", "Torrent metadata acquired."))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "download",
          js.Any
            .fromFunction1((_: js.Any) =>
              enqueueTorrentStatusRefresh(session, "downloading", "Downloading and streaming.", minimumEmitGapMillis = 600L)
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        torrent.on(
          "upload",
          js.Any
            .fromFunction1((_: js.Any) =>
              enqueueTorrentStatusRefresh(session, "downloading", "Downloading and streaming.", minimumEmitGapMillis = 600L)
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        torrent.on(
          "done",
          js.Any
            .fromFunction0(() => enqueueTorrentStatusRefresh(session, "complete", "Torrent finished downloading."))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "warning",
          js.Any
            .fromFunction1((warning: js.Dynamic) =>
              enqueueTorrentStatusRefresh(session, "warning", warning.message.toString)
            )
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        torrent.on(
          "error",
          js.Any
            .fromFunction1((error: js.Dynamic) =>
              val message = optString(error, "message").getOrElse("Torrent failed to open.")
              enqueueTorrentStatusRefresh(session, "error", message)
              callback(Right(ResolveResponse(Nil, List(message))))
            )
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        torrent.on(
          "ready",
          js.Any
            .fromFunction0(() =>
              enqueueCallback(
                buildTorrentItems(session).attempt.flatMap {
                  case Left(error) => IO(callback(Right(ResolveResponse(Nil, List(error.getMessage)))))
                  case Right(response) => IO(callback(Right(response)))
                }
              )
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    private def buildTorrentItems(session: TorrentSession): IO[ResolveResponse] =
      createTorrentServer(session).flatMap { baseUrl =>
        val files = torrentFiles(session).toList
        val playableEntries = files.zipWithIndex
          .filter(entry => videoExtensions.contains(lowerExt(entry._1.selectDynamic("name").toString)))
          .sortBy(entry => -torrentFileScore(entry._1))
        val subtitleEntries = files.zipWithIndex.filter(entry => subtitleExtensions.contains(lowerExt(entry._1.selectDynamic("name").toString)))

        if playableEntries.isEmpty then
          IO.pure(ResolveResponse(Nil, List("No playable video files were found in this torrent.")))
        else
          val defaultFileIndex = playableEntries.head._2
          session.activeFileIndex = defaultFileIndex
          session.baseUrl = Some(baseUrl)
          session.playableItems = playableEntries.map { case (file, fileIndex) =>
            SourceItem(
              id = s"${session.sessionId}:$fileIndex",
              kind = "stream",
              name = basename(file.selectDynamic("name").toString),
              path = None,
              uri = Some(s"$baseUrl/file/$fileIndex"),
              playbackUrl = s"$baseUrl/file/$fileIndex",
              sourceType = "torrent",
              streamSessionId = Some(session.sessionId),
              streamIndex = Some(fileIndex),
              subtitleCandidates = subtitleEntries.map { case (subtitleFile, subtitleIndex) =>
                SubtitleCandidate(
                  id = s"${session.sessionId}:subtitle:$subtitleIndex",
                  name = basename(subtitleFile.selectDynamic("name").toString),
                  sourceUrl = s"$baseUrl/file/$subtitleIndex",
                  kind = "torrent-sidecar",
                  language = None
                )
              },
              requestHeaders = Map.empty,
              isHls = false
            )
          }

          prioritizeTorrentFile(session, defaultFileIndex) *>
            refreshTorrentStatus(session, "ready", s"Ready to play ${optString(session.torrent, "name").getOrElse("torrent")}.")
            .as(ResolveResponse(session.playableItems, Nil))
      }

    private def prioritizeTorrentFile(session: TorrentSession, fileIndex: Int): IO[Unit] =
      IO {
        val files = torrentFiles(session)
        files.zipWithIndex.foreach { case (file, index) =>
          val deselect = file.selectDynamic("deselect")
          if index != fileIndex && !js.isUndefined(deselect) && deselect != null then
            deselect.call(file)
        }

        torrentFile(session, fileIndex).foreach { file =>
          val select = file.selectDynamic("select")
          if !js.isUndefined(select) && select != null then select.call(file, 50)
        }
      }

    private def torrentBitfieldHas(bitfield: js.Dynamic, pieceIndex: Int): Boolean =
      val get = bitfield.selectDynamic("get")
      !js.isUndefined(get) && get != null && get.call(bitfield, pieceIndex).asInstanceOf[Boolean]

    private def torrentPieceLength(torrent: js.Dynamic, pieceIndex: Int): Double =
      val defaultPieceLength = optDouble(torrent, "pieceLength").getOrElse(0d)
      val lastPieceLength = optDouble(torrent, "lastPieceLength").getOrElse(defaultPieceLength)
      val pieceCount = torrent.selectDynamic("pieces").asInstanceOf[js.Array[js.Dynamic]].length
      if pieceIndex == pieceCount - 1 then lastPieceLength else defaultPieceLength

    private def mergeProgressSpan(
        current: Option[(Double, Double)],
        next: (Double, Double),
        acc: List[ProgressSpan]
    ): (Option[(Double, Double)], List[ProgressSpan]) =
      current match
        case Some((lastStart, lastEnd)) if next._1 <= lastEnd + 0.0005d =>
          (Some((lastStart, math.max(lastEnd, next._2))), acc)
        case Some((lastStart, lastEnd)) =>
          (Some(next), ProgressSpan(lastStart, lastEnd) :: acc)
        case None =>
          (Some(next), acc)

    private def finalizeProgressSpans(
        current: Option[(Double, Double)],
        acc: List[ProgressSpan]
    ): List[ProgressSpan] =
      current match
        case Some((start, end)) => (ProgressSpan(start, end) :: acc).reverse
        case None => acc.reverse

    private def torrentAvailableRanges(session: TorrentSession): IO[List[ProgressSpan]] =
      torrentFile(session, session.activeFileIndex) match
        case None => IO.pure(Nil)
        case Some(file) =>
          val now = System.currentTimeMillis()
          val cacheFresh =
            session.availableRangesFileIndex == session.activeFileIndex &&
              now - session.lastAvailableRangesAt < 1400L

          if cacheFresh then IO.pure(session.cachedAvailableRanges)
          else
            optDynamic(session.torrent, "bitfield") match
              case None => IO.pure(Nil)
              case Some(bitfield) =>
                val fileOffset = optDouble(file, "offset").getOrElse(0d)
                val fileLength = optDouble(file, "length").getOrElse(0d)
                val startPiece = optInt(file, "_startPiece").getOrElse(-1)
                val endPiece = optInt(file, "_endPiece").getOrElse(-1)
                val pieceLength = optDouble(session.torrent, "pieceLength").getOrElse(0d)

                if fileLength <= 0d || startPiece < 0 || endPiece < startPiece || pieceLength <= 0d then IO.pure(Nil)
                else
                  val batchSize = 320

                  def loop(
                      nextPieceIndex: Int,
                      currentRange: Option[(Double, Double)],
                      acc: List[ProgressSpan]
                  ): IO[List[ProgressSpan]] =
                    val batchEnd = math.min(endPiece, nextPieceIndex + batchSize - 1)
                    var openRange = currentRange
                    var ranges = acc
                    var pieceIndex = nextPieceIndex

                    while pieceIndex <= batchEnd do
                      if torrentBitfieldHas(bitfield, pieceIndex) then
                        val pieceStart = pieceIndex.toDouble * pieceLength
                        val pieceEnd = pieceStart + torrentPieceLength(session.torrent, pieceIndex)
                        val overlapStart = math.max(pieceStart, fileOffset)
                        val overlapEnd = math.min(pieceEnd, fileOffset + fileLength)

                        if overlapEnd > overlapStart then
                          val normalized = (
                            clamp01((overlapStart - fileOffset) / fileLength),
                            clamp01((overlapEnd - fileOffset) / fileLength)
                          )
                          val merged = mergeProgressSpan(openRange, normalized, ranges)
                          openRange = merged._1
                          ranges = merged._2

                      pieceIndex += 1

                    if batchEnd >= endPiece then
                      IO.pure(finalizeProgressSpans(openRange, ranges))
                    else IO.cede *> loop(batchEnd + 1, openRange, ranges)

                  loop(startPiece, None, Nil).flatTap { ranges =>
                    IO {
                      session.cachedAvailableRanges = ranges
                      session.lastAvailableRangesAt = System.currentTimeMillis()
                      session.availableRangesFileIndex = session.activeFileIndex
                    }
                  }

    private def torrentFileScore(file: js.Dynamic): Double =
      val name = file.selectDynamic("name").toString.toLowerCase
      val length = optDouble(file, "length").getOrElse(0d)
      val bonusPenalty = if bonusHints.exists(name.contains) then 350_000_000d else 0d
      val extensionBonus = if videoExtensions.contains(lowerExt(name)) then 800_000_000d else 0d
      extensionBonus + length - bonusPenalty

    private def createTorrentServer(session: TorrentSession): IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: js.Dynamic, response: js.Dynamic) => serveTorrentRequest(session, request, response))
            .asInstanceOf[js.Function2[js.Dynamic, js.Dynamic, Unit]]
        )

        server.once(
          "error",
          js.Any
            .fromFunction1((error: js.Dynamic) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        server.listen(
          0,
          "127.0.0.1",
          js.Any
            .fromFunction0(() =>
              val address = server.address()
              session.server = Some(server)
              callback(Right(s"http://127.0.0.1:${address.port.asInstanceOf[Int]}/session/${session.sessionId}"))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    private def ensureLocalMediaServer: IO[String] =
      localMediaBaseUrl match
        case Some(baseUrl) => IO.pure(baseUrl)
        case None => createLocalMediaServer

    private def createLocalMediaServer: IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: js.Dynamic, response: js.Dynamic) => serveLocalMediaRequest(request, response))
            .asInstanceOf[js.Function2[js.Dynamic, js.Dynamic, Unit]]
        )

        server.once(
          "error",
          js.Any
            .fromFunction1((error: js.Dynamic) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        server.listen(
          0,
          "127.0.0.1",
          js.Any
            .fromFunction0(() =>
              val address = server.address()
              val baseUrl = s"http://127.0.0.1:${address.port.asInstanceOf[Int]}"
              localMediaServer = Some(server)
              localMediaBaseUrl = Some(baseUrl)
              callback(Right(baseUrl))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    private def localMediaUrl(value: String): IO[String] =
      ensureLocalMediaServer.map { baseUrl =>
        val encodedPath = encodeLocalMediaPath(value)
        val suffix = if encodedPath.startsWith("/") then encodedPath else s"/$encodedPath"
        s"$baseUrl/local/$localMediaToken$suffix"
      }

    private def localDirectItem(name: String, value: String, sourceType: String, isHls: Boolean = false): IO[SourceItem] =
      localMediaUrl(value).map { playbackUrl =>
        directItem(name, playbackUrl, sourceType, path = Some(value), isHls = isHls)
      }

    private def localSubtitleCandidate(value: String): IO[SubtitleCandidate] =
      localMediaUrl(value).map { sourceUrl =>
        SubtitleCandidate(
          id = RandomUUID(),
          name = basename(value),
          sourceUrl = sourceUrl,
          kind = "external",
          language = None
        )
      }

    private def resolveLocalPlayableItem(value: String): IO[SourceItem] =
      localDirectItem(basename(value), value, "local")

    private def compatibilityItem(value: String): IO[SourceItem] =
      ensureCompatibilitySession(value).flatMap { session =>
        compatibilityPlaybackUrl(session.sessionId).map { playbackUrl =>
          directItem(
            name = basename(value),
            playbackUrl = playbackUrl,
            sourceType = "local-compat",
            path = Some(value),
            isHls = false
          )
        }
      }

    private def compatibilityPlaybackUrl(sessionId: String): IO[String] =
      ensureLocalMediaServer.map(baseUrl => s"$baseUrl/compat/$sessionId/compat.mp4")

    private def ensureCompatibilitySession(sourcePath: String): IO[CompatibilitySession] =
      IO(compatibilitySourceIndex.get(sourcePath).flatMap(compatibilitySessions.get)).flatMap {
        case Some(session) => IO.pure(session)
        case None => createCompatibilitySession(sourcePath)
      }

    private def createCompatibilitySession(sourcePath: String): IO[CompatibilitySession] =
      ffmpegPath match
        case None =>
          IO.raiseError(new RuntimeException("removed-package is unavailable, so unsupported audio cannot be transcoded."))
        case Some(binaryPath) =>
          for
            sessionId <- IO(RandomUUID())
            tempDir <- mkTempDir("metals-media-player-compat-")
            outputPath = resolvePath(tempDir, "compat.mp4")
            session <- spawnCompatibilitySession(sessionId, sourcePath, tempDir, outputPath, binaryPath)
            _ <- awaitCompatibilityOutput(session)
            _ <- IO {
              compatibilitySessions = compatibilitySessions.updated(sessionId, session)
              compatibilitySourceIndex = compatibilitySourceIndex.updated(sourcePath, sessionId)
            }
          yield session

    private def mkTempDir(prefix: String): IO[String] =
      promiseToIO(
        fsPromises
          .mkdtemp(pathModule.join(tmpDir, prefix).asInstanceOf[String])
          .asInstanceOf[js.Promise[String]]
      )

    private def spawnCompatibilitySession(
        sessionId: String,
        sourcePath: String,
        tempDir: String,
        outputPath: String,
        binaryPath: String
    ): IO[CompatibilitySession] =
      IO {
        val stderr = new StringBuilder
        val child = childProcessModule.spawn(
          binaryPath,
          js.Array(
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            sourcePath,
            "-map",
            "0:v:0",
            "-map",
            "0:a:0?",
            "-c:v",
            "copy",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-sn",
            "-dn",
            "-movflags",
            "+faststart",
            outputPath
          ),
          js.Dynamic.literal(stdio = js.Array("ignore", "ignore", "pipe"))
        )

        child.stderr.on(
          "data",
          js.Any
            .fromFunction1((chunk: js.Any) =>
              if stderr.length < 4000 then stderr.append(chunk.toString)
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )

        CompatibilitySession(
          sessionId = sessionId,
          sourcePath = sourcePath,
          tempDir = tempDir,
          outputPath = outputPath,
          process = child,
          stderr = stderr
        )
      }

    private def awaitCompatibilityExit(session: CompatibilitySession): IO[Int] =
      IO.async_[Int] { callback =>
        val process = session.process
        val closeListener =
          js.Any
            .fromFunction2((code: js.Any, _: js.Any) =>
              val exitCode =
                if js.isUndefined(code) || code == null then 0
                else code.toString.toIntOption.getOrElse(0)
              callback(Right(exitCode))
            )
            .asInstanceOf[js.Function2[js.Any, js.Any, Unit]]
        val errorListener =
          js.Any
            .fromFunction1((error: js.Any) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Any, Unit]]

        process.once("close", closeListener)
        process.once("error", errorListener)
      }

    private def awaitCompatibilityOutput(session: CompatibilitySession): IO[Unit] =
      awaitCompatibilityExit(session).flatMap { exitCode =>
        if exitCode != 0 then
          IO.raiseError(
            new RuntimeException(
              nonBlank(session.stderr.toString.trim).getOrElse(s"Compatibility transcode exited with code $exitCode.")
            )
          )
        else
          stat(session.outputPath).flatMap {
            case Some(_) => IO.unit
            case None =>
              IO.raiseError(new RuntimeException("Compatibility transcode finished without producing compat.mp4."))
          }
      }

    private def encodeLocalMediaPath(value: String): String =
      pathModule
        .resolve(value)
        .asInstanceOf[String]
        .replace("\\", "/")
        .split("/", -1)
        .toList
        .map(encodeUrlPathSegment)
        .mkString("/")

    private def decodeLocalMediaPath(pathname: String): Option[String] =
      val prefix = s"/local/$localMediaToken"
      if !pathname.startsWith(prefix) then None
      else
        val decoded = pathname
          .stripPrefix(prefix)
          .split("/", -1)
          .toList
          .map(decodeUrlPathSegment)
          .mkString("/")

        Option.when(decoded.nonEmpty) {
          if decoded.matches("/[A-Za-z]:/.*") then decoded.drop(1)
          else decoded
        }

    private def serveLocalMediaRequest(request: js.Dynamic, response: js.Dynamic): Unit =
      writeCorsHeaders(response)
      if request.method.toString == "OPTIONS" then
        response.writeHead(204)
        response.end()
      else
        val url = newUrl(request.url.toString, Some("http://127.0.0.1"))
        decodeCompatibilityRequest(url.pathname.toString)
          .orElse(decodeLocalMediaPath(url.pathname.toString).map(localPath => Left(localPath)))
          match
            case None =>
              response.writeHead(404)
              response.end("Not found")
            case Some(Left(localPath)) =>
              runDetached(s"serve local file: ${basename(localPath)}")(serveLocalFile(localPath, request, response))
            case Some(Right((session, relativePath))) =>
              runDetached(s"serve compatibility file: $relativePath")(serveCompatibilityFile(session, relativePath, request, response))

    private def decodeCompatibilityRequest(pathname: String): Option[Either[String, (CompatibilitySession, String)]] =
      val segments = pathname.split("/").toList.filter(_.nonEmpty)
      segments match
        case "compat" :: sessionId :: fileSegments if fileSegments.nonEmpty =>
          compatibilitySessions.get(sessionId).flatMap { session =>
            val relativePath = fileSegments.map(decodeUrlPathSegment).mkString("/")
            sanitizeRelativePath(relativePath).map(path => Right((session, path)))
          }
        case _ => None

    private def sanitizeRelativePath(value: String): Option[String] =
      val segments = value.split("/").toList
      Option.when(segments.nonEmpty && segments.forall(segment => segment.nonEmpty && segment != "." && segment != ".."))(value)

    private def serveLocalFile(localPath: String, request: js.Dynamic, response: js.Dynamic): IO[Unit] =
      serveFilesystemPath(localPath, request, response, directoryMessage = "Directories are not supported")

    private def serveCompatibilityFile(
        session: CompatibilitySession,
        relativePath: String,
        request: js.Dynamic,
        response: js.Dynamic
    ): IO[Unit] =
      serveFilesystemPath(resolvePath(session.tempDir, relativePath), request, response, directoryMessage = "Compatibility stream directories are not supported")

    private def serveFilesystemPath(
        filePath: String,
        request: js.Dynamic,
        response: js.Dynamic,
        directoryMessage: String
    ): IO[Unit] =
      stat(filePath)
        .flatMap {
          case None =>
            IO {
              response.writeHead(404)
              response.end("Unknown file")
              ()
            }
          case Some(entry) if isDirectory(entry) =>
            IO {
              response.writeHead(403)
              response.end(directoryMessage)
              ()
            }
          case Some(entry) =>
            val length = optDouble(entry, "size").getOrElse(0d).toLong
            IO {
              serveRangedContent(request, response, basename(filePath), length) { (start, end) =>
                fsModule.createReadStream(filePath, js.Dynamic.literal(start = start, end = end))
              }
            }
        }
        .handleErrorWith { error =>
          IO {
            val headersSent = response.selectDynamic("headersSent").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
            val writableEnded = response.selectDynamic("writableEnded").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
            if !headersSent && !writableEnded then
              response.writeHead(500)
              response.end(nonBlank(error.getMessage).getOrElse("Failed to stream file"))
            ()
          }
        }

    private def writeCorsHeaders(response: js.Dynamic): Unit =
      response.setHeader("Access-Control-Allow-Origin", "*")
      response.setHeader("Access-Control-Allow-Headers", "*")

    private def serveRangedContent(
        request: js.Dynamic,
        response: js.Dynamic,
        name: String,
        length: Long
    )(streamFactory: (Long, Long) => js.Dynamic): Unit =
      if length <= 0 then
        response.writeHead(404)
        response.end("Empty file")
      else
        val rangeInfo = parseRangeHeader(optString(request.headers, "range"), length)
        val start = rangeInfo._1
        val end = rangeInfo._2
        val partial = rangeInfo._3
        val chunkSize = end - start + 1
        val contentType = MimeModule.lookup(name).toString

        response.setHeader("Accept-Ranges", "bytes")
        response.setHeader("Content-Type", if contentType == "false" then "application/octet-stream" else contentType)
        response.setHeader("Content-Length", chunkSize.toString)

        if partial then
          response.setHeader("Content-Range", s"bytes $start-$end/$length")
          response.writeHead(206)
        else response.writeHead(200)

        if request.method.toString == "HEAD" then response.end()
        else
          val stream = streamFactory(start, end)

          response.once(
            "close",
            js.Any
              .fromFunction0(() =>
                val destroy = stream.selectDynamic("destroy")
                if !js.isUndefined(destroy) && destroy != null then destroy.call(stream)
              )
              .asInstanceOf[js.Function0[Unit]]
          )

          stream.once(
            "error",
            js.Any
              .fromFunction1((_: js.Dynamic) =>
                val writableEnded =
                  response.selectDynamic("writableEnded").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
                val destroyed =
                  response.selectDynamic("destroyed").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)

                if !writableEnded && !destroyed then
                  response.writeHead(499)
                  response.end()
              )
              .asInstanceOf[js.Function1[js.Dynamic, Unit]]
          )

          stream.pipe(response)

    private def parseRangeHeader(header: Option[String], totalLength: Long): (Long, Long, Boolean) =
      header match
        case Some(value) if value.startsWith("bytes=") =>
          value.stripPrefix("bytes=").split("-", 2).toList match
            case startRaw :: endRaw :: Nil =>
              val start = if startRaw.nonEmpty then startRaw.toLongOption.getOrElse(0L) else 0L
              val end = if endRaw.nonEmpty then math.min(endRaw.toLongOption.getOrElse(totalLength - 1), totalLength - 1) else totalLength - 1
              (start, end, true)
            case _ => (0L, totalLength - 1, false)
        case _ => (0L, totalLength - 1, false)

    private def serveTorrentRequest(session: TorrentSession, request: js.Dynamic, response: js.Dynamic): Unit =
      writeCorsHeaders(response)
      if request.method.toString == "OPTIONS" then
        response.writeHead(204)
        response.end()
      else
        val url = newUrl(request.url.toString, Some("http://127.0.0.1"))
        val segments = url.pathname.toString.split("/").toList
        val maybeIndex = segments.lastOption.flatMap(value => value.toIntOption)
        maybeIndex match
          case None =>
            response.writeHead(404)
            response.end("Not found")
          case Some(fileIndex) =>
            torrentFile(session, fileIndex) match
              case None =>
                response.writeHead(404)
                response.end("Unknown file")
              case Some(file) =>
                val length = optDouble(file, "length").getOrElse(0d).toLong
                serveRangedContent(request, response, file.selectDynamic("name").toString, length) { (start, end) =>
                  file.createReadStream(js.Dynamic.literal(start = start, end = end))
                }

    private def updateTorrentStatus(
        session: TorrentSession,
        phase: String,
        message: String,
        currentFile: Option[js.Dynamic],
        currentFileProgress: Double,
        availableRanges: List[ProgressSpan]
    ): Unit =
      session.status = TorrentStatus(
        phase = phase,
        message = message,
        sessionId = session.sessionId,
        name = optString(session.torrent, "name"),
        currentFileName = currentFile.map(_.selectDynamic("name").toString),
        progress = optDouble(session.torrent, "progress").getOrElse(0d),
        currentFileProgress = currentFileProgress,
        availableRanges = availableRanges,
        downloadSpeed = optDouble(session.torrent, "downloadSpeed").getOrElse(0d),
        uploadSpeed = optDouble(session.torrent, "uploadSpeed").getOrElse(0d),
        peers = optInt(session.torrent, "numPeers").getOrElse(0),
        infoHash = optString(session.torrent, "infoHash")
      )

    private def shouldForceTorrentStatusEmit(previousStatus: TorrentStatus, nextStatus: TorrentStatus): Boolean =
      previousStatus.phase != nextStatus.phase ||
        previousStatus.message != nextStatus.message ||
        previousStatus.currentFileName != nextStatus.currentFileName

    private def refreshTorrentStatus(
        session: TorrentSession,
        phase: String,
        message: String,
        minimumEmitGapMillis: Long = 0L
    ): IO[Unit] =
      val previousStatus = session.status
      val dueForRefresh = shouldRefreshTorrentStatus(session, phase, message, minimumEmitGapMillis)

      if !dueForRefresh then IO.unit
      else
        for
          currentFile <- IO.pure(torrentFile(session, session.activeFileIndex))
          currentFileProgress <- IO.pure(torrentCurrentFileProgress(session, currentFile))
          availableRanges <- torrentAvailableRanges(session)
          _ <- IO(updateTorrentStatus(session, phase, message, currentFile, currentFileProgress, availableRanges))
          shouldForceEmit <- IO.pure(shouldForceTorrentStatusEmit(previousStatus, session.status))
          _ <- emitTorrentStatus(session, shouldForceEmit, minimumEmitGapMillis)
        yield ()

    private def emitTorrentStatus(
        session: TorrentSession,
        force: Boolean = false,
        minimumEmitGapMillis: Long = 0L
    ): IO[Unit] =
      val now = System.currentTimeMillis()
      if force || minimumEmitGapMillis <= 0L || now - session.lastStatusEmitAt >= minimumEmitGapMillis then
        IO(session.lastStatusEmitAt = now) *>
          sendRendererEvent(ShellEventEnvelope(`type` = "torrent-status", status = Some(session.status)))
      else IO.unit

    private def enqueueTorrentStatusRefresh(
        session: TorrentSession,
        phase: String,
        message: String,
        minimumEmitGapMillis: Long = 0L
    ): Unit =
      session.pendingStatusRefresh = Some((phase, message, minimumEmitGapMillis))
      if !session.statusRefreshWorkerScheduled then
        session.statusRefreshWorkerScheduled = true
        enqueueCallback(processTorrentStatusRefresh(session))

    private def processTorrentStatusRefresh(session: TorrentSession): IO[Unit] =
      IO(session.pendingStatusRefresh).flatMap {
        case None =>
          IO(session.statusRefreshWorkerScheduled = false)
        case Some((phase, message, minimumEmitGapMillis)) =>
          IO(session.pendingStatusRefresh = None) *>
            refreshTorrentStatus(session, phase, message, minimumEmitGapMillis).attempt *>
            processTorrentStatusRefresh(session)
      }

    private def selectTorrentFile(sessionId: String, fileIndex: Int): IO[Option[SourceItem]] =
      sessions.get.map(_.get(sessionId)).flatMap {
        case None => IO.pure(None)
        case Some(session) =>
          val selected = session.playableItems.find(_.streamIndex.contains(fileIndex))
          IO(updateSelectedTorrentFile(session, fileIndex, selected)) *>
            prioritizeTorrentFile(session, fileIndex) *>
            emitTorrentStatus(session, force = true) *>
            IO(enqueueTorrentStatusRefresh(session, session.status.phase, session.status.message, minimumEmitGapMillis = 750L)) *>
            IO.pure(selected)
      }

    private def destroyTorrentSession(sessionId: String): IO[Unit] =
      sessions.modify { current =>
        val next = current - sessionId
        (next, current.get(sessionId))
      }.flatMap {
        case None => IO.unit
        case Some(session) =>
          closeServer(session.server) *> destroyTorrent(session.torrent)
      }

    private def destroyAllTorrents: IO[Unit] =
      sessions.get.flatMap(_.keys.toList.traverse_(destroyTorrentSession)) *>
        IO.async_[Unit] { callback =>
          torrentClient.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
        }

    private def closeServerNoWait(server: Option[js.Dynamic]): IO[Unit] =
      IO {
        server.foreach { value =>
          try value.close(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
          catch case _: Throwable => ()
        }
      }

    private def destroyTorrentNoWait(torrent: js.Dynamic): IO[Unit] =
      IO {
        if !js.isUndefined(torrent) && torrent != null then
          try torrent.destroy(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
          catch case _: Throwable => ()
      }

    private def destroyAllTorrentsFast: IO[Unit] =
      sessions.modify(current => (Map.empty, current.values.toList)).flatMap { activeSessions =>
        activeSessions.traverse_(session => closeServerNoWait(session.server) *> destroyTorrentNoWait(session.torrent)) *>
          IO {
            try torrentClient.destroy(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
            catch case _: Throwable => ()
          }
      }

    private def closeServer(server: Option[js.Dynamic]): IO[Unit] =
      server match
        case None => IO.unit
        case Some(value) =>
          IO.async_[Unit] { callback =>
            value.close(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
          }

    private def closeLocalMediaServer: IO[Unit] =
      closeServer(localMediaServer) *> IO {
        localMediaServer = None
        localMediaBaseUrl = None
      }

    private def closeLocalMediaServerFast: IO[Unit] =
      closeServerNoWait(localMediaServer) *> IO {
        localMediaServer = None
        localMediaBaseUrl = None
      }

    private def closeCompatibilitySessions: IO[Unit] =
      IO(compatibilitySessions.values.toList).flatMap(_.traverse_(destroyCompatibilitySession)) *> IO {
        compatibilitySessions = Map.empty
        compatibilitySourceIndex = Map.empty
      }

    private def closeCompatibilitySessionsFast: IO[Unit] =
      IO {
        val activeSessions = compatibilitySessions.values.toList
        compatibilitySessions = Map.empty
        compatibilitySourceIndex = Map.empty
        activeSessions
      }.flatMap(_.traverse_(destroyCompatibilitySessionFast))

    private def destroyCompatibilitySession(session: CompatibilitySession): IO[Unit] =
      IO {
        val kill = session.process.selectDynamic("kill")
        if !js.isUndefined(kill) && kill != null then
          try kill.call(session.process, "SIGKILL")
          catch case _: Throwable => ()
      } *> promiseToIO(
        fsPromises
          .rm(session.tempDir, js.Dynamic.literal(recursive = true, force = true))
          .asInstanceOf[js.Promise[js.Any]]
      ).handleErrorWith(error => shellDebug(s"compatibility cleanup failed for ${session.sessionId}: ${errorText(error)}")).void

    private def destroyCompatibilitySessionFast(session: CompatibilitySession): IO[Unit] =
      IO {
        val kill = session.process.selectDynamic("kill")
        if !js.isUndefined(kill) && kill != null then
          try kill.call(session.process, "SIGKILL")
          catch case _: Throwable => ()
      } *> IO {
        runDetached(s"compatibility cleanup ${session.sessionId}")(
          promiseToIO(
            fsPromises
              .rm(session.tempDir, js.Dynamic.literal(recursive = true, force = true))
              .asInstanceOf[js.Promise[js.Any]]
          ).handleErrorWith(error => shellDebug(s"compatibility cleanup failed for ${session.sessionId}: ${errorText(error)}")).void
        )
      }

    private def fastQuitCleanup: IO[Unit] =
      updatePowerSaveBlocker(PlaybackPowerState(playing = false, paused = true)) *>
        disposeNativePlayer *>
        closeCompatibilitySessionsFast *>
        closeLocalMediaServerFast *>
        destroyAllTorrentsFast

    private def destroyTorrent(torrent: js.Dynamic): IO[Unit] =
      IO.async_[Unit] { callback =>
        if js.isUndefined(torrent) || torrent == null then callback(Right(()))
        else torrent.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
      }

    private def inspectMediaJson(raw: String): IO[String] =
      decodeIO[SourceItem](raw).flatMap { item =>
        inspectMedia(item.path.orElse(Some(item.playbackUrl)).orElse(item.uri))
          .map(result => JsonSupport.toJson(result))
      }

    private def inspectMedia(target: Option[String]): IO[Option[MediaProbe]] =
      target match
        case None => IO.pure(None)
        case Some(value) =>
          FFProbeStatic.path.toOption match
            case None => IO.pure(None)
            case Some(probePath) =>
              IO.async_[Option[MediaProbe]] { callback =>
                val child = childProcessModule.spawn(
                  probePath,
                  js.Array("-v", "quiet", "-print_format", "json", "-show_format", "-show_streams", value)
                )
                val output = new StringBuilder
                child.stdout.on(
                  "data",
                  js.Any
                    .fromFunction1((chunk: js.Any) => output.append(chunk.toString))
                    .asInstanceOf[js.Function1[js.Any, Unit]]
                )
                child.on(
                  "error",
                  js.Any
                    .fromFunction1((_: js.Any) => callback(Right(None)))
                    .asInstanceOf[js.Function1[js.Any, Unit]]
                )
                child.on(
                  "close",
                  js.Any
                    .fromFunction1((code: Int) =>
                      if code != 0 || output.isEmpty then callback(Right(None))
                      else
                        val parsed = js.JSON.parse(output.toString).asInstanceOf[js.Dynamic]
                        val streams =
                          parsed
                            .selectDynamic("streams")
                            .asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
                            .toOption
                            .map(_.toList)
                            .getOrElse(Nil)
                            .map { stream =>
                              MediaStream(
                                index = optInt(stream, "index").getOrElse(0),
                                codecType = optString(stream, "codec_type"),
                                codecName = optString(stream, "codec_name"),
                                width = optInt(stream, "width"),
                                height = optInt(stream, "height"),
                                channels = optInt(stream, "channels"),
                                language = optDynamic(stream, "tags").flatMap(tags => optString(tags, "language")),
                                title = optDynamic(stream, "tags").flatMap(tags => optString(tags, "title"))
                              )
                            }

                        callback(
                          Right(
                            Some(
                              MediaProbe(
                                duration =
                                  optDynamic(parsed, "format")
                                    .flatMap(format => optString(format, "duration"))
                                    .flatMap(_.toDoubleOption)
                                    .getOrElse(0d),
                                formatName = optDynamic(parsed, "format").flatMap(format => optString(format, "format_name")),
                                streams = streams,
                                tags = Map.empty
                              )
                            )
                          )
                        )
                    )
                    .asInstanceOf[js.Function1[Int, Unit]]
                )
              }

    private def updatePowerSaveBlocker(state: PlaybackPowerState): IO[Unit] =
      val shouldHold = state.playing && !state.paused
      powerBlockerId.get.flatMap {
        case None if shouldHold =>
          IO(powerSaveBlocker.start("prevent-display-sleep").asInstanceOf[Int]).flatMap(id => powerBlockerId.set(Some(id)))
        case Some(id) if !shouldHold && powerSaveBlocker.isStarted(id).asInstanceOf[Boolean] =>
          IO(powerSaveBlocker.stop(id)) *> powerBlockerId.set(None)
        case _ => IO.unit
      }

  def run: IO[Unit] =
    Dispatcher.parallel[IO].use { dispatcher =>
      Queue.unbounded[IO, IO[Unit]].flatMap { callbackQueue =>
        val runtime = ShellRuntime(dispatcher, callbackQueue)
        runtime.start *> IO.never
      }
    }
