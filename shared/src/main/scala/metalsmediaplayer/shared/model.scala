package metalsmediaplayer.shared

import io.circe.{Decoder, Encoder, Printer}
import io.circe.generic.semiauto.{deriveDecoder, deriveEncoder}
import io.circe.parser.decode

final case class SubtitleCandidate(
    id: String,
    name: String,
    sourceUrl: String,
    kind: String,
    language: Option[String] = None
)
object SubtitleCandidate:
  given Encoder[SubtitleCandidate] = deriveEncoder
  given Decoder[SubtitleCandidate] = deriveDecoder

final case class SourceItem(
    id: String,
    kind: String,
    name: String,
    path: Option[String],
    uri: Option[String],
    playbackUrl: String,
    sourceType: String,
    streamSessionId: Option[String],
    streamIndex: Option[Int],
    subtitleCandidates: List[SubtitleCandidate],
    requestHeaders: Map[String, String],
    isHls: Boolean
)
object SourceItem:
  given Encoder[SourceItem] = deriveEncoder
  given Decoder[SourceItem] = deriveDecoder

final case class ResolveResponse(
    items: List[SourceItem],
    errors: List[String]
)
object ResolveResponse:
  given Encoder[ResolveResponse] = deriveEncoder
  given Decoder[ResolveResponse] = deriveDecoder

final case class ProgressSpan(
    start: Double,
    end: Double
)
object ProgressSpan:
  given Encoder[ProgressSpan] = deriveEncoder
  given Decoder[ProgressSpan] = deriveDecoder

final case class TorrentStatus(
    kind: String = "torrent",
    phase: String,
    message: String,
    sessionId: String,
    name: Option[String],
    currentFileName: Option[String],
    progress: Double,
    currentFileProgress: Double,
    availableRanges: List[ProgressSpan],
    downloadSpeed: Double,
    uploadSpeed: Double,
    peers: Int,
    infoHash: Option[String]
)
object TorrentStatus:
  given Encoder[TorrentStatus] = deriveEncoder
  given Decoder[TorrentStatus] = deriveDecoder

final case class MediaStream(
    index: Int,
    codecType: Option[String],
    codecName: Option[String],
    width: Option[Int],
    height: Option[Int],
    channels: Option[Int],
    language: Option[String],
    title: Option[String]
)
object MediaStream:
  given Encoder[MediaStream] = deriveEncoder
  given Decoder[MediaStream] = deriveDecoder

final case class MediaProbe(
    duration: Double,
    formatName: Option[String],
    streams: List[MediaStream],
    tags: Map[String, String]
)
object MediaProbe:
  given Encoder[MediaProbe] = deriveEncoder
  given Decoder[MediaProbe] = deriveDecoder

final case class TrackInfo(
    id: String,
    label: String,
    kind: String,
    selected: Boolean
)
object TrackInfo:
  given Encoder[TrackInfo] = deriveEncoder
  given Decoder[TrackInfo] = deriveDecoder

final case class PlayerPluginDescriptor(
    id: String,
    name: String,
    kind: String,
    bundled: Boolean,
    available: Boolean = true
)
object PlayerPluginDescriptor:
  given Encoder[PlayerPluginDescriptor] = deriveEncoder
  given Decoder[PlayerPluginDescriptor] = deriveDecoder

final case class PlaybackSnapshot(
    active: Boolean,
    loaded: Boolean,
    currentTime: Double,
    duration: Double,
    paused: Boolean,
    muted: Boolean,
    volume: Double,
    seekable: Boolean,
    fullscreen: Boolean,
    ended: Boolean,
    buffered: Double,
    audioTracks: List[TrackInfo],
    subtitleTracks: List[TrackInfo],
    pluginId: Option[String] = None,
    itemId: Option[String] = None,
    loadRequestId: Option[Long] = None
)
object PlaybackSnapshot:
  given Encoder[PlaybackSnapshot] = deriveEncoder
  given Decoder[PlaybackSnapshot] = deriveDecoder

final case class PlayerPrepareRequest(
    item: SourceItem,
    loadRequestId: Long,
    pluginId: Option[String] = None
)
object PlayerPrepareRequest:
  given Encoder[PlayerPrepareRequest] = deriveEncoder
  given Decoder[PlayerPrepareRequest] = deriveDecoder

final case class PlayerReadyAck(
    attached: Boolean,
    visible: Boolean,
    pluginId: String,
    snapshot: PlaybackSnapshot
)
object PlayerReadyAck:
  given Encoder[PlayerReadyAck] = deriveEncoder
  given Decoder[PlayerReadyAck] = deriveDecoder

final case class PlaybackPowerState(
    playing: Boolean,
    paused: Boolean
)
object PlaybackPowerState:
  given Encoder[PlaybackPowerState] = deriveEncoder
  given Decoder[PlaybackPowerState] = deriveDecoder

final case class ShellEventEnvelope(
    `type`: String,
    items: Option[List[SourceItem]] = None,
    errors: Option[List[String]] = None,
    status: Option[TorrentStatus] = None,
    playback: Option[PlaybackSnapshot] = None,
    playbackTracksIncluded: Option[Boolean] = None,
    name: Option[String] = None,
    message: Option[String] = None
)
object ShellEventEnvelope:
  given Encoder[ShellEventEnvelope] = deriveEncoder
  given Decoder[ShellEventEnvelope] = deriveDecoder

object ShellCommands:
  val OpenFiles = "open-files"
  val OpenUrl = "open-url"
  val OpenSubtitle = "open-subtitle"
  val GoHome = "go-home"
  val TogglePlayback = "toggle-playback"
  val ToggleFullscreen = "toggle-fullscreen"

object JsonSupport:
  private val printer = Printer.noSpaces

  def toJson[A: Encoder](value: A): String =
    printer.print(Encoder[A].apply(value))

  def fromJson[A: Decoder](raw: String): Either[String, A] =
    decode[A](raw).left.map(_.getMessage)
