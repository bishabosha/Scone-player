package metalsmediaplayer

import calico.*
import calico.html.io.{*, given}
import calico.syntax.*
import cats.effect.{IO, Ref, Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import fs2.Stream
import fs2.concurrent.SignallingRef
import fs2.dom.HtmlElement
import metalsmediaplayer.shared.*
import org.scalajs.dom

import scala.concurrent.duration.DurationInt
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
    probes: Map[String, MediaProbe],
    debugLog: Vector[String]
)

object AppState:
  val emptyPlayback: PlaybackSnapshot =
    PlaybackSnapshot(
      active = false,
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
      probes = Map.empty,
      debugLog = Vector.empty
    )

object MediaPlayerApp extends IOWebApp:
  private val playerVideoId = "player-video"
  private val playerShellId = "player-shell"

  private final class Controller(
      state: SignallingRef[IO, AppState],
      menuState: SignallingRef[IO, MenuSnapshot],
      hlsRef: Ref[IO, Option[Hls]],
      powerStateRef: Ref[IO, Option[PlaybackPowerState]],
      desiredPlayingRef: Ref[IO, Boolean],
      dispatcher: Dispatcher[IO]
  ):
    private val interactionThrottleMillis = 120L
    private val transientNoticeDuration = 3.seconds

    private def nowMillis: IO[Long] = IO.realTime.map(_.toMillis)

    private def logDebug(message: String): IO[Unit] =
      IO {
        val stamp = new js.Date().toISOString().substring(11, 23)
        s"$stamp $message"
      }.flatMap { entry =>
        state.update { current =>
          current.copy(debugLog = (current.debugLog :+ entry).takeRight(12))
        } *> IO(
          dispatcher.unsafeRunAndForget(
            ShellBridge.appendDebugLog(entry).handleErrorWith(_ => IO.unit)
          )
        )
      }

    def signal = state

    private def showNotice(notice: Notice, autoDismissAfter: Option[scala.concurrent.duration.FiniteDuration] = Some(transientNoticeDuration)): IO[Unit] =
      state.update(_.copy(notice = Some(notice), chromeVisible = true)) *>
        autoDismissAfter.traverse_ { delay =>
          (IO.sleep(delay) *> state.update { current =>
            if current.notice.contains(notice) then current.copy(notice = None) else current
          }).start.void
        }

    def start: Resource[IO, Unit] =
      for
        _ <- ShellBridge.subscribe(dispatcher)(handleShellEvent)
        _ <- keyboardShortcuts
        _ <- Resource.eval(ShellBridge.rendererReady)
        _ <- Resource.eval(ShellBridge.setPlayerVisible(false))
        _ <- Resource.eval(ShellBridge.debugLogPath.flatMap(path => logDebug(s"debug log file: $path")))
        _ <- Resource.eval(ShellBridge.consumePendingLaunches.flatMap(handleResponse(_, autoPlay = true)))
        _ <- playbackLoop.compile.drain.background
        _ <- chromeLoop.compile.drain.background
      yield ()

    def noteInteraction: IO[Unit] =
      nowMillis.flatMap { now =>
        state.update { current =>
          val shouldRefreshTimestamp =
            !current.chromeVisible || now - current.lastInteractionAt >= interactionThrottleMillis

          if shouldRefreshTimestamp then current.copy(chromeVisible = true, lastInteractionAt = now)
          else current
        }
      }

    def notePointerActivity: IO[Unit] =
      state.get.flatMap { current =>
        if current.screen == Screen.Player then noteInteraction else IO.unit
      }

    private def hasEditableFocus: IO[Boolean] =
      IO {
        Option(dom.document.activeElement).exists { element =>
          val tag = Option(element.tagName).getOrElse("").toLowerCase
          val editable =
            element.hasAttribute("contenteditable") ||
              element
                .asInstanceOf[js.Dynamic]
                .selectDynamic("isContentEditable")
                .asInstanceOf[js.UndefOr[Boolean]]
                .getOrElse(false)

          editable || tag == "input" || tag == "textarea" || tag == "select"
        }
      }

    private def handleKeyboardShortcut(event: dom.KeyboardEvent): IO[Unit] =
      if event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey then IO.unit
      else
        hasEditableFocus.flatMap { editing =>
          if editing then IO.unit
          else if event.code == "Space" || event.key == " " then
            state.get.flatMap { current =>
              if current.screen == Screen.Player && current.playback.active && !current.urlModalOpen then
                IO(event.preventDefault()) *> noteInteraction *> togglePlayPause
              else IO.unit
            }
          else IO.unit
        }

    private def keyboardShortcuts: Resource[IO, Unit] =
      Resource.make {
        IO {
          val listener: js.Function1[dom.Event, Unit] = event =>
            dispatcher.unsafeRunAndForget(handleKeyboardShortcut(event.asInstanceOf[dom.KeyboardEvent]))

          dom.document.addEventListener("keydown", listener)
          listener
        }
      }(listener => IO(dom.document.removeEventListener("keydown", listener))).void

    private def setUrlModal(open: Boolean): IO[Unit] =
      state.update(_.copy(urlModalOpen = open, menuOpen = None, chromeVisible = true))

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
      state.update(_.copy(notice = None))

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
      logDebug("open media dialog requested") *>
        noteInteraction *> ShellBridge.openMediaDialog.flatMap(handleResponse(_, autoPlay = true))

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
      pause *> ShellBridge.setPlayerVisible(false) *>
        state.update(_.copy(screen = Screen.Home, chromeVisible = true, menuOpen = None)) *>
        menuState.set(MenuSnapshot.empty)

    def openMenu(name: String): IO[Unit] =
      state.get.flatMap { current =>
        val wasAlreadyOpen = current.menuOpen.contains(name)
        val openingTrackMenu = name == "audio" || name == "subtitles"

        state.update(_.copy(menuOpen = Some(name), chromeVisible = true)) *>
          logDebug(s"menu open: $name${if wasAlreadyOpen then " (already open)" else ""}") *>
          (if openingTrackMenu && !wasAlreadyOpen then refreshPlayback(includeTracks = true).start.void else IO.unit)
      }

    def closeMenus: IO[Unit] =
      state.update { current =>
        if current.menuOpen.isDefined then current.copy(menuOpen = None) else current
      }

    def activateItem(item: SourceItem): IO[Unit] =
      for
        _ <- logDebug(s"activate item name=${item.name} type=${item.sourceType} hls=${item.isHls}")
        _ <- noteInteraction
        _ <- item.streamSessionId.zip(item.streamIndex).traverse_((sessionId, fileIndex) =>
          ShellBridge.selectTorrentFile(sessionId, fileIndex).void
        )
        _ <- state.update(_.copy(activeId = Some(item.id), screen = Screen.Player, menuOpen = None, chromeVisible = true))
        _ <- menuState.update(_.copy(subtitleCandidates = item.subtitleCandidates))
        _ <- loadSource(item)
        _ <- ShellBridge.inspect(item).attempt.flatMap {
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
            ) *> state.update(current => current.copy(probes = current.probes.updated(item.id, probe)))
          case _ => IO.unit
        }
      yield ()

    def handlePlaylistSelection(itemId: String): IO[Unit] =
      state.get.flatMap { current =>
        current.playlist.find(_.id == itemId).traverse_(activateItem)
      }

    def togglePlayPause: IO[Unit] =
      state.get.flatMap(current => if current.playback.paused then play else pause)

    def play: IO[Unit] =
      desiredPlayingRef.set(true) *> ShellBridge.playerPlay

    def pause: IO[Unit] =
      desiredPlayingRef.set(false) *> ShellBridge.playerPause

    def seekPercent(percent: Double): IO[Unit] =
      state.get.flatMap { current =>
        val duration = current.playback.duration
        if duration <= 0 then IO.unit
        else ShellBridge.playerSetTime(duration * percent.max(0d).min(1d))
      }

    def seekRelative(deltaSeconds: Double): IO[Unit] =
      ShellBridge.playerSeekRelative(deltaSeconds)

    def setVolume(value: Double): IO[Unit] =
      ShellBridge.playerSetVolume(value.max(0d).min(1d))

    def toggleMute: IO[Unit] =
      state.get.flatMap(current => ShellBridge.playerSetMuted(!current.playback.muted))

    def toggleFullscreen: IO[Unit] =
      ShellBridge.toggleFullscreen

    def selectSubtitle(trackId: String): IO[Unit] =
      logDebug(s"subtitle select requested: $trackId") *>
        ShellBridge.playerSelectSubtitle(trackId) *>
        waitForSubtitleSelection(trackId).flatMap {
          case Some(_) =>
            logDebug(s"subtitle select confirmed: $trackId")
          case None =>
            logDebug(s"subtitle select not confirmed: $trackId") *>
              showNotice(
                Notice(
                  "Subtitle selection didn’t stick",
                  "The native player did not confirm that subtitle track. Try another track or reattach the subtitle file."
                ),
                Some(4.seconds)
              )
        }

    def selectAudio(trackId: String): IO[Unit] =
      ShellBridge.playerSelectAudio(trackId) *> IO.sleep(120.millis) *> refreshPlayback(includeTracks = true)

    def attachSubtitleCandidate(candidate: SubtitleCandidate): IO[Unit] =
      state.get.flatMap { current =>
        val previousTrackIds =
          current.playback.subtitleTracks.iterator.map(_.id).filterNot(_ == "subtitle-off").toSet

        logDebug(s"subtitle attach requested: ${candidate.name}") *>
          ShellBridge.playerAddSubtitle(candidate) *>
          rememberSubtitleCandidate(candidate) *>
          waitForSubtitleTrack(previousTrackIds, candidate).flatMap {
            case Some(track) =>
              logDebug(s"subtitle attach discovered track=${track.id} label=${track.label}") *>
                selectSubtitle(track.id)
            case None =>
              refreshPlayback() *>
                logDebug(s"subtitle attach pending: ${candidate.name}") *>
                showNotice(
                  Notice(
                    "Subtitle attached",
                    s"${candidate.name} was added. If it does not appear selected yet, reopen the subtitle menu in a moment."
                  ),
                  Some(4.seconds)
                )
          }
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

    private def playbackLoop: Stream[IO, Unit] =
      Stream.repeatEval {
        state.get.flatMap { current =>
          val interval =
            if current.menuOpen.isDefined then 900.millis
            else if current.chromeVisible || current.urlModalOpen then 650.millis
            else 350.millis

          refreshPlayback() *> IO.sleep(interval)
        }
      }

    private def chromeLoop: Stream[IO, Unit] =
      Stream.awakeEvery[IO](500.millis).evalMap { _ =>
        state.get.flatMap { current =>
          val shouldHide =
            current.screen == Screen.Player &&
              current.playback.active &&
              !current.playback.paused &&
              current.menuOpen.isEmpty &&
              !current.urlModalOpen &&
              System.currentTimeMillis() - current.lastInteractionAt > 2600L

          if shouldHide && current.chromeVisible then state.update(_.copy(chromeVisible = false))
          else IO.unit
        }
      }

    private def playQuietly(video: dom.html.Video): IO[Unit] =
      logDebug(
        s"play requested src=${Option(video.currentSrc).getOrElse("")} readyState=${video.readyState} networkState=${video.networkState}"
      ) *> {
        video.play().asInstanceOf[js.UndefOr[js.Promise[Unit]]].toOption match
          case None => logDebug("play returned no promise")
          case Some(promise) =>
            IO.fromFuture(IO(promise.toFuture)).attempt.flatMap {
              case Right(_) =>
                logDebug(s"play resolved currentSrc=${Option(video.currentSrc).getOrElse("")} paused=${video.paused}")
              case Left(error) =>
                val message = Option(error.getMessage).filter(_.nonEmpty).getOrElse(error.toString)
                desiredPlayingRef.get.flatMap { desired =>
                  logDebug(s"play rejected: $message") *>
                    (if !desired && message.contains("interrupted by a call to pause") then IO.unit
                     else
                       showNotice(
                         Notice(
                           "Playback failed",
                           Option(error.getMessage)
                             .filter(_.nonEmpty)
                             .getOrElse(
                               "Chromium rejected playback. The media may be unsupported or autoplay may have been blocked."
                             )
                         ),
                         None
                       ))
                }
            }
      }

    private def videoElement: IO[Option[dom.html.Video]] =
      IO(Option(dom.document.getElementById(playerVideoId)).map(_.asInstanceOf[dom.html.Video]))

    private def syncPlaybackPowerState(next: PlaybackPowerState): IO[Unit] =
      powerStateRef.modify { current =>
        if current.contains(next) then (current, false)
        else (Some(next), true)
      }.flatMap { changed =>
        if changed then ShellBridge.setPlaybackState(next) else IO.unit
      }

    private def mediaErrorMessage(video: dom.html.Video): String =
      Option(video.error) match
        case Some(error) =>
          error.code match
            case 1 => "Playback was aborted before the media could start."
            case 2 => "A network error interrupted media loading."
            case 3 => "Chromium could not decode this media. The codec or container is likely unsupported."
            case 4 => "Chromium does not support this media source."
            case _ => "The media element reported an unknown playback error."
        case None => "The media element failed without exposing a detailed browser error."

    private def reportVideoError(video: dom.html.Video): IO[Unit] =
      logDebug(
        s"media error code=${Option(video.error).map(_.code).getOrElse(0)} src=${Option(video.currentSrc).getOrElse("")}"
      ) *> showNotice(Notice("Playback failed", s"${mediaErrorMessage(video)} Source: ${video.currentSrc}"), None)

    private def shouldRetryPlay(video: dom.html.Video): Boolean =
      video.paused || video.ended

    private def isSubtitleSelected(snapshot: PlaybackSnapshot, trackId: String): Boolean =
      snapshot.subtitleTracks.exists(track => track.id == trackId && track.selected)

    private def firstNewSubtitleTrack(
        snapshot: PlaybackSnapshot,
        previousTrackIds: Set[String],
        candidate: SubtitleCandidate
    ): Option[TrackInfo] =
      val available = snapshot.subtitleTracks.filterNot(_.id == "subtitle-off")
      available.find(track => !previousTrackIds.contains(track.id))
        .orElse(available.find(track => track.label.equalsIgnoreCase(candidate.name)))
        .orElse(available.lastOption)

    private def waitForSubtitleSelection(
        trackId: String,
        attempts: Int = 10,
        delay: scala.concurrent.duration.FiniteDuration = 140.millis
    ): IO[Option[PlaybackSnapshot]] =
      refreshPlaybackSnapshot(includeTracks = true).flatMap { snapshot =>
        if isSubtitleSelected(snapshot, trackId) then IO.pure(Some(snapshot))
        else if attempts <= 1 then IO.pure(None)
        else IO.sleep(delay) *> waitForSubtitleSelection(trackId, attempts - 1, delay)
      }

    private def waitForSubtitleTrack(
        previousTrackIds: Set[String],
        candidate: SubtitleCandidate,
        attempts: Int = 12,
        delay: scala.concurrent.duration.FiniteDuration = 180.millis
    ): IO[Option[TrackInfo]] =
      refreshPlaybackSnapshot(includeTracks = true).flatMap { snapshot =>
        firstNewSubtitleTrack(snapshot, previousTrackIds, candidate) match
          case Some(track) => IO.pure(Some(track))
          case None if attempts <= 1 => IO.pure(None)
          case None => IO.sleep(delay) *> waitForSubtitleTrack(previousTrackIds, candidate, attempts - 1, delay)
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

    private def installPlaybackHooks(video: dom.html.Video): IO[Unit] =
      IO {
        val retryPlay =
          js.Any
            .fromFunction1((event: dom.Event) =>
              dispatcher.unsafeRunAndForget(
                desiredPlayingRef.get.flatMap { desiredPlaying =>
                  ensureNativeAudioTrack(video) *>
                    logDebug(
                      s"${event.`type`} event readyState=${video.readyState} networkState=${video.networkState} " +
                        s"size=${video.videoWidth}x${video.videoHeight} duration=${video.duration} " +
                        s"audioTracks=${describeNativeAudioTracks(video)}"
                    ) *> (if desiredPlaying && shouldRetryPlay(video) then playQuietly(video) else IO.unit)
                }
              )
            )
            .asInstanceOf[js.Function1[dom.Event, Unit]]
        val logOnly =
          js.Any
            .fromFunction1((event: dom.Event) =>
              dispatcher.unsafeRunAndForget(
                logDebug(
                  s"${event.`type`} event currentTime=${video.currentTime} paused=${video.paused} " +
                    s"ended=${video.ended} size=${video.videoWidth}x${video.videoHeight} " +
                    s"audioTracks=${describeNativeAudioTracks(video)}"
                )
              )
            )
            .asInstanceOf[js.Function1[dom.Event, Unit]]
        val endedHandler =
          js.Any
            .fromFunction1((event: dom.Event) =>
              dispatcher.unsafeRunAndForget(
                desiredPlayingRef.set(false) *>
                  logDebug(
                    s"${event.`type`} event currentTime=${video.currentTime} paused=${video.paused} " +
                      s"ended=${video.ended} size=${video.videoWidth}x${video.videoHeight} " +
                      s"audioTracks=${describeNativeAudioTracks(video)}"
                  )
              )
            )
            .asInstanceOf[js.Function1[dom.Event, Unit]]
        val reportError =
          js.Any
            .fromFunction1((_: dom.Event) => dispatcher.unsafeRunAndForget(reportVideoError(video)))
            .asInstanceOf[js.Function1[dom.Event, Unit]]

        video.onloadedmetadata = retryPlay
        video.onloadeddata = logOnly
        video.oncanplay = retryPlay
        video.onplaying = logOnly
        video.onpause = logOnly
        video.onwaiting = logOnly
        video.onstalled = logOnly
        video.onseeking = logOnly
        video.onseeked = logOnly
        video.onended = endedHandler
        video.asInstanceOf[js.Dynamic].updateDynamic("onerror")(reportError)
      }

    private def destroyCurrentMedia(video: dom.html.Video): IO[Unit] =
      hlsRef.get.flatMap {
        case Some(hls) => IO(hls.destroy()) *> hlsRef.set(None)
        case None => IO.unit
      } *> IO {
        video.onloadedmetadata = null
        video.onloadeddata = null
        video.oncanplay = null
        video.onplaying = null
        video.onpause = null
        video.onwaiting = null
        video.onstalled = null
        video.onseeking = null
        video.onseeked = null
        video.onended = null
        video.asInstanceOf[js.Dynamic].updateDynamic("onerror")(null)
        val tracks = dom.document.querySelectorAll(s"#$playerVideoId track")
        (0 until tracks.length).foreach(index => tracks(index).parentNode.removeChild(tracks(index)))
        video.pause()
        video.removeAttribute("src")
        video.load()
      }

    private def loadSource(item: SourceItem): IO[Unit] =
      desiredPlayingRef.set(true) *>
        logDebug(
          s"load source type=${item.sourceType} path=${item.path.getOrElse("-")} playbackUrl=${item.playbackUrl.take(180)}"
        ) *> ShellBridge.setPlayerVisible(true) *> ShellBridge.loadPlayerItem(item) *> IO.sleep(120.millis) *> refreshPlayback(includeTracks = true)

    private def loadHls(video: dom.html.Video, item: SourceItem): IO[Unit] =
      val compatibilityHls = item.sourceType == "local-compat-hls"
      val xhrSetup = js.Any.fromFunction2((xhr: js.Dynamic, _: js.Any) =>
        item.requestHeaders.foreach { case (name, value) =>
          xhr.setRequestHeader(name, value)
        }
      ).asInstanceOf[js.Function2[js.Dynamic, js.Any, Unit]]

      val config = js.Dynamic.literal(enableWorker = true)
      if item.requestHeaders.nonEmpty then config.updateDynamic("xhrSetup")(xhrSetup)
      if compatibilityHls then
        config.updateDynamic("autoStartLoad")(false)
        config.updateDynamic("startPosition")(0d)
        config.updateDynamic("lowLatencyMode")(false)
        config.updateDynamic("liveSyncMode")("buffered")
        config.updateDynamic("liveSyncDurationCount")(10)
        config.updateDynamic("liveMaxLatencyDurationCount")(Double.PositiveInfinity)
        config.updateDynamic("maxBufferLength")(120d)
        config.updateDynamic("backBufferLength")(90d)

      hlsRef.set(None) *> IO {
        val hls = new Hls(config)
        dispatcher.unsafeRunAndForget(hlsRef.set(Some(hls)))
        hls.on(
          Hls.Events.selectDynamic("MANIFEST_PARSED").toString,
          js.Any
            .fromFunction2((_: js.Any, _: js.Any) =>
              dispatcher.unsafeRunAndForget(
                (if compatibilityHls then
                   logDebug("compatibility hls manifest parsed; forcing start at 0") *>
                     IO {
                       hls.startLoad(0d)
                       video.currentTime = 0d
                     }
                 else IO.unit) *> playQuietly(video)
              )
            )
            .asInstanceOf[js.Function2[js.Any, js.Any, Unit]]
        )
        hls.attachMedia(video)
        hls.loadSource(item.playbackUrl)
      }

    private def setTextTrackMode(textTrack: dom.TextTrack, mode: String): Unit =
      try textTrack.asInstanceOf[js.Dynamic].updateDynamic("mode")(mode)
      catch case _: Throwable => ()

    private def textTrackFor(domTrack: dom.html.Element): Option[dom.TextTrack] =
      domTrack.asInstanceOf[js.Dynamic].selectDynamic("track").asInstanceOf[js.UndefOr[dom.TextTrack]].toOption

    private def nativeAudioTracks(video: dom.html.Video): Option[js.Array[js.Dynamic]] =
      video.asInstanceOf[js.Dynamic].selectDynamic("audioTracks").asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]].toOption

    private def nativeAudioTrackEnabled(track: js.Dynamic): Boolean =
      track.selectDynamic("enabled").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)

    private def nativeAudioTrackLabel(track: js.Dynamic, index: Int): String =
      Option(track.selectDynamic("label").asInstanceOf[js.UndefOr[String]].toOption)
        .flatten
        .orElse(Option(track.selectDynamic("language").asInstanceOf[js.UndefOr[String]].toOption).flatten)
        .orElse(Option(track.selectDynamic("kind").asInstanceOf[js.UndefOr[String]].toOption).flatten)
        .filter(_.nonEmpty)
        .getOrElse(s"Audio ${index + 1}")

    private def describeNativeAudioTracks(video: dom.html.Video): String =
      nativeAudioTracks(video)
        .map(_.zipWithIndex.toList.map { case (track, index) =>
          s"${index}:${nativeAudioTrackLabel(track, index)}:${if nativeAudioTrackEnabled(track) then "on" else "off"}"
        }.mkString("[", ", ", "]"))
        .getOrElse("[]")

    private def ensureNativeAudioTrack(video: dom.html.Video): IO[Unit] =
      IO {
        nativeAudioTracks(video).foreach { tracks =>
          val indexedTracks = tracks.zipWithIndex.toList
          if indexedTracks.nonEmpty && indexedTracks.forall((track, _) => !nativeAudioTrackEnabled(track)) then
            val preferred =
              indexedTracks.find { case (track, _) =>
                track.selectDynamic("default").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
              }.orElse(indexedTracks.headOption)

            preferred.foreach { case (track, _) =>
              track.updateDynamic("enabled")(true)
            }
        }
      }

    private def readTextTrackLabel(textTrack: dom.TextTrack, fallback: String): String =
      try Option(textTrack.label).filter(_.nonEmpty).getOrElse(fallback)
      catch case _: Throwable => fallback

    private def isTextTrackShowing(textTrack: dom.TextTrack): Boolean =
      try textTrack.asInstanceOf[js.Dynamic].selectDynamic("mode").asInstanceOf[String] == dom.TextTrackMode.showing
      catch case _: Throwable => false

    private def buildSnapshot(video: dom.html.Video, activeHls: Option[Hls]): PlaybackSnapshot =
      val audioTracks =
        activeHls.filter(_.audioTracks.length > 0).map { hls =>
          hls.audioTracks.zipWithIndex.toList.map { case (track, index) =>
            TrackInfo(
              id = s"hls-audio-$index",
              label = Option(track.selectDynamic("name").asInstanceOf[js.UndefOr[String]].toOption)
                .flatten
                .orElse(Option(track.selectDynamic("lang").asInstanceOf[js.UndefOr[String]].toOption).flatten)
                .getOrElse(s"Audio ${index + 1}"),
              kind = "audio",
              selected = hls.audioTrack == index
            )
          }
        }.getOrElse {
          nativeAudioTracks(video)
            .map(_.zipWithIndex.toList.map { case (track, index) =>
              TrackInfo(
                id = s"native-audio-$index",
                label = nativeAudioTrackLabel(track, index),
                kind = "audio",
                selected = nativeAudioTrackEnabled(track)
              )
            })
            .getOrElse(Nil)
        }

      val subtitleTracks =
        activeHls.filter(_.subtitleTracks.length > 0).map { hls =>
          TrackInfo("subtitle-off", "Subtitles Off", "subtitle", hls.subtitleTrack == -1) ::
            hls.subtitleTracks.zipWithIndex.toList.map { case (track, index) =>
              TrackInfo(
                id = s"hls-subtitle-$index",
                label =
                  Option(track.selectDynamic("name").asInstanceOf[js.UndefOr[String]].toOption).flatten
                    .orElse(Option(track.selectDynamic("lang").asInstanceOf[js.UndefOr[String]].toOption).flatten)
                    .getOrElse(s"Subtitle ${index + 1}"),
                kind = "subtitle",
                selected = hls.subtitleTrack == index
              )
            }
        }.getOrElse {
          val domTracks = dom.document.querySelectorAll(s"#$playerVideoId track")
          val nativeTracks = (0 until domTracks.length).toList.flatMap { index =>
            val domTrack = domTracks(index).asInstanceOf[dom.html.Element]
            textTrackFor(domTrack).map { textTrack =>
              val id =
                Option(domTrack).flatMap(node => Option(node.getAttribute("data-track-id"))).getOrElse(s"native-subtitle-$index")
              TrackInfo(
                id = id,
                label = readTextTrackLabel(textTrack, s"Subtitle ${index + 1}"),
                kind = "subtitle",
                selected = isTextTrackShowing(textTrack)
              )
            }
          }
          TrackInfo("subtitle-off", "Subtitles Off", "subtitle", nativeTracks.forall(!_.selected)) :: nativeTracks
        }

      val buffered =
        if video.duration.isNaN() || video.duration <= 0 || video.buffered.length == 0 then 0d
        else (0 until video.buffered.length).map(video.buffered.end).max / video.duration

      PlaybackSnapshot(
        active = video.currentSrc.nonEmpty,
        currentTime = if video.currentTime.isNaN() then 0d else video.currentTime,
        duration = if video.duration.isNaN() then 0d else video.duration,
        paused = video.paused,
        muted = video.muted,
        volume = video.volume,
        seekable = video.seekable.length > 0,
        fullscreen = dom.document.fullscreenElement != null,
        ended = video.ended,
        buffered = buffered,
        audioTracks = audioTracks,
        subtitleTracks = subtitleTracks
      )

    private def mergeSnapshotTracks(current: PlaybackSnapshot, snapshot: PlaybackSnapshot, includeTracks: Boolean): PlaybackSnapshot =
      if includeTracks then snapshot
      else
        snapshot.copy(
          audioTracks = if snapshot.audioTracks.nonEmpty then snapshot.audioTracks else current.audioTracks,
          subtitleTracks = if snapshot.subtitleTracks.nonEmpty then snapshot.subtitleTracks else current.subtitleTracks
        )

    private def syncPlaybackSnapshot(snapshot: PlaybackSnapshot, includeTracks: Boolean): IO[PlaybackSnapshot] =
      state.modify { current =>
        val mergedSnapshot = mergeSnapshotTracks(current.playback, snapshot, includeTracks)
        (current.copy(playback = mergedSnapshot), mergedSnapshot)
      }.flatMap { mergedSnapshot =>
        val powerState = PlaybackPowerState(playing = mergedSnapshot.active, paused = mergedSnapshot.paused)
        syncPlaybackPowerState(powerState) *>
          (if includeTracks then
             menuState.update(_.copy(audioTracks = mergedSnapshot.audioTracks, subtitleTracks = mergedSnapshot.subtitleTracks))
           else IO.unit) *>
          IO.pure(mergedSnapshot)
      }

    private def refreshPlaybackSnapshot(includeTracks: Boolean = false): IO[PlaybackSnapshot] =
      ShellBridge.playerSnapshot(includeTracks).attempt.flatMap {
        case Left(_) =>
          state.update(_.copy(playback = AppState.emptyPlayback)) *>
            syncPlaybackPowerState(PlaybackPowerState(playing = false, paused = true)) *>
            IO.pure(AppState.emptyPlayback)
        case Right(snapshot) =>
          syncPlaybackSnapshot(snapshot, includeTracks)
      }

    private def refreshPlayback(includeTracks: Boolean = false): IO[Unit] =
      refreshPlaybackSnapshot(includeTracks).void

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

  private def clampProgress(value: Double): Double =
    value.max(0d).min(1d)

  private def timelinePlayedProgress(state: AppState): Double =
    if state.playback.duration <= 0 then 0d
    else clampProgress(state.playback.currentTime / state.playback.duration)

  private def activeItem(state: AppState): Option[SourceItem] =
    state.activeId.flatMap(id => state.playlist.find(_.id == id))

  private def currentTorrentStatus(state: AppState): Option[TorrentStatus] =
    activeItem(state).flatMap(_.streamSessionId).flatMap(state.torrentStatuses.get)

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
      menuState <- Resource.eval(SignallingRef[IO].of(MenuSnapshot.empty))
      hlsRef <- Resource.eval(Ref.of[IO, Option[Hls]](None))
      powerStateRef <- Resource.eval(Ref.of[IO, Option[PlaybackPowerState]](None))
      desiredPlayingRef <- Resource.eval(Ref.of[IO, Boolean](false))
      dispatcher <- Dispatcher.parallel[IO]
      controller = Controller(state, menuState, hlsRef, powerStateRef, desiredPlayingRef, dispatcher)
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
        homeView(state, controller),
        playerView(state, menuState, controller),
        noticeView(state),
        debugConsole(state, controller),
        urlModal(state, controller)
      )
    yield root.asInstanceOf[HtmlElement[IO]]

  private def titleBar(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current =>
        List("titlebar", if current.screen == Screen.Home || current.chromeVisible then "visible" else "hidden")
      ),
      div(
        cls := "titlebar-inner",
        div(
          cls := "titlebar-group",
          button(
            cls := "icon-button toolbar-icon-button",
            onClick(controller.goHome),
            span(cls := "icon-glyph icon-home"),
            span(cls := "sr-only", "Home")
          ),
          div(
            cls := "brand",
            strong("Metals Media")
          )
        ),
        div(
          cls := "titlebar-group toolbar-actions",
          button(
            cls := "icon-button toolbar-icon-button",
            onClick(controller.openMediaFiles),
            span(cls := "icon-glyph icon-folder"),
            span(cls := "sr-only", "Open Files")
          ),
          button(
            cls := "icon-button toolbar-icon-button",
            onClick(controller.openUrlModal),
            span(cls := "icon-glyph icon-link"),
            span(cls := "sr-only", "Open URL")
          ),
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

  private def homeView(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current => List("main-grid", if current.screen == Screen.Home then "screen-visible" else "screen-hidden")),
      div(
        cls := "home-columns",
        heroPanel(state, controller),
        torrentPanel(state)
      ),
      playlistPanel(state, controller)
    )

  private def heroPanel(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current =>
        List("hero-panel", if current.dropActive then "dropzone-active" else "").filter(_.nonEmpty)
      ),
      onDragEnter --> (_.evalMap(_ => controller.setDropActive(true) *> controller.noteInteraction).drain),
      onDragOver --> (_.evalMap(event => IO(event.preventDefault) *> controller.setDropActive(true)).drain),
      onDragLeave --> (_.evalMap(_ => controller.setDropActive(false)).drain),
      onDrop --> (_.evalMap { event =>
        val files = event.asInstanceOf[js.Dynamic].dataTransfer.files.asInstanceOf[js.Array[js.Dynamic]].toList
        val paths = files.flatMap(file => file.selectDynamic("path").asInstanceOf[js.UndefOr[String]].toOption)
        IO(event.preventDefault) *> controller.setDropActive(false) *> controller.handleDroppedFiles(paths)
      }.drain),
      div(
        cls := "hero-header",
        h1(cls := "hero-title", "Play."),
        div(cls := "hero-badge", state.map(current => s"${current.playlist.size} queued"))
      ),
      div(
        cls := "quick-action-grid",
        button(
          cls := "quick-action-card",
          onClick(controller.openMediaFiles),
          span(cls := "quick-action-icon icon-glyph icon-folder"),
          div(cls := "quick-action-label", "Files")
        ),
        button(
          cls := "quick-action-card",
          onClick(controller.openUrlModal),
          span(cls := "quick-action-icon icon-glyph icon-link"),
          div(cls := "quick-action-label", "URL")
        )
      ),
      div(
        cls <-- state.map(current => List("dropzone", if current.dropActive then "active" else "").filter(_.nonEmpty)),
        strong("Drop Files")
      )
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

  private def playlistPanel(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "playlist-panel",
      div(
        cls := "panel-header",
        div(cls := "panel-title", "Queue"),
        div(cls := "panel-subtitle", state.map(current => s"${current.playlist.size}"))
      ),
      div(
        cls := "playlist-items",
        children <-- state.map { current =>
          if current.playlist.isEmpty then
            List(div(cls := "playlist-empty", "Open files or a URL."))
          else
            current.playlist.toList.map { item =>
              button(
                cls <-- state.map(currentState =>
                  List("playlist-item", if currentState.activeId.contains(item.id) then "active" else "").filter(_.nonEmpty)
                ),
                onClick(controller.handlePlaylistSelection(item.id)),
                span(cls := "playlist-item-title", item.name)
              )
            }
        }
      )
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
                      .orElse(Some(s"${item.sourceType} • ${current.playback.audioTracks.size} audio track(s)"))
                  ))
                  .getOrElse("Pick an item from the playlist to start playback.")
              }
            )
          )
        ),
        div(
          cls := "overlay-bottom",
          timelineCard(state, controller),
          audioMenu(state, menuState, controller),
          subtitleMenu(state, menuState, controller)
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
              if current.playback.duration <= 0 then "0"
              else (timelinePlayedProgress(current) * 1000d).toInt.toString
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
          cls := "timeline-status",
          span(
            cls := "timeline-times",
            state.map { current =>
              val torrentHint =
                currentTorrentStatus(current)
                  .filter(_.availableRanges.nonEmpty)
                  .map(status => f" • ${status.availableRanges.map(_.end).maxOption.getOrElse(0d) * 100d}%.0f%% ready")
                  .getOrElse("")

              s"${formatTime(current.playback.currentTime)} / ${formatTime(current.playback.duration)}$torrentHint"
            }
          )
        ),
        div(
          cls := "player-cluster player-cluster-tools",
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
          onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.selectAudio(track.id) *> controller.closeMenus).drain),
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
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.openSubtitleDialog *> controller.closeMenus).drain),
            "Load Subtitle…"
          )
        val attachedTracks = current.subtitleTracks.map { track =>
          button(
            cls := (if track.selected then "menu-item selected" else "menu-item"),
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.selectSubtitle(track.id) *> controller.closeMenus).drain),
            track.label
          )
        }
        val candidates = current.subtitleCandidates.map { candidate =>
          button(
            cls := "menu-item menu-item-secondary",
            onMouseDown --> (_.evalMap(event => IO(event.stopPropagation) *> controller.attachSubtitleCandidate(candidate) *> controller.closeMenus).drain),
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
      hidden <-- state.map(current => current.debugLog.isEmpty || current.screen == Screen.Player),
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
