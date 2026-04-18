package metalsmediaplayer

import metalsmediaplayer.shared.*

enum Screen:
  case Home, Player

final case class Notice(
    title: String,
    message: String
)

final case class MenuSnapshot(
    audioTracks: List[TrackInfo],
    subtitleTracks: List[TrackInfo],
    subtitleCandidates: List[SubtitleCandidate]
)

final case class PendingSeek(
    targetSeconds: Double,
    originSeconds: Double,
    issuedAtMillis: Long
)

object MenuSnapshot:
  val empty: MenuSnapshot =
    MenuSnapshot(
      audioTracks = Nil,
      subtitleTracks = AppState.emptyPlayback.subtitleTracks,
      subtitleCandidates = Nil
    )

final case class AppState(
    screen: Screen,
    playlist: Vector[SourceItem],
    activeId: Option[String],
    playback: PlaybackSnapshot,
    playbackProblem: Option[String],
    torrentStatuses: Map[String, TorrentStatus],
    urlModalOpen: Boolean,
    urlDraft: String,
    notice: Option[Notice],
    chromeVisible: Boolean,
    lastInteractionAt: Long,
    menuOpen: Option[String],
    dropActive: Boolean,
    pendingSeek: Option[PendingSeek],
    probes: Map[String, MediaProbe],
    debugUiEnabled: Boolean,
    debugLog: Vector[String]
)

object AppState:
  val emptyPlayback: PlaybackSnapshot =
    PlaybackSnapshot(
      active = false,
      loaded = false,
      currentTime = 0,
      duration = 0,
      paused = true,
      muted = false,
      volume = 1,
      seekable = false,
      fullscreen = false,
      ended = false,
      buffered = 0,
      audioTracks = Nil,
      subtitleTracks = List(TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = true))
    )

  val initial: AppState =
    AppState(
      screen = Screen.Home,
      playlist = Vector.empty,
      activeId = None,
      playback = emptyPlayback,
      playbackProblem = None,
      torrentStatuses = Map.empty,
      urlModalOpen = false,
      urlDraft = "",
      notice = None,
      chromeVisible = true,
      lastInteractionAt = System.currentTimeMillis(),
      menuOpen = None,
      dropActive = false,
      pendingSeek = None,
      probes = Map.empty,
      debugUiEnabled = false,
      debugLog = Vector.empty
    )
