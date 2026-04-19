package metalsmediaplayer

import cats.effect.{FiberIO, IO, Ref, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import fs2.concurrent.SignallingRef
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.concurrent.duration.{DurationInt, DurationLong}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

private[metalsmediaplayer] final class MediaPlayerController(
    state: SignallingRef[IO, AppState],
    menuState: SignallingRef[IO, MenuSnapshot],
    noticeDismissRef: Ref[IO, Option[FiberIO[Unit]]],
    chromeHideRef: Ref[IO, Option[FiberIO[Unit]]],
    powerStateRef: Ref[IO, Option[PlaybackPowerState]],
    loadRequestRef: Ref[IO, Long],
    dispatcher: Dispatcher[IO]
):
  import MediaPlayerDomIds.*
  import MediaPlayerSupport.*

  private val interactionThrottleMillis = 120L
  private val transientNoticeDuration = 3.seconds
  private val playbackFailureNoticeDuration = 6.seconds
  private val chromeAutoHideDelayMillis = 2600L
  private val chromeAutoHideWatchdogInterval = 250.millis
  private val playbackPollWhilePlaying = 200.millis
  private val playbackPollWhileLoaded = 350.millis
  private val playbackPollWhileIdle = 1.second
  private val trackSelectionRefreshDelay = 200.millis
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

  private def awaitNextAnimationFrame: IO[Unit] =
    IO.async_[Unit] { callback =>
      dom.window.requestAnimationFrame(_ => callback(Right(())))
      ()
    }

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
    } *> syncChromeAutoHide).handleErrorWith(reportAsyncError("notice dismiss", _)).start.flatMap(fiber => noticeDismissRef.set(Some(fiber)))

  private def showNotice(notice: Notice, autoDismissAfter: Option[scala.concurrent.duration.FiniteDuration] = Some(transientNoticeDuration)): IO[Unit] =
    nowMillis.flatMap { now =>
      cancelNoticeDismiss *>
        state.update(_.copy(notice = Some(notice), chromeVisible = true, lastInteractionAt = now)) *>
        syncChromeAutoHide *>
        autoDismissAfter.traverse_(delay => scheduleNoticeDismiss(notice, delay))
    }

  private def hasPlaybackSession(current: AppState): Boolean =
    current.playback.active ||
      current.playback.loaded ||
      (current.activeId.nonEmpty && current.playbackProblem.isEmpty)

  private def chromeAutoHideEligible(current: AppState): Boolean =
    current.screen == Screen.Player &&
      hasPlaybackSession(current) &&
      !current.playback.paused &&
      !current.playback.ended &&
      current.menuOpen.isEmpty &&
      !current.urlModalOpen

  private def syncChromeAutoHide: IO[Unit] =
    nowMillis.flatMap { now =>
      state.update { current =>
        if !chromeAutoHideEligible(current) then
          if current.chromeVisible || current.screen == Screen.Home then current
          else current.copy(chromeVisible = true)
        else if current.chromeVisible && now - current.lastInteractionAt >= chromeAutoHideDelayMillis then
          current.copy(chromeVisible = false)
        else current
      }
    }

  private def playbackClockRunning(playback: PlaybackSnapshot): Boolean =
    playback.active &&
      playback.loaded &&
      !playback.paused &&
      !playback.ended

  private def shouldPollPlaybackSnapshots(current: AppState): Boolean =
    current.screen == Screen.Player &&
      hasPlaybackSession(current)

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

  private def chromeAutoHideWatchdogStep: IO[Unit] =
    syncChromeAutoHide *> IO.sleep(chromeAutoHideWatchdogInterval)

  private def chromeAutoHideWatchdog: Resource[IO, Unit] =
    Resource.make {
      chromeAutoHideWatchdogStep
        .foreverM
        .handleErrorWith(reportAsyncError("chrome auto-hide watchdog", _))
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
      _ <- windowLifecycle
      _ <- playbackAnimation
      _ <- Resource.eval(ShellBridge.rendererReady)
      _ <- playbackSnapshotPolling
      _ <- chromeAutoHideWatchdog
      _ <- Resource.eval(ShellBridge.setPlayerVisible(false))
      _ <- Resource.eval(ShellBridge.debugUiEnabled.flatMap(enabled => state.update(_.copy(debugUiEnabled = enabled))))
      _ <- Resource.eval(ShellBridge.debugLogPath.flatMap(path => logDebug(s"debug log file: $path")))
      _ <- Resource.eval(reportPlayerPluginStatus)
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

  private def focusUrlModalInput: IO[Unit] =
    IO {
      Option(dom.document.getElementById(urlModalInputId)).foreach { element =>
        element.asInstanceOf[js.Dynamic].focus().asInstanceOf[Unit]
      }
    }.handleErrorWith(reportAsyncError("focus url modal input", _))

  private def selectTrackInList(tracks: List[TrackInfo], trackId: String): List[TrackInfo] =
    if tracks.exists(_.id == trackId) then
      tracks.map(track => track.copy(selected = track.id == trackId))
    else tracks

  private def optimisticSubtitleSelection(trackId: String): IO[Unit] =
    state.update { current =>
      current.copy(
        playback = current.playback.copy(
          subtitleTracks = selectTrackInList(current.playback.subtitleTracks, trackId)
        )
      )
    } *>
      menuState.update { current =>
        current.copy(
          subtitleTracks = selectTrackInList(current.subtitleTracks, trackId)
        )
      }

  private def optimisticAudioSelection(trackId: String): IO[Unit] =
    state.update { current =>
      current.copy(
        playback = current.playback.copy(
          audioTracks = selectTrackInList(current.playback.audioTracks, trackId)
        )
      )
    } *>
      menuState.update { current =>
        current.copy(
          audioTracks = selectTrackInList(current.audioTracks, trackId)
        )
      }

  private def refreshPlaybackTracks: IO[Unit] =
    ShellBridge.playerSnapshot(includeTracks = true)
      .flatMap(snapshot => syncPlaybackSnapshot(snapshot, includeTracks = true).void)

  private def schedulePlaybackTrackRefresh(label: String): IO[Unit] =
    IO(
      fireAndReport(label)(
        IO.sleep(trackSelectionRefreshDelay) *> refreshPlaybackTracks
      )
    )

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

  private def documentHidden: Boolean =
    dom.document.asInstanceOf[js.Dynamic].selectDynamic("hidden").asInstanceOf[js.UndefOr[Boolean]].getOrElse(false)

  private def refreshPlayerWindowState: IO[Unit] =
    state.get.flatMap { current =>
      if current.screen != Screen.Player then IO.unit
      else
        val refreshFocus =
          if current.urlModalOpen then IO.unit
          else reclaimPlayerFocus

        refreshFocus *>
          ShellBridge.playerSnapshot(includeTracks = false)
            .flatMap(snapshot => syncPlaybackSnapshot(snapshot, includeTracks = false).void)
            .handleErrorWith(error => logDebug(s"window activation playback refresh failed: ${errorText(error)}")) *>
          syncChromeAutoHide
    }

  private def windowLifecycle: Resource[IO, Unit] =
    Resource.make {
      IO {
        var lastPointerPosition: Option[(Double, Double)] = None

        val pointerMoveListener: js.Function1[dom.Event, Unit] = event => {
          val dynamic = event.asInstanceOf[js.Dynamic]
          val clientX = dynamic.selectDynamic("clientX").asInstanceOf[js.UndefOr[Double]].toOption
          val clientY = dynamic.selectDynamic("clientY").asInstanceOf[js.UndefOr[Double]].toOption
          val shouldCount =
            (clientX, clientY) match
              case (Some(x), Some(y)) =>
                val moved = lastPointerPosition.forall { case (lastX, lastY) => lastX != x || lastY != y }
                lastPointerPosition = Some((x, y))
                moved
              case _ => false

          if shouldCount then
            fireAndReport("window pointer move")(notePointerActivity)
        }

        val pointerDownListener: js.Function1[dom.Event, Unit] = event => {
          val dynamic = event.asInstanceOf[js.Dynamic]
          val clientX = dynamic.selectDynamic("clientX").asInstanceOf[js.UndefOr[Double]].toOption
          val clientY = dynamic.selectDynamic("clientY").asInstanceOf[js.UndefOr[Double]].toOption
          lastPointerPosition = clientX.zip(clientY)
          fireAndReport("window pointer down")(notePointerActivity)
        }
        val focusListener: js.Function1[dom.Event, Unit] = _ =>
          fireAndReport("window focus refresh")(refreshPlayerWindowState)
        val visibilityListener: js.Function1[dom.Event, Unit] = _ =>
          if documentHidden then fireAndReport("window hide")(cancelChromeHide)
          else fireAndReport("window visibility refresh")(refreshPlayerWindowState)

        dom.window.addEventListener("pointermove", pointerMoveListener, true)
        dom.window.addEventListener("pointerdown", pointerDownListener, true)
        dom.window.addEventListener("focus", focusListener, true)
        dom.document.addEventListener("visibilitychange", visibilityListener, true)

        () =>
          dom.window.removeEventListener("pointermove", pointerMoveListener, true)
          dom.window.removeEventListener("pointerdown", pointerDownListener, true)
          dom.window.removeEventListener("focus", focusListener, true)
          dom.document.removeEventListener("visibilitychange", visibilityListener, true)
      }
    }(dispose => IO(dispose())).void

  private def setUrlModal(open: Boolean): IO[Unit] =
    state.update(_.copy(urlModalOpen = open, menuOpen = None, chromeVisible = true)) *> syncChromeAutoHide

  def openUrlModal: IO[Unit] =
    noteInteraction *> setUrlModal(true) *> awaitNextAnimationFrame *> focusUrlModalInput

  def closeUrlModal: IO[Unit] =
    noteInteraction *> setUrlModal(false) *> state.get.flatMap { current =>
      if current.screen == Screen.Player then focusPlayerShell else IO.unit
    }

  def toggleUrlModal(open: Boolean): IO[Unit] =
    if open then openUrlModal else closeUrlModal

  def setUrlDraft(value: String): IO[Unit] =
    state.update(_.copy(urlDraft = value))

  def setDropActive(active: Boolean): IO[Unit] =
    state.update(_.copy(dropActive = active))

  def clearNotice: IO[Unit] =
    cancelNoticeDismiss *> state.update(_.copy(notice = None)) *> syncChromeAutoHide

  def reconcileChromeAutoHide: IO[Unit] =
    syncChromeAutoHide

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
          playbackProblem = None,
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
      val nextMenu =
        if current.menuOpen.contains(name) then None else Some(name)
      val action =
        nextMenu match
          case Some(_) => "open"
          case None    => "close"

      state.update(_.copy(menuOpen = nextMenu, chromeVisible = true)) *>
        logDebug(s"menu $action: $name") *>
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

  private def removeTorrentSessionState(current: AppState, sessionId: String): (AppState, Boolean) =
    val removedItems = current.playlist.filter(_.streamSessionId.contains(sessionId))
    val removedItemIds = removedItems.iterator.map(_.id).toSet
    val removedActive = current.activeId.exists(removedItemIds.contains)

    val nextState =
      current.copy(
        screen = if removedActive then Screen.Home else current.screen,
        playlist = current.playlist.filterNot(_.streamSessionId.contains(sessionId)),
        activeId = current.activeId.filterNot(removedItemIds.contains),
        playback = if removedActive then AppState.emptyPlayback else current.playback,
        playbackProblem = if removedActive then None else current.playbackProblem,
        torrentStatuses = current.torrentStatuses - sessionId,
        chromeVisible = if removedActive then true else current.chromeVisible,
        menuOpen = if removedActive then None else current.menuOpen,
        pendingSeek = if removedActive then None else current.pendingSeek,
        probes = current.probes.removedAll(removedItemIds)
      )

    (nextState, removedActive)

  def stopSeeding(sessionId: String): IO[Unit] =
    noteInteraction *>
      ShellBridge.closeTorrentSession(sessionId).attempt.flatMap {
        case Left(error) =>
          showNotice(Notice("Stop seeding failed", errorText(error)), Some(4.seconds))
        case Right(_) =>
          state.modify(current => removeTorrentSessionState(current, sessionId)).flatMap { removedActive =>
            val cleanup =
              if removedActive then
                cancelChromeHide *>
                  menuState.set(MenuSnapshot.empty) *>
                  syncPlaybackPowerState(PlaybackPowerState(playing = false, paused = true)) *>
                  (ShellBridge.playerPause *> ShellBridge.setPlayerVisible(false)).attempt.void
              else IO.unit

            cleanup *>
              showNotice(
                Notice(
                  "Seeding stopped",
                  "The torrent session was closed and removed from the transfers list."
                ),
                Some(3.seconds)
              )
          }
      }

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
            playbackProblem = None,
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
          IO.cede *>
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
      syncPlaybackPowerState(PlaybackPowerState(playing = nextPlayback.active, paused = nextPlayback.paused)) *>
        syncChromeAutoHide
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
      ShellBridge.playerSelectSubtitle(trackId) *>
      optimisticSubtitleSelection(trackId) *>
      schedulePlaybackTrackRefresh("subtitle track refresh")

  def selectAudio(trackId: String): IO[Unit] =
    closeMenus *>
      ShellBridge.playerSelectAudio(trackId) *>
      optimisticAudioSelection(trackId) *>
      schedulePlaybackTrackRefresh("audio track refresh")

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
            state.update { current =>
              current.torrentStatuses.get(status.sessionId) match
                case Some(existing) if existing == status => current
                case _ =>
                  current.copy(torrentStatuses = current.torrentStatuses.updated(status.sessionId, status))
            }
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

  private def playerPluginStatus: IO[(List[PlayerPluginDescriptor], List[String])] =
    ShellBridge.listPlayerPlugins.attempt.flatMap {
      case Right(plugins) =>
        ShellBridge.listPlayerPluginLoadErrors.handleErrorWith { error =>
          logDebug(s"player plugin load error query failed: ${errorText(error)}").as(List.empty[String])
        }.map(errors => (plugins, errors))
      case Left(error) =>
        logDebug(s"player plugin query failed: ${errorText(error)}") *>
          ShellBridge.listPlayerPluginLoadErrors.handleErrorWith { nested =>
            logDebug(s"player plugin load error query failed: ${errorText(nested)}").as(List.empty[String])
          }.map(errors => (List.empty[PlayerPluginDescriptor], errors))
    }

  private def noPlayerPluginMessage(loadErrors: List[String]): String =
    loadErrors.headOption match
      case Some(loadError) => s"No player plugin is available. $loadError"
      case None =>
        "No player plugin is available. Install a player plugin in the app's player-plugins folder and reopen the app."

  private def playbackFailureMessage(error: Throwable, loadErrors: List[String]): String =
    val message = errorText(error)
    if message == "No player plugin is available." then noPlayerPluginMessage(loadErrors)
    else message

  private def reportPlayerPluginStatus: IO[Unit] =
    playerPluginStatus.flatMap { case (plugins, loadErrors) =>
      val pluginText =
        if plugins.isEmpty then "(none)"
        else plugins.map(_.id).mkString(", ")
      val loadErrorText =
        if loadErrors.isEmpty then "(none)"
        else loadErrors.mkString(" | ")

      logDebug(s"player plugins available=$pluginText loadErrors=$loadErrorText") *>
        (if plugins.isEmpty && loadErrors.nonEmpty then
           showNotice(Notice("Player plugin load failed", loadErrors.head), Some(playbackFailureNoticeDuration))
         else IO.unit)
    }

  private def showPlaybackProblem(itemId: String, loadRequestId: Long, message: String): IO[Unit] =
    cancelChromeHide *>
      state.modify { current =>
        val isCurrentItem =
          current.activeId.contains(itemId) &&
            current.playback.loadRequestId.contains(loadRequestId)

        if isCurrentItem then
          (
            current.copy(
              playback = current.playback.copy(active = false, loaded = false, paused = true, ended = false),
              playbackProblem = Some(message),
              chromeVisible = true,
              pendingSeek = None
            ),
            true
          )
        else (current, false)
      }.flatMap { updated =>
        if !updated then IO.unit
        else
          syncPlaybackPowerState(PlaybackPowerState(playing = false, paused = true)) *>
            (ShellBridge.playerPause *> ShellBridge.setPlayerVisible(false)).attempt.void *>
            showNotice(Notice("Playback failed", message), Some(playbackFailureNoticeDuration))
      }

  private def loadSource(item: SourceItem, loadRequestId: Long): IO[Unit] =
    logDebug(
      s"load source type=${item.sourceType} path=${item.path.getOrElse("-")} playbackUrl=${item.playbackUrl.take(180)}"
    ) *>
      playerPluginStatus.flatMap { case (plugins, loadErrors) =>
        if plugins.isEmpty then
          val message = noPlayerPluginMessage(loadErrors)
          logDebug(s"player load aborted for ${item.name}: $message") *>
            showPlaybackProblem(item.id, loadRequestId, message)
        else
          ShellBridge.preparePlayerItem(item, loadRequestId)
            .flatMap { ready =>
              logDebug(
                s"player ready attached=${ready.attached} visible=${ready.visible} loaded=${ready.snapshot.loaded} active=${ready.snapshot.active} requestId=${ready.snapshot.loadRequestId.getOrElse(-1L)}"
              ) *>
                syncPlaybackSnapshot(ready.snapshot, includeTracks = true).flatMap(_ => syncChromeAutoHide)
            }
            .handleErrorWith { error =>
              val message = playbackFailureMessage(error, loadErrors)
              logDebug(s"player prepare failed for ${item.name}: $message") *>
                showPlaybackProblem(item.id, loadRequestId, message)
            }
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

        (
          current.copy(
            playback = displaySnapshot,
            playbackProblem = None,
            pendingSeek = nextPending
          ),
          displaySnapshot
        )
    }.flatMap { mergedSnapshot =>
      val powerState = PlaybackPowerState(playing = mergedSnapshot.active, paused = mergedSnapshot.paused)
      syncPlaybackPowerState(powerState) *>
        (if includeTracks then
           menuState.update(_.copy(audioTracks = mergedSnapshot.audioTracks, subtitleTracks = mergedSnapshot.subtitleTracks))
         else IO.unit) *>
        IO.pure(mergedSnapshot)
    }
