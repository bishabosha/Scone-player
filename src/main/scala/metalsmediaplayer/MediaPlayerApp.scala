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
    probes: Map[String, MediaProbe]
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
      notice = Some(Notice("Ready", "Open a file, magnet, or media URL to start a session.")),
      chromeVisible = true,
      lastInteractionAt = System.currentTimeMillis(),
      menuOpen = None,
      dropActive = false,
      probes = Map.empty
    )

object MediaPlayerApp extends IOWebApp:
  private val playerVideoId = "player-video"
  private val playerShellId = "player-shell"

  private final class Controller(
      state: SignallingRef[IO, AppState],
      hlsRef: Ref[IO, Option[Hls]],
      dispatcher: Dispatcher[IO]
  ):
    private def nowMillis: IO[Long] = IO.realTime.map(_.toMillis)

    def signal = state

    def start: Resource[IO, Unit] =
      for
        _ <- ShellBridge.subscribe(dispatcher)(handleShellEvent)
        _ <- Resource.eval(ShellBridge.rendererReady)
        _ <- Resource.eval(ShellBridge.consumePendingLaunches.flatMap(handleResponse(_, autoPlay = true)))
        _ <- playbackLoop.compile.drain.background
        _ <- chromeLoop.compile.drain.background
      yield ()

    def noteInteraction: IO[Unit] =
      nowMillis.flatMap { now =>
        state.update(_.copy(chromeVisible = true, lastInteractionAt = now))
      }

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

    def openMediaFiles: IO[Unit] =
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
          ShellBridge.resolveInput(trimmed).flatMap(handleResponse(_, autoPlay = true)) *>
            state.update(_.copy(urlModalOpen = false, urlDraft = ""))
      }

    def goHome: IO[Unit] =
      pause *> state.update(_.copy(screen = Screen.Home, chromeVisible = true, menuOpen = None))

    def toggleMenu(name: String): IO[Unit] =
      state.update(current =>
        current.copy(menuOpen = if current.menuOpen.contains(name) then None else Some(name), chromeVisible = true)
      )

    def closeMenus: IO[Unit] =
      state.update(_.copy(menuOpen = None))

    def activateItem(item: SourceItem): IO[Unit] =
      for
        _ <- noteInteraction
        _ <- item.streamSessionId.zip(item.streamIndex).traverse_((sessionId, fileIndex) =>
          ShellBridge.selectTorrentFile(sessionId, fileIndex).void
        )
        _ <- state.update(_.copy(activeId = Some(item.id), screen = Screen.Player, menuOpen = None, chromeVisible = true))
        _ <- loadSource(item)
        _ <- ShellBridge.inspect(item).attempt.flatMap {
          case Right(Some(probe)) => state.update(current => current.copy(probes = current.probes.updated(item.id, probe)))
          case _ => IO.unit
        }
      yield ()

    def handlePlaylistSelection(itemId: String): IO[Unit] =
      state.get.flatMap { current =>
        current.playlist.find(_.id == itemId).traverse_(activateItem)
      }

    def togglePlayPause: IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) =>
          if video.paused then play else pause
      }

    def play: IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) => playQuietly(video)
      }

    def pause: IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) => IO(video.pause())
      }

    def seekPercent(percent: Double): IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) =>
          val duration = if video.duration.isNaN() then 0d else video.duration
          if duration <= 0 then IO.unit else IO(video.currentTime = duration * percent.max(0d).min(1d))
      }

    def seekRelative(deltaSeconds: Double): IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) => IO(video.currentTime = math.max(0d, video.currentTime + deltaSeconds))
      }

    def setVolume(value: Double): IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) =>
          val volume = value.max(0d).min(1d)
          IO {
            video.volume = volume
            if volume > 0d then video.muted = false
          }
      }

    def toggleMute: IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) => IO(video.muted = !video.muted)
      }

    def toggleFullscreen: IO[Unit] =
      IO {
        val shell = dom.document.getElementById(playerShellId)
        if dom.document.fullscreenElement != null then dom.document.exitFullscreen()
        else shell.asInstanceOf[js.Dynamic].requestFullscreen()
      }.void

    def selectSubtitle(trackId: String): IO[Unit] =
      hlsRef.get.flatMap {
        case Some(hls) if hls.subtitleTracks.length > 0 && trackId.startsWith("hls-subtitle-") =>
          IO(hls.subtitleTrack = trackId.stripPrefix("hls-subtitle-").toInt)
        case Some(hls) if hls.subtitleTracks.length > 0 && trackId == "subtitle-off" =>
          IO(hls.subtitleTrack = -1)
        case _ =>
          videoElement.flatMap {
            case None => IO.unit
            case Some(video) =>
              IO {
                val tracks = video.textTracks
                val domTracks = dom.document.querySelectorAll(s"#$playerVideoId track")
                (0 until tracks.length).foreach { index =>
                  val textTrack = tracks(index)
                  val domTrack =
                    if index < domTracks.length then domTracks(index).asInstanceOf[dom.html.Element]
                    else null
                  val id =
                    Option(domTrack).flatMap(node => Option(node.getAttribute("data-track-id"))).getOrElse(s"native-subtitle-$index")
                  textTrack.mode =
                    if trackId != "subtitle-off" && id == trackId then dom.TextTrackMode.showing
                    else dom.TextTrackMode.disabled
                }
              }
          }
      } *> refreshPlayback

    def selectAudio(trackId: String): IO[Unit] =
      hlsRef.get.flatMap {
        case Some(hls) if hls.audioTracks.length > 0 && trackId.startsWith("hls-audio-") =>
          IO(hls.audioTrack = trackId.stripPrefix("hls-audio-").toInt)
        case _ =>
          videoElement.flatMap {
            case None => IO.unit
            case Some(video) =>
              IO {
                val dynamicTracks =
                  video.asInstanceOf[js.Dynamic].selectDynamic("audioTracks").asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]].toOption
                dynamicTracks.foreach { tracks =>
                  tracks.zipWithIndex.foreach { case (track, index) =>
                    track.updateDynamic("enabled")(trackId == s"native-audio-$index")
                  }
                }
              }
          }
      } *> refreshPlayback

    def attachSubtitleCandidate(candidate: SubtitleCandidate): IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) =>
          IO {
            val track = dom.document.createElement("track").asInstanceOf[dom.html.Element]
            track.setAttribute("kind", "subtitles")
            track.setAttribute("label", candidate.name)
            track.setAttribute("srclang", candidate.language.getOrElse("und"))
            track.setAttribute("src", candidate.sourceUrl)
            track.setAttribute("data-track-id", candidate.id)
            video.appendChild(track)
          } *> IO.sleep(350.millis) *> selectSubtitle(candidate.id) *>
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
      state.update { current =>
        val notice =
          response.errors.lastOption.map(error => Notice("Some items could not be opened", error))
            .orElse(response.items.headOption.map(_ => Notice("Ready", s"Loaded ${response.items.size} item(s) into the session playlist.")))
            .orElse(current.notice)

        current.copy(
          playlist = current.playlist ++ response.items,
          notice = notice,
          dropActive = false
        )
      } *> (if autoPlay then response.items.headOption.traverse_(activateItem) else IO.unit)

    private def playbackLoop: Stream[IO, Unit] =
      Stream.awakeEvery[IO](250.millis).evalMap(_ => refreshPlayback)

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
      video.play().asInstanceOf[js.UndefOr[js.Promise[Unit]]].toOption match
        case None => IO.unit
        case Some(promise) => IO.fromFuture(IO(promise.toFuture)).attempt.void

    private def videoElement: IO[Option[dom.html.Video]] =
      IO(Option(dom.document.getElementById(playerVideoId)).map(_.asInstanceOf[dom.html.Video]))

    private def destroyCurrentMedia(video: dom.html.Video): IO[Unit] =
      hlsRef.get.flatMap {
        case Some(hls) => IO(hls.destroy()) *> hlsRef.set(None)
        case None => IO.unit
      } *> IO {
        val tracks = dom.document.querySelectorAll(s"#$playerVideoId track")
        (0 until tracks.length).foreach(index => tracks(index).parentNode.removeChild(tracks(index)))
        video.pause()
        video.removeAttribute("src")
        video.load()
      }

    private def loadSource(item: SourceItem): IO[Unit] =
      videoElement.flatMap {
        case None => IO.unit
        case Some(video) =>
          destroyCurrentMedia(video) *> (
            if item.isHls && Hls.isSupported() then loadHls(video, item)
            else IO {
              video.src = item.playbackUrl
              video.load()
            } *> playQuietly(video)
          ) *> refreshPlayback
      }

    private def loadHls(video: dom.html.Video, item: SourceItem): IO[Unit] =
      val xhrSetup = js.Any.fromFunction2((xhr: js.Dynamic, _: js.Any) =>
        item.requestHeaders.foreach { case (name, value) =>
          xhr.setRequestHeader(name, value)
        }
      ).asInstanceOf[js.Function2[js.Dynamic, js.Any, Unit]]

      val config =
        if item.requestHeaders.nonEmpty then js.Dynamic.literal(enableWorker = true, xhrSetup = xhrSetup)
        else js.Dynamic.literal(enableWorker = true)

      hlsRef.set(None) *> IO {
        val hls = new Hls(config)
        dispatcher.unsafeRunAndForget(hlsRef.set(Some(hls)))
        hls.on(
          Hls.Events.selectDynamic("MANIFEST_PARSED").toString,
          js.Any
            .fromFunction2((_: js.Any, _: js.Any) => dispatcher.unsafeRunAndForget(playQuietly(video)))
            .asInstanceOf[js.Function2[js.Any, js.Any, Unit]]
        )
        hls.attachMedia(video)
        hls.loadSource(item.playbackUrl)
      }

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
          video.asInstanceOf[js.Dynamic].selectDynamic("audioTracks").asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]].toOption
            .map(_.zipWithIndex.toList.map { case (track, index) =>
              TrackInfo(
                id = s"native-audio-$index",
                label =
                  Option(track.selectDynamic("label").asInstanceOf[js.UndefOr[String]].toOption).flatten
                    .orElse(Option(track.selectDynamic("language").asInstanceOf[js.UndefOr[String]].toOption).flatten)
                    .getOrElse(s"Audio ${index + 1}"),
                kind = "audio",
                selected = track.selectDynamic("enabled").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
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
          val tracks = video.textTracks
          val domTracks = dom.document.querySelectorAll(s"#$playerVideoId track")
          val nativeTracks = (0 until tracks.length).toList.map { index =>
            val textTrack = tracks(index)
            val domTrack =
              if index < domTracks.length then domTracks(index).asInstanceOf[dom.html.Element]
              else null
            val id =
              Option(domTrack).flatMap(node => Option(node.getAttribute("data-track-id"))).getOrElse(s"native-subtitle-$index")
            TrackInfo(
              id = id,
              label = Option(textTrack.label).filter(_.nonEmpty).getOrElse(s"Subtitle ${index + 1}"),
              kind = "subtitle",
              selected = textTrack.mode == "showing"
            )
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

    private def refreshPlayback: IO[Unit] =
      videoElement.flatMap {
        case None =>
          state.update(_.copy(playback = AppState.emptyPlayback))
        case Some(video) =>
          hlsRef.get.flatMap { activeHls =>
            val snapshot = buildSnapshot(video, activeHls)
            state.update(_.copy(playback = snapshot)) *>
              ShellBridge.setPlaybackState(PlaybackPowerState(playing = snapshot.active, paused = snapshot.paused))
          }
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

  private def activeItem(state: AppState): Option[SourceItem] =
    state.activeId.flatMap(id => state.playlist.find(_.id == id))

  private def currentTorrentStatus(state: AppState): Option[TorrentStatus] =
    activeItem(state).flatMap(_.streamSessionId).flatMap(state.torrentStatuses.get)

  def render: Resource[IO, HtmlElement[IO]] =
    for
      state <- Resource.eval(SignallingRef[IO].of(AppState.initial))
      hlsRef <- Resource.eval(Ref.of[IO, Option[Hls]](None))
      dispatcher <- Dispatcher.parallel[IO]
      controller = Controller(state, hlsRef, dispatcher)
      _ <- controller.start
      root <- div(
        cls <-- state.map { current =>
          List(
            "app-shell",
            if current.screen == Screen.Player then "player-mode" else "",
            if current.screen == Screen.Player && !current.chromeVisible then "cursor-hidden" else ""
          ).filter(_.nonEmpty)
        },
        onMouseMove --> (_.evalMap(_ => controller.noteInteraction).drain),
        onMouseDown --> (_.evalMap(_ => controller.noteInteraction *> controller.closeMenus).drain),
        titleBar(state, controller),
        homeView(state, controller),
        playerView(state, controller),
        noticeView(state),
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
          button(cls := "chip", "Home", onClick(controller.goHome)),
          div(
            cls := "brand",
            strong("Metals Media Player"),
            span(state.map(current => activeItem(current).map(_.name).getOrElse("Torrent-ready desktop playback")))
          )
        ),
        div(
          cls := "titlebar-group toolbar-actions",
          button(cls := "ghost-button", "Open Files", onClick(controller.openMediaFiles)),
          button(cls := "ghost-button", "Open URL", onClick(controller.openUrlModal)),
          button(cls := "ghost-button", "Add Subtitle", onClick(controller.openSubtitleDialog)),
          span(
            cls := "status-pill",
            state.map(current =>
              currentTorrentStatus(current).map(status => s"${status.phase}: ${status.message}").getOrElse("Ready")
            )
          )
        )
      )
    )

  private def homeView(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      hidden <-- state.map(_.screen != Screen.Home),
      cls := "main-grid",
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
      div(cls := "hero-kicker", "Desktop streaming without leaving the window"),
      h1(cls := "hero-title", "Open files. Resolve streams. Play torrents."),
      p(
        cls := "hero-copy",
        "This session-first media player keeps local playback, direct links, HLS streams, and torrent-backed items in one in-app queue."
      ),
      div(
        cls := "hero-actions",
        button(cls := "primary-button", "Browse Media", onClick(controller.openMediaFiles)),
        button(cls := "ghost-button", "Paste a URL", onClick(controller.openUrlModal))
      ),
      div(
        cls <-- state.map(current => List("dropzone", if current.dropActive then "active" else "").filter(_.nonEmpty)),
        strong("Drop media files, torrent files, or subtitle sidecars here"),
        span("Magnets, direct URLs, and extracted web pages can be opened through the URL dialog.")
      )
    )

  private def torrentPanel(state: SignallingRef[IO, AppState]) =
    div(
      cls := "torrent-panel",
      div(cls := "panel-title", "Torrent sessions"),
      div(cls := "panel-subtitle", "Acquisition status stays visible before and during playback."),
      div(
        cls := "torrent-grid",
        children <-- state.map { current =>
          if current.torrentStatuses.isEmpty then
            List(div(cls := "torrent-card", div(cls := "torrent-name", "No active torrents"), div(cls := "torrent-meta", "Open a magnet, .torrent file, or remote .torrent URL to start streaming.")))
          else
            current.torrentStatuses.values.toList.map { status =>
              div(
                cls := "torrent-card",
                div(cls := "torrent-name", status.name.getOrElse(status.sessionId)),
                div(cls := "torrent-meta", s"${status.phase}: ${status.message}"),
                div(
                  cls := "metric-row",
                  span(f"${status.progress * 100}%.0f%% total"),
                  span(f"${status.currentFileProgress * 100}%.0f%% active file")
                ),
                div(
                  cls := "metric-row",
                  span(s"${formatRate(status.downloadSpeed)} down"),
                  span(s"${formatRate(status.uploadSpeed)} up")
                ),
                div(cls := "metric-row", span(s"${status.peers} peers"), span(status.currentFileName.getOrElse("Waiting for file selection")))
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
        div(cls := "panel-title", "Session Playlist"),
        div(cls := "panel-subtitle", state.map(current => s"${current.playlist.size} item(s) loaded"))
      ),
      div(
        cls := "playlist-items",
        children <-- state.map { current =>
          if current.playlist.isEmpty then
            List(div(cls := "playlist-empty", "Nothing loaded yet. Open local files, HLS playlists, direct links, or torrent inputs to populate the session."))
          else
            current.playlist.toList.map { item =>
              button(
                cls <-- state.map(currentState =>
                  List("playlist-item", if currentState.activeId.contains(item.id) then "active" else "").filter(_.nonEmpty)
                ),
                onClick(controller.handlePlaylistSelection(item.id)),
                span(cls := "playlist-item-title", item.name),
                span(cls := "playlist-item-meta", s"${item.sourceType}${item.streamSessionId.fold("")(_ => " • torrent stream")}")
              )
            }
        }
      )
    )

  private def playerView(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      hidden <-- state.map(_.screen != Screen.Player),
      idAttr := playerShellId,
      cls := "player-shell",
      div(
        cls := "player-surface",
        videoTag(
          idAttr := playerVideoId,
          cls := "player-video",
          hidden := false,
          onClick(controller.togglePlayPause)
        )
      ),
      div(
        cls <-- state.map(current => List("player-overlay", if current.chromeVisible then "visible" else "hidden")),
        div(
          cls := "overlay-top",
          div(
            cls := "overlay-card",
            div(cls := "overlay-title", state.map(current => activeItem(current).map(_.name).getOrElse("Nothing selected"))),
            div(
              cls := "overlay-subtitle",
              state.map { current =>
                currentTorrentStatus(current)
                  .map(status => s"${status.phase}: ${status.message}")
                  .orElse(activeItem(current).map(item => s"${item.sourceType} • ${current.playback.audioTracks.size} audio track(s)"))
                  .getOrElse("Pick an item from the playlist to start playback.")
              }
            ),
            div(
              cls := "pill-row",
              children <-- state.map { current =>
                activeItem(current)
                  .flatMap(item => current.probes.get(item.id))
                  .toList
                  .flatMap { probe =>
                    List(
                      span(cls := "pill", probe.formatName.getOrElse("Unknown format")),
                      span(cls := "pill", s"${probe.streams.count(_.codecType.contains("video"))} video stream(s)"),
                      span(cls := "pill", s"${probe.streams.count(_.codecType.contains("audio"))} audio stream(s)")
                    )
                  }
              }
            )
          )
        ),
        div(
          cls := "overlay-bottom",
          timelineCard(state, controller),
          children <-- state.map { current =>
            current.menuOpen match
              case Some("audio") => List(audioMenu(state, controller))
              case Some("subtitles") => List(subtitleMenu(state, controller))
              case _ => Nil
          }
        )
      )
    )

  private def timelineCard(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "timeline-card",
      input.withSelf { self =>
          (
            cls := "scrubber",
            tpe := "range",
            minAttr := "0",
            maxAttr := "1000",
            stepAttr := "1",
          value <-- state.map(current =>
            if current.playback.duration <= 0 then "0"
            else ((current.playback.currentTime / current.playback.duration) * 1000d).toInt.toString
          ),
          onInput --> (_.evalMap(_ =>
            self.value.get.flatMap(value =>
              controller.seekPercent(value.toDoubleOption.getOrElse(0d) / 1000d)
            )
          ).drain)
        )
      },
      div(
        cls := "player-meta-row",
        div(
          cls := "player-cluster",
          button(cls := "icon-button", "Home", onClick(controller.goHome)),
          button(cls := "icon-button", "« 10", onClick(controller.seekRelative(-10))),
          button(cls := "icon-button", "Play", onClick(controller.togglePlayPause)),
          button(cls := "icon-button", "10 »", onClick(controller.seekRelative(10)))
        ),
        div(
          cls := "timeline-times",
          state.map(current => s"${formatTime(current.playback.currentTime)} / ${formatTime(current.playback.duration)}")
        )
      ),
      div(
        cls := "player-meta-row",
        div(
          cls := "player-cluster",
          button(cls := "ghost-button", "Audio", onClick(controller.toggleMenu("audio"))),
          button(cls := "ghost-button", "Subtitles", onClick(controller.toggleMenu("subtitles"))),
          button(cls := "ghost-button", "Add Subtitle", onClick(controller.openSubtitleDialog)),
          button(cls := "ghost-button", "Fullscreen", onClick(controller.toggleFullscreen))
        ),
        div(
          cls := "player-cluster",
          button(cls := "icon-button", "Mute", onClick(controller.toggleMute)),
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

  private def audioMenu(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "floating-menu",
      h4("Audio Tracks"),
      children <-- state.map(_.playback.audioTracks.map { track =>
        button(
          cls := (if track.selected then "menu-item selected" else "menu-item"),
          onClick(controller.selectAudio(track.id) *> controller.closeMenus),
          track.label
        )
      })
    )

  private def subtitleMenu(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls := "floating-menu",
      h4("Subtitle Tracks"),
      children <-- state.map { current =>
        val attachedTracks = current.playback.subtitleTracks.map { track =>
          button(
            cls := (if track.selected then "menu-item selected" else "menu-item"),
            onClick(controller.selectSubtitle(track.id) *> controller.closeMenus),
            track.label
          )
        }
        val candidates = activeItem(current).toList.flatMap(_.subtitleCandidates).map { candidate =>
          button(
            cls := "menu-item",
            onClick(controller.attachSubtitleCandidate(candidate) *> controller.closeMenus),
            s"Load ${candidate.name}"
          )
        }
        attachedTracks ++ candidates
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

  private def urlModal(state: SignallingRef[IO, AppState], controller: Controller) =
    div(
      cls <-- state.map(current => List("modal-shell", if current.urlModalOpen then "visible" else "hidden")),
      div(
        cls := "modal-card",
        h2("Open URL"),
        p("Paste a direct media URL, HLS playlist, magnet link, remote .torrent URL, or a page that needs stream extraction."),
        textArea.withSelf { self =>
          (
            placeholder := "https://example.com/video.m3u8 or magnet:?xt=urn:btih:...",
            value <-- state.map(_.urlDraft),
            onInput --> (_.evalMap(_ => self.value.get.flatMap(controller.setUrlDraft)).drain)
          )
        },
        div(
          cls := "modal-actions",
          button(cls := "ghost-button", "Cancel", onClick(controller.closeUrlModal)),
          button(cls := "primary-button", "Open", onClick(controller.submitUrl))
        )
      )
    )
