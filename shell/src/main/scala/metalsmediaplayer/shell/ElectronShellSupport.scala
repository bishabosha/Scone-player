package metalsmediaplayer.shell

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Decoder
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object ElectronShellSupport:
  val pathModule = NodePathModule.asInstanceOf[js.Dynamic]
  val fsPromises = FsPromisesModule.asInstanceOf[js.Dynamic]
  val fsModule = FsModule.asInstanceOf[js.Dynamic]
  val httpModule = HttpModule.asInstanceOf[js.Dynamic]
  val osModule = OsModule.asInstanceOf[js.Dynamic]
  val childProcessModule = ChildProcessModule.asInstanceOf[js.Dynamic]
  val urlModule = UrlModule.asInstanceOf[js.Dynamic]

  val videoExtensions = Set(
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

  val directMediaExtensions = videoExtensions ++ Set(".aac", ".flac", ".m4a", ".mp3", ".ogg", ".opus", ".wav")
  val subtitleExtensions = Set(".ass", ".srt", ".ssa", ".sub", ".ttml", ".vtt")
  val playlistExtensions = Set(".m3u")
  val hlsExtensions = Set(".m3u8")
  val torrentExtensions = Set(".torrent")
  val bonusHints = List("sample", "trailer", "extras", "featurette", "behind", "preview")
  val browserFriendlyVideoCodecs = Set("av1", "h264", "hevc", "vp8", "vp9")
  val browserFriendlyAudioCodecs = Set("aac", "alac", "flac", "mp3", "opus", "pcm_s16le", "pcm_s24le", "vorbis")

  val debugLogPath = "/tmp/metals-media-player-debug.log"

  def promiseToIO[A](promise: js.Promise[A]): IO[A] =
    IO.fromFuture(IO(promise.toFuture))

  def optString(dynamic: js.Dynamic, field: String): Option[String] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[String])

  def optDouble(dynamic: js.Dynamic, field: String): Option[Double] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[Double])

  def optInt(dynamic: js.Dynamic, field: String): Option[Int] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[Int])

  def optDynamic(dynamic: js.Dynamic, field: String): Option[js.Dynamic] =
    val raw = dynamic.selectDynamic(field)
    if js.isUndefined(raw) || raw == null then None
    else Some(raw.asInstanceOf[js.Dynamic])

  def nonBlank(value: String): Option[String] =
    Option(value).filter(_.nonEmpty)

  def clamp01(value: Double): Double =
    value.max(0d).min(1d)

  def newUrl(value: String, base: Option[String] = None): js.Dynamic =
    base match
      case Some(baseValue) => js.Dynamic.newInstance(js.Dynamic.global.URL)(value, baseValue)
      case None => js.Dynamic.newInstance(js.Dynamic.global.URL)(value)

  def decodeIO[A: Decoder](raw: String): IO[A] =
    IO.fromEither(JsonSupport.fromJson[A](raw).leftMap(new RuntimeException(_)))

  def lowerExt(value: String): String =
    pathModule.extname(value).asInstanceOf[String].toLowerCase

  def basename(value: String): String =
    pathModule.basename(value).asInstanceOf[String]

  def dirname(value: String): String =
    pathModule.dirname(value).asInstanceOf[String]

  def resolvePath(base: String, value: String): String =
    pathModule.resolve(base, value).asInstanceOf[String]

  def joinPath(first: String, second: String, third: String, fourth: String = ""): String =
    if fourth.nonEmpty then pathModule.join(first, second, third, fourth).asInstanceOf[String]
    else pathModule.join(first, second, third).asInstanceOf[String]

  def fileUrlToPath(value: String): String =
    urlModule.fileURLToPath(value).asInstanceOf[String]

  def encodeUrlPathSegment(value: String): String =
    js.Dynamic.global.encodeURIComponent(value).asInstanceOf[String]

  def decodeUrlPathSegment(value: String): String =
    js.Dynamic.global.decodeURIComponent(value).asInstanceOf[String]

  def ffmpegPath: Option[String] =
    FFmpegStatic.asInstanceOf[js.UndefOr[String]].toOption.filter(_.nonEmpty)

  def tmpDir: String =
    osModule.tmpdir().asInstanceOf[String]

  def normalizeCodecName(value: Option[String]): String =
    value.getOrElse("").trim.toLowerCase

  def isBrowserFriendlyVideoCodec(value: Option[String]): Boolean =
    browserFriendlyVideoCodecs.contains(normalizeCodecName(value))

  def isBrowserFriendlyAudioCodec(value: Option[String]): Boolean =
    browserFriendlyAudioCodecs.contains(normalizeCodecName(value))

  def needsCompatibilityTranscode(probe: MediaProbe): Boolean =
    val hasSupportedVideo =
      probe.streams.exists(stream => stream.codecType.contains("video") && isBrowserFriendlyVideoCodec(stream.codecName))
    val hasUnsupportedAudio =
      probe.streams.exists(stream => stream.codecType.contains("audio") && !isBrowserFriendlyAudioCodec(stream.codecName))

    hasSupportedVideo && hasUnsupportedAudio

  def defaultTorrentStatus(sessionId: String): TorrentStatus =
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

  def directItem(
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
