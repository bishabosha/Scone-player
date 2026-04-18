package metalsmediaplayer.shell

import cats.effect.IO
import metalsmediaplayer.shared.*

private[shell] final class ElectronShellRuntimeSupportBridge(state: ElectronShellState)
    extends ElectronShellTorrentRuntime.Support,
      ElectronShellMediaRuntime.Support,
      ElectronShellPlayerRuntime.Support,
      BackendPlayerPlugin.Support,
      ElectronShellSourceRuntime.Support,
      ElectronShellLifecycleRuntime.Support:
  export ElectronShellSupport.*
  export ElectronShellPlaybackSupport.{emptyPlaybackSnapshot}
  export ElectronShellTorrentSupport.{
    clampTorrentTargetSeconds,
    clearTorrentRangeCache,
    finalizeProgressSpans,
    mergeProgressSpan,
    shouldForceTorrentStatusEmit,
    shouldRefreshTorrentStatus,
    torrentBitfieldHas,
    torrentCurrentFileProgress,
    torrentFile,
    torrentFiles,
    torrentPieceLength,
    updateSelectedTorrentFile,
    updateTorrentStatus
  }
  export ElectronShellHttpSupport.{encodeLocalMediaPath, parseRangeHeader, sanitizeRelativePath, writeCorsHeaders}

  def decodeLocalMediaPath(pathname: String): Option[String] =
    ElectronShellHttpSupport.decodeLocalMediaPath(pathname, state.localMediaToken)

  def decodeCompatibilityRequest(pathname: String): Option[Either[String, (CompatibilitySession, String)]] =
    ElectronShellHttpSupport.decodeCompatibilityRequest(pathname, state.compatibilitySessions)

  def prioritizeTorrentSeek(
      session: TorrentSession,
      fileIndex: Int,
      targetSeconds: Double,
      duration: Double
  ): IO[Unit] =
    if duration <= 0d then IO.unit
    else IO(ElectronShellTorrentSupport.prioritizeTorrentSeek(session, fileIndex, targetSeconds, duration))

  def prioritizeTorrentFile(session: TorrentSession, fileIndex: Int): IO[Unit] =
    IO(ElectronShellTorrentSupport.prioritizeTorrentFile(session, fileIndex))

  def decodePlaybackSnapshotJson(raw: String): IO[PlaybackSnapshot] =
    decodeIO[PlaybackSnapshot](raw)

  def decodePlayerPrepareRequest(raw: String): IO[PlayerPrepareRequest] =
    decodeIO[PlayerPrepareRequest](raw)

  def decodeSubtitleCandidate(raw: String): IO[SubtitleCandidate] =
    decodeIO[SubtitleCandidate](raw)

  def decodeSourceItem(raw: String): IO[SourceItem] =
    decodeIO[SourceItem](raw)

  def decodePlaybackPowerState(raw: String): IO[PlaybackPowerState] =
    decodeIO[PlaybackPowerState](raw)
