package sconeplayer.shell

import sconeplayer.shared.*

import scala.scalajs.js

object ElectronShellTorrentSupport:
  private def clamp01(value: Double): Double =
    value.max(0d).min(1d)

  private def defined(value: js.Any): Boolean =
    !js.isUndefined(value) && value != null

  private def optString(value: String): Option[String] =
    Option.when(defined(value.asInstanceOf[js.Any]))(value)

  private def doubleOrZero(value: Double): Double =
    if value.isNaN then 0d else value

  def torrentFiles(session: TorrentSession): js.Array[WebTorrentFile] =
    session.torrent.files

  def torrentFile(session: TorrentSession, fileIndex: Int): Option[WebTorrentFile] =
    val files = torrentFiles(session)
    Option.when(fileIndex >= 0 && fileIndex < files.length)(files(fileIndex))

  def clampTorrentTargetSeconds(targetSeconds: Double, duration: Double): Double =
    if duration > 0d then targetSeconds.max(0d).min(duration)
    else targetSeconds.max(0d)

  def clearTorrentRangeCache(session: TorrentSession): Unit =
    session.availableRangesFileIndex = -1
    session.cachedAvailableRanges = Nil
    session.lastAvailableRangesAt = 0L

  def updateSelectedTorrentFile(session: TorrentSession, fileIndex: Int, selected: Option[SourceItem]): Unit =
    session.activeFileIndex = fileIndex
    clearTorrentRangeCache(session)
    selected.foreach { item =>
      session.status = session.status.copy(currentFileName = Some(item.name), availableRanges = Nil)
    }

  def torrentCurrentFileProgress(session: TorrentSession, currentFile: Option[WebTorrentFile]): Double =
    currentFile.fold(0d) { file =>
      val length = file.length
      if length > 0 then doubleOrZero(file.downloaded) / length
      else doubleOrZero(session.torrent.progress)
    }

  def shouldRefreshTorrentStatus(
      session: TorrentSession,
      phase: String,
      message: String,
      minimumEmitGapMillis: Long
  ): Boolean =
    session.status.phase != phase ||
      session.status.message != message ||
      minimumEmitGapMillis <= 0L ||
      System.currentTimeMillis() - session.lastStatusEmitAt >= minimumEmitGapMillis

  def prioritizeTorrentSeek(
      session: TorrentSession,
      fileIndex: Int,
      targetSeconds: Double,
      duration: Double
  ): Unit =
    torrentFile(session, fileIndex).foreach { file =>
      val startPiece = file.startPiece
      val endPiece = file.endPiece

      if endPiece >= startPiece then
        session.activeFileIndex = fileIndex
        val pieceSpan = (endPiece - startPiece + 1).max(1)
        val ratio = clamp01(targetSeconds / duration)
        val targetPiece = startPiece + math.min(pieceSpan - 1, math.floor(ratio * pieceSpan).toInt)
        val criticalStart = math.max(startPiece, targetPiece - 6)
        val criticalEnd = math.min(endPiece, targetPiece + 24)

        file.select(80)
        session.torrent.critical(criticalStart, criticalEnd)
    }

  def prioritizeTorrentFile(session: TorrentSession, fileIndex: Int): Unit =
    val files = torrentFiles(session)
    files.zipWithIndex.foreach { case (file, index) =>
      if index != fileIndex then file.deselect()
    }

    torrentFile(session, fileIndex).foreach { file =>
      file.select(50)
    }

  def torrentBitfieldHas(bitfield: WebTorrentBitfield, pieceIndex: Int): Boolean =
    bitfield.get(pieceIndex)

  def torrentPieceLength(torrent: WebTorrentTorrent, pieceIndex: Int): Double =
    val defaultPieceLength = doubleOrZero(torrent.pieceLength)
    val lastPieceLength =
      if torrent.lastPieceLength.isNaN then defaultPieceLength else torrent.lastPieceLength
    val pieceCount =
      if defined(torrent.pieces.asInstanceOf[js.Any]) then torrent.pieces.length else 0
    if pieceIndex == pieceCount - 1 then lastPieceLength else defaultPieceLength

  def mergeProgressSpan(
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

  def finalizeProgressSpans(
      current: Option[(Double, Double)],
      acc: List[ProgressSpan]
  ): List[ProgressSpan] =
    current match
      case Some((start, end)) => (ProgressSpan(start, end) :: acc).reverse
      case None => acc.reverse

  def updateTorrentStatus(
      session: TorrentSession,
      phase: String,
      message: String,
      currentFile: Option[WebTorrentFile],
      currentFileProgress: Double,
      availableRanges: List[ProgressSpan]
  ): Unit =
    session.status = TorrentStatus(
      phase = phase,
      message = message,
      sessionId = session.sessionId,
      name = optString(session.torrent.name),
      currentFileName = currentFile.map(_.name),
      progress = doubleOrZero(session.torrent.progress),
      currentFileProgress = currentFileProgress,
      availableRanges = availableRanges,
      downloadSpeed = doubleOrZero(session.torrent.downloadSpeed),
      uploadSpeed = doubleOrZero(session.torrent.uploadSpeed),
      peers = session.torrent.numPeers,
      infoHash = optString(session.torrent.infoHash)
    )

  def shouldForceTorrentStatusEmit(previousStatus: TorrentStatus, nextStatus: TorrentStatus): Boolean =
    previousStatus.phase != nextStatus.phase ||
      previousStatus.message != nextStatus.message ||
      previousStatus.currentFileName != nextStatus.currentFileName
