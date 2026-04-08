package metalsmediaplayer

import calico.*
import calico.html.io.{*, given}
import calico.syntax.*
import cats.kernel.Eq
import cats.effect.{FiberIO, IO, Ref, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import fs2.concurrent.SignallingRef
import fs2.dom.HtmlElement
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.concurrent.duration.{DurationInt, DurationLong}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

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

object MediaPlayerApp extends IOWebApp:
  private val playerVideoId = "player-video"
  private val playerShellId = "player-shell"

  private final class Controller(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      noticeDismissRef: Ref[IO, Option[FiberIO[Unit]]],
      chromeHideRef: Ref[IO, Option[FiberIO[Unit]]],
      powerStateRef: Ref[IO, Option[PlaybackPowerState]],
      loadRequestRef: Ref[IO, Long],
      dispatcher: Dispatcher[IO]
  ):
    private val interactionThrottleMillis = 120L
    private val transientNoticeDuration = 3.seconds
    private val chromeAutoHideDelayMillis = 2600L
    private val playbackPollWhilePlaying = 200.millis
    private val playbackPollWhileLoaded = 350.millis
    private val playbackPollWhileIdle = 1.second
    private val pendingSeekToleranceSeconds = 1.0d
    private val pendingSeekTimeoutMillis = 2000L
    private val smoothForwardIgnoreSeconds = 0.30d
    private val smoothForwardBlendLimitSeconds = 1.20d
    private val smoothForwardBlendRatio = 0.35d
    private val smoothBackwardIgnoreSeconds = 0.45d
    private val smoothBackwardBlendLimitSeconds = 1.50d
    private val smoothBackwardBlendRatio = 0.15d

    private def errorText(error: Throwable): String =
      Option(error.getMessage).filter(_.nonEmpty).getOrElse(error.toString)

    private def nowMillis: IO[Long] = IO.realTime.map(_.toMillis)

    private def logDebug(message: String): IO[Unit] =
      IO {
        val stamp = new js.Date().toISOString().substring(11, 23)
        s"$stamp $message"
      }.flatMap { entry =>
        state.get.flatMap { current =>
          val updateDebugConsole =
            if current.debugUiEnabled then
              state.update(current => current.copy(debugLog = (current.debugLog :+ entry).takeRight(12)))
            else IO.unit

          updateDebugConsole *>
            ShellBridge.appendDebugLog(entry).handleErrorWith { error =>
              IO(js.Dynamic.global.console.error("[metals-media-player] debug log append failed", error.asInstanceOf[js.Any]))
            }
        }
      }

    private def reportAsyncError(label: String, error: Throwable): IO[Unit] =
      IO(js.Dynamic.global.console.error(s"[metals-media-player] $label failed: ${errorText(error)}", error.asInstanceOf[js.Any]))
        .handleErrorWith(_ => IO.unit) *>
        logDebug(s"$label failed: ${errorText(error)}").handleErrorWith(_ => IO.unit)

    private def fireAndReport(label: String)(effect: IO[Unit]): Unit =
      dispatcher.unsafeRunAndForget(effect.handleErrorWith(reportAsyncError(label, _)))

    def signal = state

    private def cancelNoticeDismiss: IO[Unit] =
      noticeDismissRef.getAndSet(None).flatMap(_.traverse_(_.cancel))

    private def cancelChromeHide: IO[Unit] =
      chromeHideRef.getAndSet(None).flatMap(_.traverse_(_.cancel))

    private def nextLoadRequestId: IO[Long] =
      loadRequestRef.modify(current => {
        val next = current + 1L
        (next, next)
      })

    private def scheduleNoticeDismiss(
        notice: Notice,
        delay: scala.concurrent.duration.FiniteDuration
    ): IO[Unit] =
      (IO.sleep(delay) *> state.update { current =>
        if current.notice.contains(notice) then current.copy(notice = None) else current
      }).handleErrorWith(reportAsyncError("notice dismiss", _)).start.flatMap(fiber => noticeDismissRef.set(Some(fiber)))

    private def showNotice(notice: Notice, autoDismissAfter: Option[scala.concurrent.duration.FiniteDuration] = Some(transientNoticeDuration)): IO[Unit] =
      cancelNoticeDismiss *>
        state.update(_.copy(notice = Some(notice), chromeVisible = true)) *>
        autoDismissAfter.traverse_(delay => scheduleNoticeDismiss(notice, delay))

    private def chromeAutoHideEligible(current: AppState): Boolean =
      current.screen == Screen.Player &&
        current.playback.active &&
        current.playback.loaded &&
        !current.playback.paused &&
        !current.playback.ended &&
        current.menuOpen.isEmpty &&
        !current.urlModalOpen

    private def syncChromeAutoHide: IO[Unit] =
      nowMillis.flatMap { now =>
        state.get.flatMap { current =>
          if !chromeAutoHideEligible(current) then
            cancelChromeHide *>
              (if current.chromeVisible || current.screen == Screen.Home then IO.unit
               else state.update(_.copy(chromeVisible = true)))
          else
            val delayMillis = (current.lastInteractionAt + chromeAutoHideDelayMillis - now).max(0L)
            cancelChromeHide *>
              (IO.sleep(delayMillis.millis) *>
                state.update { latest =>
                  if chromeAutoHideEligible(latest) && System.currentTimeMillis() - latest.lastInteractionAt >= chromeAutoHideDelayMillis then
                    latest.copy(chromeVisible = false)
                  else latest
                }).handleErrorWith(reportAsyncError("chrome hide", _)).start.flatMap(fiber => chromeHideRef.set(Some(fiber)))
        }
      }

    private def playbackClockRunning(playback: PlaybackSnapshot): Boolean =
      playback.active &&
        playback.loaded &&
        !playback.paused &&
        !playback.ended

    private def shouldPollPlaybackSnapshots(current: AppState): Boolean =
      current.screen == Screen.Player &&
        (current.playback.active || current.playback.loaded || current.activeId.nonEmpty)

    private def canAdvancePlaybackClock(current: AppState): Boolean =
      current.screen == Screen.Player &&
        current.pendingSeek.isEmpty &&
        playbackClockRunning(current.playback)

    private def playbackBaseTime(current: AppState): Double =
      current.pendingSeek.map(_.targetSeconds).getOrElse(current.playback.currentTime)

    private def playbackSnapshotPollDelay(current: AppState): scala.concurrent.duration.FiniteDuration =
      if current.screen == Screen.Player && playbackClockRunning(current.playback) then playbackPollWhilePlaying
      else if shouldPollPlaybackSnapshots(current) then playbackPollWhileLoaded
      else playbackPollWhileIdle

    private def playbackSnapshotPollStep: IO[Unit] =
      state.get.flatMap { current =>
        val poll =
          if shouldPollPlaybackSnapshots(current) then
            ShellBridge.playerSnapshot(includeTracks = false)
              .flatMap(snapshot => syncPlaybackSnapshot(snapshot, includeTracks = false).void)
              .handleErrorWith(error => logDebug(s"renderer playback poll failed: ${errorText(error)}"))
          else IO.unit

        poll *> IO.sleep(playbackSnapshotPollDelay(current))
      }

    private def playbackSnapshotPolling: Resource[IO, Unit] =
      Resource.make {
        playbackSnapshotPollStep
          .foreverM
          .handleErrorWith(reportAsyncError("renderer playback poller", _))
          .start
      }(_.cancel).void

    private def playbackAnimation: Resource[IO, Unit] =
      Resource.make {
        IO {
          var cancelled = false
          var handle = 0
          var lastFrameAt = 0.0

          def scheduleNext(): Unit =
            if !cancelled then
              handle =
                dom.window.requestAnimationFrame((timestamp: Double) => {
                  val deltaSeconds =
                    if lastFrameAt <= 0.0 then 0.0
                    else ((timestamp - lastFrameAt) / 1000.0).max(0.0)
                  lastFrameAt = timestamp
                  fireAndReport("playback animation")(advancePlaybackClock(deltaSeconds))
                  scheduleNext()
                })

          scheduleNext()
          () =>
            cancelled = true
            if handle != 0 then dom.window.cancelAnimationFrame(handle)
        }
      }(cancel => IO(cancel())).void

    private def advancePlaybackClock(deltaSeconds: Double): IO[Unit] =
      if deltaSeconds <= 0d then IO.unit
      else
        state.modify { current =>
          val duration = effectiveDuration(current)
          if !canAdvancePlaybackClock(current) then (current, false)
          else
            val rawNext = current.playback.currentTime + deltaSeconds
            val nextTime =
              if duration > 0d then rawNext.min(duration)
              else rawNext
            val reachedEnd = duration > 0d && nextTime >= duration
            val nextState =
              current.copy(
                playback = current.playback.copy(
                  currentTime = nextTime,
                  paused = if reachedEnd then true else current.playback.paused,
                  ended = reachedEnd || current.playback.ended
                )
              )
            (nextState, reachedEnd)
        }.flatMap { reachedEnd =>
          if reachedEnd then
            syncPlaybackPowerState(PlaybackPowerState(playing = false, paused = true)) *>
              cancelChromeHide *>
              state.update(_.copy(chromeVisible = true))
          else IO.unit
        }

    def start: Resource[IO, Unit] =
      for
        _ <- ShellBridge.subscribe(dispatcher)(raw => handleShellEvent(raw).handleErrorWith(reportAsyncError("shell event", _)))
        _ <- keyboardShortcuts
        _ <- playbackAnimation
        _ <- Resource.eval(ShellBridge.rendererReady)
        _ <- playbackSnapshotPolling
        _ <- Resource.eval(ShellBridge.setPlayerVisible(false))
        _ <- Resource.eval(ShellBridge.debugUiEnabled.flatMap(enabled => state.update(_.copy(debugUiEnabled = enabled))))
        _ <- Resource.eval(ShellBridge.debugLogPath.flatMap(path => logDebug(s"debug log file: $path")))
        _ <- Resource.eval(ShellBridge.consumePendingLaunches.flatMap(handleResponse(_, autoPlay = true)))
      yield ()

    def noteInteraction: IO[Unit] =
      nowMillis.flatMap { now =>
        state.update { current =>
          val shouldRefreshTimestamp =
            !current.chromeVisible || now - current.lastInteractionAt >= interactionThrottleMillis

          if shouldRefreshTimestamp then current.copy(chromeVisible = true, lastInteractionAt = now)
          else current
        } *> syncChromeAutoHide
      }

    def notePointerActivity: IO[Unit] =
      state.get.flatMap { current =>
        if current.screen == Screen.Player then noteInteraction else IO.unit
      }

    def reclaimPlayerFocus: IO[Unit] =
      state.get.flatMap { current =>
        if current.screen == Screen.Player then noteInteraction *> focusPlayerShell
        else IO.unit
      }

    private def focusPlayerShell: IO[Unit] =
      IO {
        Option(dom.document.getElementById(playerShellId)).foreach { element =>
          element.setAttribute("tabindex", "-1")
          element.asInstanceOf[js.Dynamic].focus().asInstanceOf[Unit]
        }
      }.handleErrorWith(reportAsyncError("focus player shell", _))

    private def hasEditableFocusNow: Boolean =
      Option(dom.document.activeElement).exists { element =>
        val tag = Option(element.tagName).getOrElse("").toLowerCase
        val editable =
          element.hasAttribute("contenteditable") ||
            element
              .asInstanceOf[js.Dynamic]
              .selectDynamic("isContentEditable")
              .asInstanceOf[js.UndefOr[Boolean]]
              .getOrElse(false)
        val inputType =
          element
            .asInstanceOf[js.Dynamic]
            .selectDynamic("type")
            .asInstanceOf[js.UndefOr[String]]
            .toOption
            .map(_.toLowerCase)
        val editableInput = tag == "input" && inputType.forall(_ != "range")

        editable || editableInput || tag == "textarea" || tag == "select"
      }

    private def shouldDispatchKeyboardShortcut(event: dom.KeyboardEvent): Boolean =
      !event.defaultPrevented &&
        !event.metaKey &&
        !event.ctrlKey &&
        !event.altKey &&
        (((event.code == "Space" || event.key == " ") && !event.repeat) ||
          event.key == "Escape" ||
          ((event.key == "f" || event.key == "F") && !event.repeat) ||
          event.key == "ArrowLeft" ||
          event.key == "ArrowRight") &&
        !hasEditableFocusNow

    private def handleKeyboardShortcut(event: dom.KeyboardEvent): IO[Unit] =
      state.get.flatMap { current =>
        if current.screen == Screen.Player && current.activeId.nonEmpty && !current.urlModalOpen then
          event.key match
            case "Escape" if current.playback.fullscreen =>
              IO(event.preventDefault()) *> noteInteraction *> toggleFullscreen
            case "f" | "F" =>
              IO(event.preventDefault()) *> noteInteraction *> toggleFullscreen
            case "ArrowLeft" =>
              IO(event.preventDefault()) *> noteInteraction *> seekRelative(if event.shiftKey then -10 else -5)
            case "ArrowRight" =>
              IO(event.preventDefault()) *> noteInteraction *> seekRelative(if event.shiftKey then 10 else 5)
            case _ if event.code == "Space" || event.key == " " =>
              IO(event.preventDefault()) *> noteInteraction *> togglePlayPause
            case _ =>
              IO.unit
        else IO.unit
      }

    private def keyboardShortcuts: Resource[IO, Unit] =
      Resource.make {
        IO {
          val listener: js.Function1[dom.Event, Unit] = event =>
            val keyboardEvent = event.asInstanceOf[dom.KeyboardEvent]
            if shouldDispatchKeyboardShortcut(keyboardEvent) then
              fireAndReport("keyboard shortcut")(handleKeyboardShortcut(keyboardEvent))

          dom.window.addEventListener("keydown", listener, true)
          listener
        }
      }(listener => IO(dom.window.removeEventListener("keydown", listener, true))).void

    private def setUrlModal(open: Boolean): IO[Unit] =
      state.update(_.copy(urlModalOpen = open, menuOpen = None, chromeVisible = true)) *> syncChromeAutoHide

    def openUrlModal: IO[Unit] =
      noteInteraction *> setUrlModal(true)

    def closeUrlModal: IO[Unit] =
      noteInteraction *> setUrlModal(false)

    def toggleUrlModal(open: Boolean): IO[Unit] =
      if open then openUrlModal else closeUrlModal

    def setUrlDraft(value: String): IO[Unit] =
      state.update(_.copy(urlDraft = value))

    def setDropActive(active: Boolean): IO[Unit] =
      state.update(_.copy(dropActive = active))

    def clearNotice: IO[Unit] =
      cancelNoticeDismiss *> state.update(_.copy(notice = None))

    def copyDebugLog: IO[Unit] =
      state.get.flatMap { current =>
        val text = current.debugLog.mkString("\n")
        if text.isBlank then IO.unit
        else
          ShellBridge.copyText(text).attempt
            .flatMap {
              case Right(_) =>
                showNotice(Notice("Debug log copied", "The current debug console contents are on your clipboard."), Some(2.seconds)) *>
                  logDebug("debug log copied to clipboard")
              case Left(error) =>
                logDebug(s"debug log copy failed: ${Option(error.getMessage).getOrElse(error.toString)}")
            }
      }

    def openMediaFiles: IO[Unit] =
      IO.uncancelable { _ =>
        logDebug("open media dialog requested") *>
          noteInteraction *>
          ShellBridge.openMediaDialog
            .flatMap(handleResponse(_, autoPlay = true))
            .handleErrorWith { error =>
              logDebug(s"open media dialog failed: ${errorText(error)}") *>
                showNotice(Notice("Open failed", errorText(error)), Some(4.seconds))
            }
      }

    def openSubtitleDialog: IO[Unit] =
      noteInteraction *> ShellBridge.openSubtitleDialog.flatMap {
        case None => IO.unit
        case Some(candidate) => attachSubtitleCandidate(candidate)
      }

    def submitUrl: IO[Unit] =
      state.get.flatMap { current =>
        val trimmed = current.urlDraft.trim
        if trimmed.isEmpty then IO.unit
        else
          state.update(_.copy(urlModalOpen = false, urlDraft = "", chromeVisible = true, menuOpen = None)) *>
            logDebug(s"resolve input requested: ${trimmed.take(180)}") *>
            ShellBridge.resolveInput(trimmed).flatMap(handleResponse(_, autoPlay = true))
      }

    def goHome: IO[Unit] =
      cancelChromeHide *>
        state.update(
          _.copy(
            screen = Screen.Home,
            activeId = None,
            playback = AppState.emptyPlayback,
            chromeVisible = true,
            menuOpen = None,
            pendingSeek = None
          )
        ) *>
        syncPlaybackPowerState(PlaybackPowerState(playing = false, paused = true)) *>
        menuState.set(MenuSnapshot.empty) *>
        IO(
          fireAndReport("go home shell cleanup")(
            ShellBridge.playerPause *> ShellBridge.setPlayerVisible(false)
          )
        )

    def openMenu(name: String): IO[Unit] =
      state.get.flatMap { current =>
        val wasAlreadyOpen = current.menuOpen.contains(name)
        state.update(_.copy(menuOpen = Some(name), chromeVisible = true)) *>
          logDebug(s"menu open: $name${if wasAlreadyOpen then " (already open)" else ""}") *>
          syncChromeAutoHide
      }

    def closeMenus: IO[Unit] =
      state.update { current =>
        if current.menuOpen.isDefined then current.copy(menuOpen = None) else current
      } *> syncChromeAutoHide

    private def prioritizeStreamItem(item: SourceItem): IO[Unit] =
      item.streamSessionId.zip(item.streamIndex).headOption match
        case None => IO.unit
        case Some((sessionId, fileIndex)) =>
          IO(
            fireAndReport("prioritize torrent file")(
              ShellBridge.selectTorrentFile(sessionId, fileIndex).void
            )
          )

    def activateItem(item: SourceItem): IO[Unit] =
      for
        _ <- logDebug(s"activate item name=${item.name} type=${item.sourceType} hls=${item.isHls}")
        _ <- noteInteraction
        _ <- prioritizeStreamItem(item)
        resolvedItem <- IO.pure(item)
        loadRequestId <- nextLoadRequestId
        _ <- IO.uncancelable { _ =>
          state.update { current =>
            current.copy(
              playlist = current.playlist.map { existing =>
                if existing.id == item.id then resolvedItem else existing
              },
              activeId = Some(resolvedItem.id),
              playback = AppState.emptyPlayback.copy(itemId = Some(resolvedItem.id), loadRequestId = Some(loadRequestId)),
              screen = Screen.Player,
              menuOpen = None,
              chromeVisible = true,
              pendingSeek = None
            )
          } *>
            menuState.set(
              MenuSnapshot(
                audioTracks = AppState.emptyPlayback.audioTracks,
                subtitleTracks = AppState.emptyPlayback.subtitleTracks,
                subtitleCandidates = resolvedItem.subtitleCandidates
              )
            ) *>
            loadSource(resolvedItem, loadRequestId) *>
            IO.cede *>
            focusPlayerShell
        }
        _ <- ShellBridge.inspect(resolvedItem).attempt.flatMap {
          case Right(Some(probe)) =>
            val summary =
              probe.streams.map { stream =>
                val size =
                  (stream.width, stream.height) match
                    case (Some(width), Some(height)) => s" ${width}x$height"
                    case _ => ""
                s"${stream.codecType.getOrElse("?")}:${stream.codecName.getOrElse("?")}$size"
              }.mkString(" | ")

            logDebug(
              s"probe format=${probe.formatName.getOrElse("?")} duration=${probe.duration} streams=$summary"
            ) *> state.update(current => current.copy(probes = current.probes.updated(resolvedItem.id, probe)))
          case Left(error) =>
            logDebug(s"probe failed for ${resolvedItem.name}: ${errorText(error)}")
          case _ => IO.unit
        }
      yield ()

    def handlePlaylistSelection(itemId: String): IO[Unit] =
      state.get.flatMap { current =>
        current.playlist.find(_.id == itemId).traverse_(activateItem)
      }

    def togglePlayPause: IO[Unit] =
      state.get.flatMap(current => if current.playback.paused then play else pause)

    private def applyPlaybackIntent(paused: Boolean): IO[Unit] =
      state.modify { current =>
        val nextPlayback =
          current.playback.copy(
            active = if paused then current.playback.active else (current.playback.active || current.playback.loaded),
            paused = paused,
            ended = if paused then current.playback.ended else false
          )

        (current.copy(playback = nextPlayback), nextPlayback)
      }.flatMap { nextPlayback =>
        syncPlaybackPowerState(PlaybackPowerState(playing = nextPlayback.active, paused = nextPlayback.paused))
      }

    def play: IO[Unit] =
      applyPlaybackIntent(paused = false) *> ShellBridge.playerPlay

    def pause: IO[Unit] =
      applyPlaybackIntent(paused = true) *> ShellBridge.playerPause

    private def optimisticSeekPlayback(playback: PlaybackSnapshot, targetSeconds: Double): PlaybackSnapshot =
      playback.copy(currentTime = targetSeconds, ended = false)

    private def applySeekUiState(current: AppState, targetSeconds: Double, issuedAtMillis: Long): AppState =
      if current.playback.paused then
        current.copy(
          pendingSeek = Some(PendingSeek(targetSeconds, playbackBaseTime(current), issuedAtMillis))
        )
      else
        current.copy(
          playback = optimisticSeekPlayback(current.playback, targetSeconds),
          pendingSeek = None
        )

    private def updateSeekUi(targetSeconds: Double): IO[Unit] =
      nowMillis.flatMap(issuedAtMillis => state.update(current => applySeekUiState(current, targetSeconds, issuedAtMillis)))

    def seekPercent(percent: Double): IO[Unit] =
      state.get.flatMap { current =>
        val duration = effectiveDuration(current)
        if duration <= 0 then IO.unit
        else
          val targetSeconds = clampPlaybackTime(duration * percent.max(0d).min(1d), duration)
          updateSeekUi(targetSeconds) *> ShellBridge.playerSetTime(targetSeconds)
      }

    def seekRelative(deltaSeconds: Double): IO[Unit] =
      state.get.flatMap { current =>
        val base = playbackBaseTime(current)
        val duration = effectiveDuration(current)
        val targetSeconds = clampPlaybackTime(base + deltaSeconds, duration)
        updateSeekUi(targetSeconds) *> ShellBridge.playerSeekRelative(deltaSeconds)
      }

    def setVolume(value: Double): IO[Unit] =
      ShellBridge.playerSetVolume(value.max(0d).min(1d))

    def toggleMute: IO[Unit] =
      state.get.flatMap(current => ShellBridge.playerSetMuted(!current.playback.muted))

    def toggleFullscreen: IO[Unit] =
      ShellBridge.toggleFullscreen

    def selectSubtitle(trackId: String): IO[Unit] =
      logDebug(s"subtitle select requested: $trackId") *>
        closeMenus *>
        ShellBridge.playerSelectSubtitle(trackId)

    def selectAudio(trackId: String): IO[Unit] =
      closeMenus *> ShellBridge.playerSelectAudio(trackId)

    def attachSubtitleCandidate(candidate: SubtitleCandidate): IO[Unit] =
      state.get.flatMap { current =>
        logDebug(s"subtitle attach requested: ${candidate.name}") *>
          ShellBridge.playerAddSubtitle(candidate) *>
          rememberSubtitleCandidate(candidate) *>
          closeMenus *>
          showNotice(
            Notice(
              "Subtitle attached",
              s"${candidate.name} was added. Reopen the subtitle menu if you want to choose it."
            ),
            Some(4.seconds)
          )
      }

    def handleDroppedFiles(paths: List[String]): IO[Unit] =
      if paths.isEmpty then IO.unit
      else ShellBridge.resolvePaths(paths).flatMap(handleResponse(_, autoPlay = true))

    private def handleShellEvent(raw: String): IO[Unit] =
      IO.fromEither(JsonSupport.fromJson[ShellEventEnvelope](raw).leftMap(new RuntimeException(_))).flatMap { event =>
        event.`type` match
          case "launch-items" =>
            handleResponse(ResolveResponse(event.items.getOrElse(Nil), event.errors.getOrElse(Nil)), autoPlay = true)
          case "notice" =>
            showNotice(Notice(event.name.getOrElse("Notice"), event.message.getOrElse("")))
          case "torrent-status" =>
            event.status.traverse_(status =>
              state.update(current => current.copy(torrentStatuses = current.torrentStatuses.updated(status.sessionId, status)))
            )
          case "playback" =>
            event.playback.traverse_(snapshot =>
              state.get.flatMap { current =>
                if current.screen == Screen.Player then
                  syncPlaybackSnapshot(snapshot, includeTracks = event.playbackTracksIncluded.getOrElse(true)).flatMap(_ => syncChromeAutoHide)
                else IO.unit
              }
            )
          case "command" =>
            event.name match
              case Some(ShellCommands.OpenFiles) => openMediaFiles
              case Some(ShellCommands.OpenUrl) => openUrlModal
              case Some(ShellCommands.OpenSubtitle) => openSubtitleDialog
              case Some(ShellCommands.GoHome) => goHome
              case Some(ShellCommands.TogglePlayback) => togglePlayPause
              case Some(ShellCommands.ToggleFullscreen) => toggleFullscreen
              case _ => IO.unit
          case _ => IO.unit
      }

    def handleResponse(response: ResolveResponse, autoPlay: Boolean): IO[Unit] =
      logDebug(
        s"resolve response items=${response.items.size} errors=${response.errors.size} autoPlay=$autoPlay " +
          s"errorText=${response.errors.mkString(" | ")} items=${response.items.map(_.name).mkString(" | ")}"
      ) *> state.update { current =>
        current.copy(
          playlist = current.playlist ++ response.items,
          dropActive = false
        )
      } *> response.errors.lastOption.traverse_ { error =>
        val title = if response.items.nonEmpty then "Some items could not be opened" else "Open failed"
        showNotice(Notice(title, error), if response.items.nonEmpty then Some(4.seconds) else None)
      } *> (if autoPlay then response.items.headOption.traverse_(activateItem) else IO.unit)

    private def syncPlaybackPowerState(next: PlaybackPowerState): IO[Unit] =
      powerStateRef.modify { current =>
        if current.contains(next) then (current, false)
        else (Some(next), true)
      }.flatMap { changed =>
        if changed then ShellBridge.setPlaybackState(next) else IO.unit
      }

    private def rememberSubtitleCandidate(candidate: SubtitleCandidate): IO[Unit] =
      state.update { current =>
        current.activeId match
          case None => current
          case Some(activeId) =>
            current.copy(
              playlist = current.playlist.map { item =>
                if item.id == activeId && !item.subtitleCandidates.exists(_.id == candidate.id) then
                  item.copy(subtitleCandidates = item.subtitleCandidates :+ candidate)
                else item
              }
            )
      } *> menuState.update { current =>
        if current.subtitleCandidates.exists(_.id == candidate.id) then current
        else current.copy(subtitleCandidates = current.subtitleCandidates :+ candidate)
      }

    private def loadSource(item: SourceItem, loadRequestId: Long): IO[Unit] =
      logDebug(
        s"load source type=${item.sourceType} path=${item.path.getOrElse("-")} playbackUrl=${item.playbackUrl.take(180)}"
      ) *>
        ShellBridge.preparePlayerItem(item, loadRequestId).flatMap { ready =>
          logDebug(
            s"player ready attached=${ready.attached} visible=${ready.visible} loaded=${ready.snapshot.loaded} active=${ready.snapshot.active} requestId=${ready.snapshot.loadRequestId.getOrElse(-1L)}"
          ) *>
            syncPlaybackSnapshot(ready.snapshot, includeTracks = true).flatMap(_ => syncChromeAutoHide)
        }

    private def mergeSnapshotTracks(current: PlaybackSnapshot, snapshot: PlaybackSnapshot, includeTracks: Boolean): PlaybackSnapshot =
      if includeTracks then snapshot
      else
        snapshot.copy(
          audioTracks = if snapshot.audioTracks.nonEmpty then snapshot.audioTracks else current.audioTracks,
          subtitleTracks = if snapshot.subtitleTracks.nonEmpty then snapshot.subtitleTracks else current.subtitleTracks
        )

    private def clampPlaybackTime(seconds: Double, duration: Double): Double =
      val nonNegative = seconds.max(0d)
      if duration > 0d then nonNegative.min(duration) else nonNegative

    private def smoothLivePlaybackSnapshot(current: PlaybackSnapshot, snapshot: PlaybackSnapshot): PlaybackSnapshot =
      val canSmooth =
        playbackClockRunning(current) &&
          playbackClockRunning(snapshot)

      if !canSmooth then snapshot
      else
        val drift = snapshot.currentTime - current.currentTime
        val nextTime =
          if drift >= 0d then
            if drift <= smoothForwardIgnoreSeconds then current.currentTime
            else if drift <= smoothForwardBlendLimitSeconds then current.currentTime + drift * smoothForwardBlendRatio
            else snapshot.currentTime
          else
            val backwardDrift = math.abs(drift)
            if backwardDrift <= smoothBackwardIgnoreSeconds then current.currentTime
            else if backwardDrift <= smoothBackwardBlendLimitSeconds then current.currentTime + drift * smoothBackwardBlendRatio
            else snapshot.currentTime

        snapshot.copy(currentTime = clampPlaybackTime(nextTime, snapshot.duration))

    private def isStalePlaybackSnapshot(current: AppState, snapshot: PlaybackSnapshot): Boolean =
      current.playback.loadRequestId.exists(expected => snapshot.loadRequestId.forall(_ != expected)) ||
        current.activeId.exists(expected => snapshot.itemId.forall(_ != expected))

    private def keepPendingSeek(pending: PendingSeek, snapshotCurrentTime: Double, nowMillis: Long): Boolean =
      val closeEnough = math.abs(snapshotCurrentTime - pending.targetSeconds) <= pendingSeekToleranceSeconds
      val crossedTarget =
        if pending.targetSeconds >= pending.originSeconds then snapshotCurrentTime >= pending.targetSeconds
        else snapshotCurrentTime <= pending.targetSeconds
      !closeEnough && !crossedTarget && (nowMillis - pending.issuedAtMillis) <= pendingSeekTimeoutMillis

    private def displayPlaybackSnapshot(snapshot: PlaybackSnapshot, pendingSeek: Option[PendingSeek]): PlaybackSnapshot =
      pendingSeek match
        case Some(pending) => snapshot.copy(currentTime = pending.targetSeconds)
        case None => snapshot

    private def mergeIncomingPlaybackSnapshot(
        current: PlaybackSnapshot,
        snapshot: PlaybackSnapshot,
        includeTracks: Boolean
    ): PlaybackSnapshot =
      smoothLivePlaybackSnapshot(current, mergeSnapshotTracks(current, snapshot, includeTracks))

    private def syncPlaybackSnapshot(snapshot: PlaybackSnapshot, includeTracks: Boolean): IO[PlaybackSnapshot] =
      state.modify { current =>
        if isStalePlaybackSnapshot(current, snapshot) then (current, current.playback)
        else
          val mergedSnapshot = mergeIncomingPlaybackSnapshot(current.playback, snapshot, includeTracks)
          val now = System.currentTimeMillis()
          val nextPending =
            current.pendingSeek.filter(pending => keepPendingSeek(pending, snapshot.currentTime, now))
          val displaySnapshot = displayPlaybackSnapshot(mergedSnapshot, nextPending)

          (current.copy(playback = displaySnapshot, pendingSeek = nextPending), displaySnapshot)
      }.flatMap { mergedSnapshot =>
        val powerState = PlaybackPowerState(playing = mergedSnapshot.active, paused = mergedSnapshot.paused)
        syncPlaybackPowerState(powerState) *>
          (if includeTracks then
             menuState.update(_.copy(audioTracks = mergedSnapshot.audioTracks, subtitleTracks = mergedSnapshot.subtitleTracks))
           else IO.unit) *>
          IO.pure(mergedSnapshot)
      }

  private def formatTime(seconds: Double): String =
    val total = math.max(0L, seconds.toLong)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    if hours > 0 then f"$hours%d:${minutes}%02d:${secs}%02d" else f"$minutes%d:${secs}%02d"

  private def formatRate(bytesPerSecond: Double): String =
    if bytesPerSecond <= 0 then "0 B/s"
    else if bytesPerSecond >= 1024 * 1024 then f"${bytesPerSecond / (1024 * 1024)}%.1f MB/s"
    else if bytesPerSecond >= 1024 then f"${bytesPerSecond / 1024}%.1f KB/s"
    else f"$bytesPerSecond%.0f B/s"

  private def formatPercent(value: Double): String =
    f"${clampProgress(value) * 100d}%.0f%%"

  private def clampProgress(value: Double): Double =
    value.max(0d).min(1d)

  private def displayedCurrentTime(state: AppState): Double =
    state.pendingSeek.map(_.targetSeconds).getOrElse(state.playback.currentTime)

  private def effectiveDuration(state: AppState): Double =
    if state.playback.duration > 0d then state.playback.duration
    else activeItem(state).flatMap(item => state.probes.get(item.id).map(_.duration)).filter(_ > 0d).getOrElse(0d)

  private def timelinePlayedProgress(state: AppState): Double =
    val duration = effectiveDuration(state)
    if duration <= 0 then 0d
    else clampProgress(displayedCurrentTime(state) / duration)

  private def activeItem(state: AppState): Option[SourceItem] =
    state.activeId.flatMap(id => state.playlist.find(_.id == id))

  private def currentTorrentStatus(state: AppState): Option[TorrentStatus] =
    activeItem(state).flatMap(_.streamSessionId).flatMap(state.torrentStatuses.get)

  private def playerMetadataText(state: AppState): String =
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

  private def torrentReadyProgress(status: TorrentStatus): Double =
    clampProgress(
      status.availableRanges.map(_.end).maxOption
        .orElse(Option.when(status.currentFileProgress > 0d)(status.currentFileProgress))
        .getOrElse(status.progress)
    )

  private def torrentAheadProgress(state: AppState, status: TorrentStatus): Double =
    clampProgress(torrentReadyProgress(status) - timelinePlayedProgress(state))

  private def torrentHealthLabel(state: AppState, status: TorrentStatus): String =
    val ahead = torrentAheadProgress(state, status)
    if status.phase == "complete" then "Ready"
    else if status.peers <= 0 && ahead < 0.02d then "Waiting"
    else if ahead >= 0.20d then "Healthy"
    else if ahead >= 0.08d then "Streaming"
    else if ahead >= 0.02d then "Tight"
    else "Catching Up"

  private def torrentHealthClass(state: AppState, status: TorrentStatus): String =
    val ahead = torrentAheadProgress(state, status)
    if status.phase == "complete" || ahead >= 0.20d then "is-good"
    else if ahead >= 0.05d then "is-warn"
    else "is-alert"

  private def timelineDownloadRanges(state: AppState): List[ProgressSpan] =
    currentTorrentStatus(state)
      .map(_.availableRanges.filter(range => range.end > range.start))
      .getOrElse {
        if state.playback.buffered > 0 then List(ProgressSpan(0d, clampProgress(state.playback.buffered)))
        else Nil
      }

  def render: Resource[IO, HtmlElement[IO]] =
    for
      state <- Resource.eval(SignallingRef[IO].of(AppState.initial))
      playlistState <- Resource.eval(SignallingRef[IO].of(AppState.initial.playlist))
      activeIdState <- Resource.eval(SignallingRef[IO].of(AppState.initial.activeId))
      menuState <- Resource.eval(SignallingRef[IO].of(MenuSnapshot.empty))
      noticeDismissRef <- Resource.eval(Ref.of[IO, Option[FiberIO[Unit]]](None))
      chromeHideRef <- Resource.eval(Ref.of[IO, Option[FiberIO[Unit]]](None))
      powerStateRef <- Resource.eval(Ref.of[IO, Option[PlaybackPowerState]](None))
      loadRequestRef <- Resource.eval(Ref.of[IO, Long](0L))
      dispatcher <- Dispatcher.parallel[IO]
      controller = Controller(state, menuState, noticeDismissRef, chromeHideRef, powerStateRef, loadRequestRef, dispatcher)
      _ <- state.discrete
        .map(_.playlist)
        .changesBy(_.map(_.id))(using Eq.fromUniversalEquals)
        .evalMap(playlistState.set)
        .compile
        .drain
        .background
      _ <- state.discrete
        .map(_.activeId)
        .changes(using Eq.fromUniversalEquals)
        .evalMap(activeIdState.set)
        .compile
        .drain
        .background
      _ <- controller.start
      root <- div(
        cls <-- state.map { current =>
          List(
            "app-shell",
            if current.screen == Screen.Player then "player-mode" else "",
            if current.screen == Screen.Player && !current.chromeVisible then "cursor-hidden" else ""
          ).filter(_.nonEmpty)
        },
        onMouseMove --> (_.evalMap(_ => controller.notePointerActivity).drain),
        onMouseDown --> (_.evalMap(_ => controller.notePointerActivity).drain),
        titleBar(state, controller),
        homeView(state, playlistState, activeIdState, controller),
        playerView(state, menuState, controller),
        noticeView(state),
        debugConsole(state, controller),
        urlModal(state, controller)
      )
    yield root.asInstanceOf[HtmlElement[IO]]

  private def titleBar(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current =>
        List("titlebar", if current.screen == Screen.Home then "visible" else "hidden")
      ),
      div(
        cls := "titlebar-inner",
        div(
          cls := "titlebar-group",
          div(
            cls := "brand",
            strong("Metals Media"),
            span("Queue")
          )
        ),
        div(
          cls := "titlebar-group",
          span(
            cls := "status-pill",
            hidden <-- state.map(current => current.screen == Screen.Home && current.torrentStatuses.isEmpty),
            state.map(current =>
              currentTorrentStatus(current).map(_.phase).getOrElse("Ready")
            )
          )
        )
      )
    )

  private def playerTitleBar(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "player-titlebar",
      div(
        cls := "player-titlebar-group",
        div(
          cls := "player-title-copy",
          div(cls := "player-titlebar-kicker", "Metals Media"),
          div(
            cls := "player-titlebar-name",
            state.map(current => activeItem(current).map(_.name).getOrElse("Now Playing"))
          ),
          div(
            cls := "player-titlebar-meta",
            state.map(playerMetadataText)
          )
        )
      ),
      div(
        cls := "player-titlebar-group",
        span(
          cls := "status-pill",
          hidden <-- state.map(_.torrentStatuses.isEmpty),
          state.map(current =>
            currentTorrentStatus(current).map(_.phase).getOrElse("Ready")
          )
        )
      )
    )

  private def homeView(
      state: SignallingRef[IO, AppState],
      playlistState: SignallingRef[IO, Vector[SourceItem]],
      activeIdState: SignallingRef[IO, Option[String]],
      controller: Controller
  ) =
    div(
      cls <-- state.map { current =>
        List(
          "main-grid",
          if current.torrentStatuses.nonEmpty then "has-sidebar" else "single-pane",
          if current.dropActive then "dropzone-active" else "",
          if current.screen == Screen.Home then "screen-visible" else "screen-hidden"
        ).filter(_.nonEmpty)
      },
      onDragEnter --> (_.evalMap(_ => controller.setDropActive(true) *> controller.noteInteraction).drain),
      onDragOver --> (_.evalMap(event => IO(event.preventDefault) *> controller.setDropActive(true)).drain),
      onDragLeave --> (_.evalMap(_ => controller.setDropActive(false)).drain),
      onDrop --> (_.evalMap { event =>
        val files = event.asInstanceOf[js.Dynamic].dataTransfer.files.asInstanceOf[js.Array[js.Dynamic]].toList
        val paths = files.flatMap(file => file.selectDynamic("path").asInstanceOf[js.UndefOr[String]].toOption)
        IO(event.preventDefault) *> controller.setDropActive(false) *> controller.handleDroppedFiles(paths)
      }.drain),
      div(
        cls := "home-columns",
        hidden <-- state.map(_.torrentStatuses.isEmpty),
        torrentPanel(state)
      ),
      playlistPanel(state, playlistState, activeIdState, controller)
    )

  private def torrentPanel(state: SignallingRef[IO, AppState]) =
    div(
      cls := "torrent-panel",
      hidden <-- state.map(_.torrentStatuses.isEmpty),
      div(cls := "panel-title", "Transfers"),
      div(
        cls := "torrent-list",
        children <-- state.map { current =>
          if current.torrentStatuses.isEmpty then
            List(
              div(
                cls := "torrent-card torrent-empty",
                div(cls := "torrent-name", "No active torrents"),
                div(cls := "torrent-meta", "Open a magnet, .torrent file, or remote .torrent URL when you want streaming acquisition.")
              )
            )
          else
            current.torrentStatuses.values.toList.map { status =>
              val visibleProgress =
                if status.currentFileProgress > 0 then status.currentFileProgress else status.progress

              div(
                cls := "torrent-card",
                div(
                  cls := "torrent-card-head",
                  div(
                    cls := "torrent-card-copy",
                    div(cls := "torrent-name", status.name.getOrElse(status.sessionId)),
                    div(cls := "torrent-meta", status.currentFileName.orElse(Some(status.message)).getOrElse(status.phase))
                  ),
                  div(cls := "torrent-percent", f"${visibleProgress * 100}%.0f%%")
                ),
                div(
                  cls := "torrent-progress-track",
                  div(
                    cls := "torrent-progress-fill",
                    styleAttr := f"width: ${visibleProgress * 100}%.3f%%;"
                  )
                ),
                div(cls := "torrent-stats", span(s"${status.peers} peers"))
              )
            }
        }
      )
    )

  private def playlistPanel(
      state: SignallingRef[IO, AppState],
      playlistState: SignallingRef[IO, Vector[SourceItem]],
      activeIdState: SignallingRef[IO, Option[String]],
      controller: Controller
  ) =
    div(
      cls := "playlist-panel",
      div(
        cls := "panel-header",
        div(
          cls := "panel-header-row",
          div(
            cls := "panel-title-block",
            div(cls := "panel-title", "Queue"),
            div(
              cls := "panel-subtitle",
              state.map(current =>
                if current.playlist.isEmpty then "Open files, paste a URL, or drop media here."
                else s"${current.playlist.size} item${if current.playlist.size == 1 then "" else "s"}"
              )
            )
          ),
          div(
            cls := "panel-actions",
            button(
              cls := "panel-action-button",
              onClick(controller.openMediaFiles),
              span(cls := "panel-action-icon icon-glyph icon-folder"),
              span(cls := "panel-action-label", "Files")
            ),
            button(
              cls := "panel-action-button",
              onClick(controller.openUrlModal),
              span(cls := "panel-action-icon icon-glyph icon-link"),
              span(cls := "panel-action-label", "URL")
            )
          )
        )
      ),
      div(
        cls := "playlist-items",
        children <-- playlistState.map(playlistChildren(activeIdState, controller, _))
      )
    )

  private def playlistChildren(
      activeIdState: SignallingRef[IO, Option[String]],
      controller: Controller,
      playlist: Vector[SourceItem]
  ) =
    if playlist.isEmpty then
      List(
        div(
          cls := "playlist-empty",
          div(cls := "playlist-empty-title", "Nothing queued yet"),
          div(cls := "playlist-empty-copy", "Use Files or URL above, or drop media here.")
        )
      )
    else
      playlist.toList.map(item => playlistRow(activeIdState, controller, item))

  private def playlistItemClasses(activeId: Option[String], itemId: String) =
    List("playlist-item", if activeId.contains(itemId) then "active" else "").filter(_.nonEmpty)

  private def playlistRow(activeIdState: SignallingRef[IO, Option[String]], controller: Controller, item: SourceItem) =
    button(
      cls <-- activeIdState.map(activeId => playlistItemClasses(activeId, item.id)),
      onClick(controller.handlePlaylistSelection(item.id)),
      span(cls := "playlist-item-title", item.name)
    )

  private def playerView(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      controller: Controller
  ) =
    div(
      idAttr := playerShellId,
      cls <-- state.map(current => List("player-shell", if current.screen == Screen.Player then "screen-visible" else "screen-hidden")),
      div(
        cls := "player-surface",
        div(
          idAttr := playerVideoId,
          cls := "player-video",
          onClick(controller.togglePlayPause)
        )
      ),
      div(
        cls <-- state.map(current => List("player-overlay", if current.chromeVisible then "visible" else "hidden")),
        div(
          cls := "overlay-top",
          playerTitleBar(state, controller),
          div(
            cls := "overlay-meta",
            div(cls := "overlay-title", state.map(current => activeItem(current).map(_.name).getOrElse("Nothing selected"))),
            div(
              cls := "overlay-subtitle",
              state.map { current =>
                currentTorrentStatus(current)
                  .map(status => s"${status.phase}: ${status.message}")
                  .orElse(activeItem(current).flatMap(item =>
                    current.probes
                      .get(item.id)
                      .map(probe => s"${item.sourceType} • ${probe.formatName.getOrElse("Unknown format")}")
                      .orElse(Some(s"${item.sourceType} • ${current.playback.audioTracks.size} audio"))
                  ))
                  .getOrElse("Pick an item from the playlist to start playback.")
              }
            ),
            div(
              cls := "overlay-health-row",
              hidden <-- state.map(current => currentTorrentStatus(current).isEmpty),
              span(
                cls <-- state.map { current =>
                  currentTorrentStatus(current)
                    .map(status => List("overlay-health-pill", "overlay-health-emphasis", torrentHealthClass(current, status)))
                    .getOrElse(List("overlay-health-pill", "overlay-health-emphasis"))
                },
                state.map(current =>
                  currentTorrentStatus(current).map(status => torrentHealthLabel(current, status)).getOrElse("")
                )
              ),
              span(
                cls := "overlay-health-pill",
                state.map(current =>
                  currentTorrentStatus(current).map(status => s"${status.peers} peers").getOrElse("")
                )
              ),
              span(
                cls := "overlay-health-pill",
                state.map(current =>
                  currentTorrentStatus(current).map(status => s"↓ ${formatRate(status.downloadSpeed)}").getOrElse("")
                )
              ),
              span(
                cls := "overlay-health-pill",
                state.map(current =>
                  currentTorrentStatus(current).map(status => s"${formatPercent(torrentAheadProgress(current, status))} ahead").getOrElse("")
                )
              ),
              span(
                cls := "overlay-health-pill",
                state.map(current =>
                  currentTorrentStatus(current).map(status => s"${formatPercent(torrentReadyProgress(status))} ready").getOrElse("")
                )
              )
            )
          )
        ),
        div(
          cls := "overlay-bottom",
          div(
            cls := "player-overlay-panel",
            timelineCard(state, controller),
            audioMenu(state, menuState, controller),
            subtitleMenu(state, menuState, controller)
          )
        )
      )
    )

  private def timelineCard(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "timeline-card",
      div(
        cls := "scrubber-shell",
        div(cls := "scrubber-track scrubber-track-base"),
        div(
          cls := "scrubber-download-layer",
          children <-- state.map { current =>
            timelineDownloadRanges(current).map { range =>
              div(
                cls := "scrubber-track scrubber-track-download",
                styleAttr := f"left: ${range.start * 100}%.3f%%; width: ${(range.end - range.start) * 100}%.3f%%;"
              )
            }
          }
        ),
        div(
          cls := "scrubber-track scrubber-track-played",
          styleAttr <-- state.map(current => f"width: ${timelinePlayedProgress(current) * 100}%.3f%%;")
        ),
      input.withSelf { self =>
          (
            cls := "scrubber scrubber-input",
            tpe := "range",
            minAttr := "0",
            maxAttr := "1000",
            stepAttr := "1",
            value <-- state.map(current =>
              if effectiveDuration(current) <= 0 then "0"
              else math.round(timelinePlayedProgress(current) * 1000d).toString
            ),
            onInput --> (_.evalMap(_ =>
              self.value.get.flatMap(value =>
                controller.seekPercent(value.toDoubleOption.getOrElse(0d) / 1000d)
              )
            ).drain)
          )
        }
      ),
      div(
        cls := "timeline-status",
        span(
          cls := "timeline-times",
          state.map { current =>
            s"${formatTime(displayedCurrentTime(current))} / ${formatTime(effectiveDuration(current))}"
          }
        )
      ),
      div(
        cls := "player-control-strip",
        div(
          cls := "player-cluster player-cluster-main",
          button(
            cls := "icon-button transport-button",
            onClick(controller.seekRelative(-10)),
            span(cls := "icon-glyph icon-rewind"),
            span(cls := "sr-only", "Back 10 seconds")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "transport-button",
                "play-toggle-button",
                if current.playback.paused then "is-paused" else "is-playing"
              )
            ),
            onClick(controller.togglePlayPause),
            span(
              cls <-- state.map(current =>
                List("icon-glyph", if current.playback.paused then "icon-play" else "icon-pause")
              )
            ),
            span(
              cls := "sr-only",
              state.map(current => if current.playback.paused then "Play" else "Pause")
            )
          ),
          button(
            cls := "icon-button transport-button",
            onClick(controller.seekRelative(10)),
            span(cls := "icon-glyph icon-forward"),
            span(cls := "sr-only", "Forward 10 seconds")
          )
        ),
        div(
          cls := "player-cluster player-cluster-tools",
          button(
            cls := "icon-button tool-button",
            onClick(controller.goHome),
            span(cls := "icon-glyph icon-home"),
            span(cls := "sr-only", "Home")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.openMediaFiles),
            span(cls := "icon-glyph icon-folder"),
            span(cls := "sr-only", "Open Files")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.openUrlModal),
            span(cls := "icon-glyph icon-link"),
            span(cls := "sr-only", "Open URL")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "tool-button",
                "menu-trigger-button",
                if current.menuOpen.contains("audio") then "active" else ""
              ).filter(_.nonEmpty)
            ),
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation)).drain),
            onClick(controller.openMenu("audio")),
            span(cls := "icon-glyph icon-waveform"),
            span(cls := "sr-only", "Audio Tracks")
          ),
          button(
            cls <-- state.map(current =>
              List(
                "icon-button",
                "tool-button",
                "menu-trigger-button",
                if current.menuOpen.contains("subtitles") then "active" else ""
              ).filter(_.nonEmpty)
            ),
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation)).drain),
            onClick(controller.openMenu("subtitles")),
            span(cls := "icon-glyph icon-subtitles"),
            span(cls := "sr-only", "Subtitles")
          ),
          button(
            cls := "icon-button tool-button",
            onClick(controller.toggleFullscreen),
            span(cls := "icon-glyph icon-fullscreen"),
            span(cls := "sr-only", "Toggle Fullscreen")
          ),
          div(
            cls := "volume-control",
            button(
              cls <-- state.map(current =>
                List(
                  "icon-button",
                  "tool-button",
                  "volume-button",
                  if current.playback.muted || current.playback.volume <= 0.001d then "is-muted" else "is-audible"
                )
              ),
              onClick(controller.toggleMute),
              span(
                cls <-- state.map(current =>
                  List(
                    "icon-glyph",
                    if current.playback.muted || current.playback.volume <= 0.001d then "icon-volume-mute" else "icon-volume"
                  )
                )
              ),
              span(
                cls := "sr-only",
                state.map(current =>
                  if current.playback.muted || current.playback.volume <= 0.001d then "Unmute" else "Mute"
                )
              )
            ),
            input.withSelf { self =>
              (
                cls := "volume-slider",
                tpe := "range",
                minAttr := "0",
                maxAttr := "100",
                stepAttr := "1",
                value <-- state.map(current => (current.playback.volume * 100d).toInt.toString),
                onInput --> (_.evalMap(_ =>
                  self.value.get.flatMap(value =>
                    controller.setVolume(value.toDoubleOption.getOrElse(0d) / 100d)
                  )
                ).drain)
              )
            }
          )
        )
      )
    )

  private def audioMenu(state: SignallingRef[IO, AppState], menuState: SignallingRef[IO, MenuSnapshot], controller: Controller) =
    div(
      cls <-- state.map(current =>
        List(
          "floating-menu",
          "floating-menu-audio",
          if current.menuOpen.contains("audio") then "menu-visible" else "menu-hidden"
        )
      ),
      onMouseDown --> (_.evalMap(event => IO(event.stopPropagation)).drain),
      h4("Audio Tracks"),
      children <-- menuState.map(_.audioTracks.map { track =>
        button(
          cls := (if track.selected then "menu-item selected" else "menu-item"),
          onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.closeMenus *> controller.selectAudio(track.id)).drain),
          track.label
        )
      })
    )

  private def subtitleMenu(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      controller: Controller
  ) =
    div(
      cls <-- state.map(current =>
        List(
          "floating-menu",
          "floating-menu-subtitles",
          if current.menuOpen.contains("subtitles") then "menu-visible" else "menu-hidden"
        )
      ),
      onMouseDown --> (_.evalMap(event => IO(event.stopPropagation)).drain),
      h4("Subtitles"),
      children <-- menuState.map { current =>
        val loadSubtitleAction =
          button(
            cls := "menu-item menu-item-secondary",
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.closeMenus *> controller.openSubtitleDialog).drain),
            "Load Subtitle…"
          )
        val attachedTracks = current.subtitleTracks.map { track =>
          button(
            cls := (if track.selected then "menu-item selected" else "menu-item"),
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.closeMenus *> controller.selectSubtitle(track.id)).drain),
            track.label
          )
        }
        val candidates = current.subtitleCandidates.map { candidate =>
          button(
            cls := "menu-item menu-item-secondary",
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.closeMenus *> controller.attachSubtitleCandidate(candidate)).drain),
            s"Attach ${candidate.name}"
          )
        }
        val availableSection =
          if attachedTracks.nonEmpty then List(div(cls := "menu-section-label", "Available Tracks")) ++ attachedTracks
          else List(div(cls := "menu-section-label", "No subtitle tracks yet"))

        val candidateSection =
          if candidates.nonEmpty then
            List(div(cls := "menu-section-label menu-section-label-spaced", "Sidecar Files")) ++ candidates
          else Nil

        loadSubtitleAction :: availableSection ++ candidateSection
      }
    )

  private def noticeView(state: SignallingRef[IO, AppState]) =
    div(
      hidden <-- state.map(_.notice.isEmpty),
      cls := "toast-stack",
      div(
        cls := "toast",
        strong(state.map(_.notice.map(_.title).getOrElse(""))),
        span(state.map(_.notice.map(_.message).getOrElse("")))
      )
    )

  private def debugConsole(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      hidden <-- state.map(current =>
        !current.debugUiEnabled || current.debugLog.isEmpty || current.screen == Screen.Player
      ),
      cls := "debug-console",
      onClick(controller.copyDebugLog),
      div(cls := "debug-console-title", "Debug Log • Click To Copy"),
      div(
        cls := "debug-console-lines",
        children <-- state.map(_.debugLog.toList.map(line => div(cls := "debug-console-line", line)))
      )
    )

  private def urlModal(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current => List("modal-shell", if current.urlModalOpen then "visible" else "hidden")),
      div(
        cls := "modal-card",
        div(cls := "modal-kicker", "Queue A Stream"),
        h2("Open URL"),
        p("Paste a direct media URL, HLS playlist, magnet link, remote .torrent URL, or a page that needs stream extraction."),
        div(
          cls := "modal-field",
          textArea.withSelf { self =>
            (
              placeholder := "https://example.com/video.m3u8 or magnet:?xt=urn:btih:...",
              value <-- state.map(_.urlDraft),
              onInput --> (_.evalMap(_ => self.value.get.flatMap(controller.setUrlDraft)).drain)
            )
          }
        ),
        div(cls := "modal-help", "Magnet links start downloading immediately after you submit, so the sheet closes right away and progress stays visible in the main window."),
        div(
          cls := "modal-actions",
          button(cls := "ghost-button", "Cancel", onClick(controller.closeUrlModal)),
          button(cls := "primary-button", "Open", onClick(controller.submitUrl))
        )
      )
    )
