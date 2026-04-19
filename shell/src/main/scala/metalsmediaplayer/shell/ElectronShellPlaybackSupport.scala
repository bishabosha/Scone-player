package metalsmediaplayer.shell

import metalsmediaplayer.shared.*

object ElectronShellPlaybackSupport:
  private def selectTrack(tracks: List[TrackInfo], trackId: String): List[TrackInfo] =
    if tracks.exists(_.id == trackId) then
      tracks.map(track => track.copy(selected = track.id == trackId))
    else tracks

  def emptyPlaybackSnapshot: PlaybackSnapshot =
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

  def overrideSelectedAudioTrack(snapshot: PlaybackSnapshot, trackId: String): PlaybackSnapshot =
    snapshot.copy(audioTracks = selectTrack(snapshot.audioTracks, trackId))

  def overrideSelectedSubtitleTrack(snapshot: PlaybackSnapshot, trackId: String): PlaybackSnapshot =
    snapshot.copy(subtitleTracks = selectTrack(snapshot.subtitleTracks, trackId))

  def normalizeHeaders(headers: Map[String, String]): Map[String, String] =
    headers.iterator.map { case (name, value) => name.toLowerCase -> value }.toMap

  def sourceTarget(item: SourceItem): (String, String) =
    item.path.filter(_.nonEmpty) match
      case Some(path) => "path" -> path
      case None =>
        val target =
          Option(item.playbackUrl)
            .filter(_.nonEmpty)
            .orElse(item.uri.filter(_.nonEmpty))
            .getOrElse(throw new RuntimeException("No playable target was provided for the native player."))
        "url" -> target

  def mediaOptions(item: SourceItem): List[String] =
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

  def subtitleUris(item: SourceItem): List[String] =
    item.subtitleCandidates.iterator
      .flatMap(candidate => Option(candidate.sourceUrl).filter(_.nonEmpty))
      .toList
      .distinct

  def parseTrackId(trackId: String, prefix: String): Option[Int] =
    trackId.stripPrefix(prefix).toIntOption
