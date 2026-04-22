package sconeplayer.shell

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import sconeplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.timers.setTimeout

object ElectronShellTorrentRuntime:
  trait Support:
    val videoExtensions: Set[String]
    val subtitleExtensions: Set[String]
    val bonusHints: List[String]
    val httpModule: NodeHttpFacade

    def basename(value: String): String
    def lowerExt(value: String): String
    def optString(dynamic: js.Dynamic, field: String): Option[String]
    def optDouble(dynamic: js.Dynamic, field: String): Option[Double]
    def optInt(dynamic: js.Dynamic, field: String): Option[Int]
    def optDynamic(dynamic: js.Dynamic, field: String): Option[js.Dynamic]
    def clamp01(value: Double): Double
    def defaultTorrentStatus(sessionId: String): TorrentStatus
    def newUrl(value: String, base: Option[String] = None): js.Dynamic
    def torrentFiles(session: TorrentSession): js.Array[js.Dynamic]
    def torrentFile(session: TorrentSession, fileIndex: Int): Option[js.Dynamic]
    def prioritizeTorrentFile(session: TorrentSession, fileIndex: Int): IO[Unit]
    def torrentBitfieldHas(bitfield: js.Dynamic, pieceIndex: Int): Boolean
    def torrentPieceLength(torrent: js.Dynamic, pieceIndex: Int): Double
    def mergeProgressSpan(
        current: Option[(Double, Double)],
        next: (Double, Double),
        acc: List[ProgressSpan]
    ): (Option[(Double, Double)], List[ProgressSpan])
    def finalizeProgressSpans(
        current: Option[(Double, Double)],
        acc: List[ProgressSpan]
    ): List[ProgressSpan]
    def updateSelectedTorrentFile(session: TorrentSession, fileIndex: Int, selected: Option[SourceItem]): Unit
    def shouldRefreshTorrentStatus(
        session: TorrentSession,
        phase: String,
        message: String,
        minimumEmitGapMillis: Long
    ): Boolean
    def torrentCurrentFileProgress(session: TorrentSession, currentFile: Option[js.Dynamic]): Double
    def updateTorrentStatus(
        session: TorrentSession,
        phase: String,
        message: String,
        currentFile: Option[js.Dynamic],
        currentFileProgress: Double,
        availableRanges: List[ProgressSpan]
    ): Unit
    def shouldForceTorrentStatusEmit(previousStatus: TorrentStatus, nextStatus: TorrentStatus): Boolean
    def writeCorsHeaders(response: NodeHttpServerResponse): Unit

  trait Context:
    val support: Support
    val sessions: Ref[IO, Map[String, TorrentSession]]
    val torrentClient: WebTorrent

    def enqueueCallback(effect: IO[Unit]): Unit
    def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit]
    def serveRangedContent(
        request: NodeHttpIncomingMessage,
        response: NodeHttpServerResponse,
        name: String,
        length: Long
    )(streamFactory: (Long, Long) => NodeReadableStream): Unit

    import support.*

    private def dispatchTorrentLaunchResponse(response: ResolveResponse): IO[Unit] =
      sendRendererEvent(
        ShellEventEnvelope(
          `type` = "launch-items",
          items = Some(response.items),
          errors = Some(response.errors)
        )
      )

    private val torrentFileScanBatchSize = 160
    private val torrentItemBuildBatchSize = 96
    private val torrentRangeBatchSize = 96

    private def registerTorrentSession(input: String): IO[Unit] =
      IO {
        val sessionId = RandomUUID()
        val torrent = torrentClient.add(input)
        val session = TorrentSession(
          sessionId = sessionId,
          torrent = torrent,
          server = None,
          baseUrl = None,
          activeFileIndex = -1,
          playableItems = Nil,
          status = defaultTorrentStatus(sessionId),
          lastStatusEmitAt = 0L,
          cachedAvailableRanges = Nil,
          lastAvailableRangesAt = 0L,
          availableRangesFileIndex = -1,
          pendingStatusRefresh = None,
          statusRefreshWorkerScheduled = false
        )

        (session, torrent)
      }.flatMap { case (session, torrent) =>
        sessions.update(_ + (session.sessionId -> session)) *>
          emitTorrentStatus(session) *>
          IO {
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
                  enqueueCallback(
                    refreshTorrentStatus(session, "error", message) *>
                      dispatchTorrentLaunchResponse(ResolveResponse(Nil, List(message)))
                  )
                )
                .asInstanceOf[js.Function1[js.Dynamic, Unit]]
            )
            torrent.on(
              "ready",
              js.Any
                .fromFunction0(() =>
                  enqueueCallback(
                    buildTorrentItems(session).attempt.flatMap {
                      case Left(error) =>
                        dispatchTorrentLaunchResponse(
                          ResolveResponse(Nil, List(Option(error.getMessage).filter(_.nonEmpty).getOrElse("Torrent failed to open.")))
                        )
                      case Right(response) =>
                        dispatchTorrentLaunchResponse(response)
                    }
                  )
                )
                .asInstanceOf[js.Function0[Unit]]
            )
          }
      }

    def openTorrent(input: String): IO[ResolveResponse] =
      sendRendererEvent(
        ShellEventEnvelope(
          `type` = "notice",
          name = Some("Opening Torrent"),
          message = Some("Preparing torrent metadata in the background.")
        )
      ) *>
        IO {
          setTimeout(0) {
            enqueueCallback(
              IO.cede *>
                registerTorrentSession(input).handleErrorWith { error =>
                  dispatchTorrentLaunchResponse(
                    ResolveResponse(
                      Nil,
                      List(Option(error.getMessage).filter(_.nonEmpty).getOrElse("Torrent failed to open."))
                    )
                  )
                }
            )
          }
          ResolveResponse(Nil, Nil)
        }

    private def scanTorrentFiles(
        files: js.Array[js.Dynamic]
    ): IO[(List[(js.Dynamic, Int)], List[(js.Dynamic, Int)], Option[Int])] =
      final case class ScanState(
          nextIndex: Int,
          playableAcc: List[(js.Dynamic, Int)],
          subtitleAcc: List[(js.Dynamic, Int)],
          bestPlayable: Option[(Int, Double)]
      )

      cats.Monad[IO]
        .iterateUntilM(ScanState(0, Nil, Nil, None)) { state =>
          if state.nextIndex >= files.length then IO.pure(state)
          else
            IO {
              val batchEnd = math.min(files.length, state.nextIndex + torrentFileScanBatchSize)
              var index = state.nextIndex
              var batchPlayableAcc = state.playableAcc
              var batchSubtitleAcc = state.subtitleAcc
              var batchBestPlayable = state.bestPlayable

              while index < batchEnd do
                val file = files(index)
                val ext = lowerExt(file.selectDynamic("name").toString)

                if videoExtensions.contains(ext) then
                  batchPlayableAcc = (file, index) :: batchPlayableAcc
                  val score = torrentFileScore(file)
                  if batchBestPlayable.forall { case (_, bestScore) => score > bestScore } then
                    batchBestPlayable = Some((index, score))
                else if subtitleExtensions.contains(ext) then
                  batchSubtitleAcc = (file, index) :: batchSubtitleAcc

                index += 1

              ScanState(batchEnd, batchPlayableAcc, batchSubtitleAcc, batchBestPlayable)
            }.flatMap { nextState =>
              if nextState.nextIndex >= files.length then IO.pure(nextState)
              else IO.cede.as(nextState)
            }
        }(_.nextIndex >= files.length)
        .map { finalState =>
          (
            finalState.playableAcc.reverse,
            finalState.subtitleAcc.reverse,
            finalState.bestPlayable.map(_._1)
          )
        }

    private def buildTorrentSubtitleCandidates(
        session: TorrentSession,
        baseUrl: String,
        subtitleEntries: List[(js.Dynamic, Int)]
    ): IO[List[SubtitleCandidate]] =
      final case class BuildState(
          remaining: List[(js.Dynamic, Int)],
          acc: List[SubtitleCandidate]
      )

      cats.Monad[IO]
        .iterateUntilM(BuildState(subtitleEntries, Nil)) { state =>
          state.remaining match
            case Nil => IO.pure(state)
            case remaining =>
              val (batch, rest) = remaining.splitAt(torrentItemBuildBatchSize)
              val nextAcc = batch.foldLeft(state.acc) { case (candidates, (subtitleFile, subtitleIndex)) =>
                SubtitleCandidate(
                  id = s"${session.sessionId}:subtitle:$subtitleIndex",
                  name = basename(subtitleFile.selectDynamic("name").toString),
                  sourceUrl = s"$baseUrl/file/$subtitleIndex",
                  kind = "torrent-sidecar",
                  language = None
                ) :: candidates
              }
              val nextState = BuildState(rest, nextAcc)

              if rest.isEmpty then IO.pure(nextState)
              else IO.cede.as(nextState)
        }(_.remaining.isEmpty)
        .map(_.acc.reverse)

    def buildTorrentItems(session: TorrentSession): IO[ResolveResponse] =
      createTorrentServer(session).flatMap { baseUrl =>
        scanTorrentFiles(torrentFiles(session)).flatMap { case (playableEntries, subtitleEntries, maybeDefaultFileIndex) =>
          if playableEntries.isEmpty then
            IO.pure(ResolveResponse(Nil, List("No playable video files were found in this torrent.")))
          else
            val defaultFileIndex = maybeDefaultFileIndex.getOrElse(playableEntries.head._2)
            val orderedPlayableEntries =
              playableEntries.filter(_._2 == defaultFileIndex) ++ playableEntries.filterNot(_._2 == defaultFileIndex)

            def buildPlayableItems(
                remaining: List[(js.Dynamic, Int)],
                subtitleCandidates: List[SubtitleCandidate]
            ): IO[List[SourceItem]] =
              final case class BuildState(
                  remaining: List[(js.Dynamic, Int)],
                  acc: List[SourceItem]
              )

              cats.Monad[IO]
                .iterateUntilM(BuildState(remaining, Nil)) { state =>
                  state.remaining match
                    case Nil => IO.pure(state)
                    case remaining =>
                      val (batch, rest) = remaining.splitAt(torrentItemBuildBatchSize)
                      val nextAcc = batch.foldLeft(state.acc) { case (items, (file, fileIndex)) =>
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
                          subtitleCandidates = subtitleCandidates,
                          requestHeaders = Map.empty,
                          isHls = false
                        ) :: items
                      }
                      val nextState = BuildState(rest, nextAcc)

                      if rest.isEmpty then IO.pure(nextState)
                      else IO.cede.as(nextState)
                }(_.remaining.isEmpty)
                .map(_.acc.reverse)

            IO {
              session.activeFileIndex = defaultFileIndex
              session.baseUrl = Some(baseUrl)
            } *>
              buildTorrentSubtitleCandidates(session, baseUrl, subtitleEntries).flatMap { subtitleCandidates =>
                buildPlayableItems(orderedPlayableEntries, subtitleCandidates).flatMap { playableItems =>
                  IO(session.playableItems = playableItems) *>
                    prioritizeTorrentFile(session, defaultFileIndex) *>
                    refreshTorrentStatus(session, "ready", s"Ready to play ${optString(session.torrent, "name").getOrElse("torrent")}.")
                      .as(ResolveResponse(playableItems, Nil))
                }
              }
        }
      }

    def torrentAvailableRanges(session: TorrentSession): IO[List[ProgressSpan]] =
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
                  val batchSize = torrentRangeBatchSize

                  final case class RangeState(
                      nextPieceIndex: Int,
                      currentRange: Option[(Double, Double)],
                      acc: List[ProgressSpan]
                  )

                  cats.Monad[IO]
                    .iterateUntilM(RangeState(startPiece, None, Nil)) { state =>
                      if state.nextPieceIndex > endPiece then IO.pure(state)
                      else
                        IO {
                          val batchEnd = math.min(endPiece, state.nextPieceIndex + batchSize - 1)
                          var openRange = state.currentRange
                          var ranges = state.acc
                          var pieceIndex = state.nextPieceIndex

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

                          RangeState(batchEnd + 1, openRange, ranges)
                        }.flatMap { nextState =>
                          if nextState.nextPieceIndex > endPiece then IO.pure(nextState)
                          else IO.cede.as(nextState)
                        }
                    }(_.nextPieceIndex > endPiece)
                    .map(state => finalizeProgressSpans(state.currentRange, state.acc))
                    .flatTap { ranges =>
                    IO {
                      session.cachedAvailableRanges = ranges
                      session.lastAvailableRangesAt = System.currentTimeMillis()
                      session.availableRangesFileIndex = session.activeFileIndex
                    }
                  }

    def torrentFileScore(file: js.Dynamic): Double =
      val name = file.selectDynamic("name").toString.toLowerCase
      val length = optDouble(file, "length").getOrElse(0d)
      val bonusPenalty = if bonusHints.exists(name.contains) then 350_000_000d else 0d
      val extensionBonus = if videoExtensions.contains(lowerExt(name)) then 800_000_000d else 0d
      extensionBonus + length - bonusPenalty

    def createTorrentServer(session: TorrentSession): IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: NodeHttpIncomingMessage, response: NodeHttpServerResponse) =>
              serveTorrentRequest(session, request, response)
            )
            .asInstanceOf[js.Function2[NodeHttpIncomingMessage, NodeHttpServerResponse, Unit]]
        )

        server.once(
          "error",
          js.Any
            .fromFunction1((error: js.Any) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        server.listen(
          0,
          "127.0.0.1",
          js.Any
            .fromFunction0(() =>
              val address = server.address()
              session.server = Some(server)
              callback(Right(s"http://127.0.0.1:${address.port}/session/${session.sessionId}"))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    def serveTorrentRequest(session: TorrentSession, request: NodeHttpIncomingMessage, response: NodeHttpServerResponse): Unit =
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
                  file.createReadStream(new NodeReadStreamOptions(start, end)).asInstanceOf[NodeReadableStream]
                }

    def refreshTorrentStatus(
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

    def emitTorrentStatus(
        session: TorrentSession,
        force: Boolean = false,
        minimumEmitGapMillis: Long = 0L
    ): IO[Unit] =
      val now = System.currentTimeMillis()
      if force || minimumEmitGapMillis <= 0L || now - session.lastStatusEmitAt >= minimumEmitGapMillis then
        IO(session.lastStatusEmitAt = now) *>
          sendRendererEvent(ShellEventEnvelope(`type` = "torrent-status", status = Some(session.status)))
      else IO.unit

    def enqueueTorrentStatusRefresh(
        session: TorrentSession,
        phase: String,
        message: String,
        minimumEmitGapMillis: Long = 0L
    ): Unit =
      session.pendingStatusRefresh = Some((phase, message, minimumEmitGapMillis))
      if !session.statusRefreshWorkerScheduled then
        session.statusRefreshWorkerScheduled = true
        enqueueCallback(processTorrentStatusRefresh(session))

    private def drainOneTorrentStatusRefresh(session: TorrentSession): IO[Unit] =
      IO(session.pendingStatusRefresh).flatMap {
        case None =>
          IO.unit
        case Some((phase, message, minimumEmitGapMillis)) =>
          IO(session.pendingStatusRefresh = None) *>
            refreshTorrentStatus(session, phase, message, minimumEmitGapMillis).attempt.void *>
            IO.cede
      }

    private def torrentStatusRefreshQueueDrained(session: TorrentSession): IO[Boolean] =
      IO {
        val drained = session.pendingStatusRefresh.isEmpty
        if drained then session.statusRefreshWorkerScheduled = false
        drained && session.pendingStatusRefresh.isEmpty
      }

    def processTorrentStatusRefresh(session: TorrentSession): IO[Unit] =
      drainOneTorrentStatusRefresh(session).untilM_(torrentStatusRefreshQueueDrained(session))

    def selectTorrentFile(sessionId: String, fileIndex: Int): IO[Option[SourceItem]] =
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

    def destroyTorrentSession(sessionId: String): IO[Unit] =
      sessions.modify { current =>
        val next = current - sessionId
        (next, current.get(sessionId))
      }.flatMap {
        case None => IO.unit
        case Some(session) =>
          closeServer(session.server) *> destroyTorrent(session.torrent)
      }

    def destroyAllTorrents: IO[Unit] =
      sessions.get.flatMap(_.keys.toList.traverse_(destroyTorrentSession)) *>
        IO.async_[Unit] { callback =>
          torrentClient.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
        }

    def closeServerNoWait(server: Option[NodeHttpServer]): IO[Unit] =
      IO {
        server.foreach { value =>
          try value.close(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
          catch case _: Throwable => ()
        }
      }

    def destroyTorrentNoWait(torrent: js.Dynamic): IO[Unit] =
      IO {
        if !js.isUndefined(torrent) && torrent != null then
          try torrent.destroy(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
          catch case _: Throwable => ()
      }

    def destroyAllTorrentsFast: IO[Unit] =
      sessions.modify(current => (Map.empty, current.values.toList)).flatMap { activeSessions =>
        activeSessions.traverse_(session => closeServerNoWait(session.server) *> destroyTorrentNoWait(session.torrent)) *>
          IO {
            try torrentClient.destroy(js.Any.fromFunction0(() => ()).asInstanceOf[js.Function0[Unit]])
            catch case _: Throwable => ()
          }
      }

    def closeServer(server: Option[NodeHttpServer]): IO[Unit] =
      server match
        case None => IO.unit
        case Some(value) =>
          IO.async_[Unit] { callback =>
            value.close(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
          }

    def destroyTorrent(torrent: js.Dynamic): IO[Unit] =
      IO.async_[Unit] { callback =>
        if js.isUndefined(torrent) || torrent == null then callback(Right(()))
        else torrent.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
      }
