package metalsmediaplayer.shell

import metalsmediaplayer.shared.*

import scala.scalajs.js

object ElectronShellTorrentSupport:
  import ElectronShellSupport.{clamp01, optDouble, optInt, optString}

  def torrentFiles(session: TorrentSession): js.Array[js.Dynamic] =
    session.torrent.selectDynamic("files").asInstanceOf[js.Array[js.Dynamic]]

  def torrentFile(session: TorrentSession, fileIndex: Int): Option[js.Dynamic] =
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

  def torrentCurrentFileProgress(session: TorrentSession, currentFile: Option[js.Dynamic]): Double =
    currentFile.fold(0d) { file =>
      val downloaded = optDouble(file, "downloaded").getOrElse(0d)
      val length = optDouble(file, "length").getOrElse(0d)
      if length > 0 then downloaded / length else optDouble(session.torrent, "progress").getOrElse(0d)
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

  def prioritizeTorrentFile(session: TorrentSession, fileIndex: Int): Unit =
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

  def torrentBitfieldHas(bitfield: js.Dynamic, pieceIndex: Int): Boolean =
    val get = bitfield.selectDynamic("get")
    !js.isUndefined(get) && get != null && get.call(bitfield, pieceIndex).asInstanceOf[Boolean]

  def torrentPieceLength(torrent: js.Dynamic, pieceIndex: Int): Double =
    val defaultPieceLength = optDouble(torrent, "pieceLength").getOrElse(0d)
    val lastPieceLength = optDouble(torrent, "lastPieceLength").getOrElse(defaultPieceLength)
    val pieceCount = torrent.selectDynamic("pieces").asInstanceOf[js.Array[js.Dynamic]].length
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

  def shouldForceTorrentStatusEmit(previousStatus: TorrentStatus, nextStatus: TorrentStatus): Boolean =
    previousStatus.phase != nextStatus.phase ||
      previousStatus.message != nextStatus.message ||
      previousStatus.currentFileName != nextStatus.currentFileName
