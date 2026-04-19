package metalsmediaplayer

import metalsmediaplayer.shared.*

object MediaPlayerDomIds:
  val playerVideoId = "player-video"
  val playerShellId = "player-shell"
  val urlModalInputId = "url-modal-input"

object MediaPlayerSupport:
  def formatTime(seconds: Double): String =
    val total = math.max(0L, seconds.toLong)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    if hours > 0 then f"$hours%d:${minutes}%02d:${secs}%02d" else f"$minutes%d:${secs}%02d"

  def formatRate(bytesPerSecond: Double): String =
    if bytesPerSecond <= 0 then "0 B/s"
    else if bytesPerSecond >= 1024 * 1024 then f"${bytesPerSecond / (1024 * 1024)}%.1f MB/s"
    else if bytesPerSecond >= 1024 then f"${bytesPerSecond / 1024}%.1f KB/s"
    else f"$bytesPerSecond%.0f B/s"

  def formatPercent(value: Double): String =
    f"${clampProgress(value) * 100d}%.0f%%"

  def clampProgress(value: Double): Double =
    value.max(0d).min(1d)

  def displayedCurrentTime(state: AppState): Double =
    state.pendingSeek.map(_.targetSeconds).getOrElse(state.playback.currentTime)

  def effectiveDuration(state: AppState): Double =
    if state.playback.duration > 0d then state.playback.duration
    else activeItem(state).flatMap(item => state.probes.get(item.id).map(_.duration)).filter(_ > 0d).getOrElse(0d)

  def timelinePlayedProgress(state: AppState): Double =
    val duration = effectiveDuration(state)
    if duration <= 0 then 0d
    else clampProgress(displayedCurrentTime(state) / duration)

  def activeItem(state: AppState): Option[SourceItem] =
    state.activeId.flatMap(id => state.playlist.find(_.id == id))

  def currentTorrentStatus(state: AppState): Option[TorrentStatus] =
    activeItem(state).flatMap(_.streamSessionId).flatMap(state.torrentStatuses.get)

  def playerMetadataText(state: AppState): String =
    currentTorrentStatus(state)
      .map { status =>
        val peers = s"${status.peers} peer${if status.peers == 1 then "" else "s"}"
        s"${status.phase} • $peers"
      }
      .orElse(activeItem(state).map { item =>
        state.probes
          .get(item.id)
          .flatMap(_.formatName)
          .map(format => s"${item.sourceType} • $format")
          .getOrElse(item.sourceType)
      })
      .getOrElse("Ready")

  def torrentReadyProgress(status: TorrentStatus): Double =
    clampProgress(
      status.availableRanges.map(_.end).maxOption
        .orElse(Option.when(status.currentFileProgress > 0d)(status.currentFileProgress))
        .getOrElse(status.progress)
    )

  def torrentAheadProgress(state: AppState, status: TorrentStatus): Double =
    clampProgress(torrentReadyProgress(status) - timelinePlayedProgress(state))

  def torrentHealthLabel(state: AppState, status: TorrentStatus): String =
    val ahead = torrentAheadProgress(state, status)
    if status.phase == "complete" then "Ready"
    else if status.peers <= 0 && ahead < 0.02d then "Waiting"
    else if ahead >= 0.20d then "Healthy"
    else if ahead >= 0.08d then "Streaming"
    else if ahead >= 0.02d then "Tight"
    else "Catching Up"

  def torrentHealthClass(state: AppState, status: TorrentStatus): String =
    val ahead = torrentAheadProgress(state, status)
    if status.phase == "complete" || ahead >= 0.20d then "is-good"
    else if ahead >= 0.05d then "is-warn"
    else "is-alert"

  def timelineDownloadRanges(state: AppState): List[ProgressSpan] =
    currentTorrentStatus(state)
      .map(_.availableRanges.filter(range => range.end > range.start))
      .getOrElse {
        if state.playback.buffered > 0 then List(ProgressSpan(0d, clampProgress(state.playback.buffered)))
        else Nil
      }
