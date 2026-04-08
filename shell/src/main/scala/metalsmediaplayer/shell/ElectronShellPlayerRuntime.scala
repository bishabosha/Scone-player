package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object ElectronShellPlayerRuntime:
  trait Support:
    def emptyPlaybackSnapshot: PlaybackSnapshot
    def sourceTarget(item: SourceItem): (String, String)
    def mediaOptions(item: SourceItem): List[String]
    def subtitleUris(item: SourceItem): List[String]
    def parseTrackId(trackId: String, prefix: String): Option[Int]
    def clampTorrentTargetSeconds(targetSeconds: Double, duration: Double): Double
    def prioritizeTorrentSeek(
        session: TorrentSession,
        fileIndex: Int,
        targetSeconds: Double,
        duration: Double
    ): IO[Unit]
    def decodePlaybackSnapshotJson(raw: String): IO[PlaybackSnapshot]
    def decodePlayerPrepareRequest(raw: String): IO[PlayerPrepareRequest]
    def decodeSubtitleCandidate(raw: String): IO[SubtitleCandidate]

  trait Context:
    val support: Support
    val nativeAddon: NativePlayerAddon
    val sessions: Ref[IO, Map[String, TorrentSession]]

    def mainWindow: Option[js.Dynamic]
    def attachedWindow: Option[js.Dynamic]
    def setAttachedWindow(value: Option[js.Dynamic]): Unit
    def attachedListeners: List[() => Unit]
    def setAttachedListeners(value: List[() => Unit]): Unit
    def currentPlayerItem: Option[SourceItem]
    def setCurrentPlayerItem(value: Option[SourceItem]): Unit
    def currentPlayerLoadRequestId: Option[Long]
    def setCurrentPlayerLoadRequestId(value: Option[Long]): Unit

    def enqueueCallback(effect: IO[Unit]): Unit
    def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit]
    def shellDebug(message: String): IO[Unit]
    def errorText(error: Throwable): String

    import support.*

    def clearCurrentPlayerSession(): Unit =
      setCurrentPlayerItem(None)
      setCurrentPlayerLoadRequestId(None)

    def withMainWindow[A](label: String)(use: js.Dynamic => A): IO[A] =
      IO.fromOption(mainWindow)(new RuntimeException(s"$label requires an open application window.")).map(use)

    def clearAttachedListeners(): Unit =
      attachedListeners.foreach(_.apply())
      setAttachedListeners(Nil)

    def syncNativePlayerToHost(): Unit =
      try nativeAddon.syncToHost()
      catch case _: Throwable => ()

    def bindNativeWindowEvent(window: js.Dynamic, eventName: String, afterSync: IO[Unit] = IO.unit): Unit =
      val listener =
        js.Any
          .fromFunction0(() => {
            syncNativePlayerToHost()
            enqueueCallback(afterSync)
          })
          .asInstanceOf[js.Function0[Unit]]
      window.on(eventName, listener)
      setAttachedListeners((() => window.removeListener(eventName, listener)) :: attachedListeners)

    def ensureNativePlayerAttached(window: js.Dynamic): IO[Unit] =
      IO {
        if window == null then
          throw new RuntimeException("A BrowserWindow is required for native playback.")

        val alreadyAttached =
          attachedWindow.exists(current =>
            current.selectDynamic("id").asInstanceOf[Int] == window.selectDynamic("id").asInstanceOf[Int]
          )

        if !alreadyAttached then
          clearAttachedListeners()
          nativeAddon.attach(window.getNativeWindowHandle())
          setAttachedWindow(Some(window))
          bindNativeWindowEvent(window, "resize")
          bindNativeWindowEvent(window, "enter-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
          bindNativeWindowEvent(window, "leave-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
          bindNativeWindowEvent(window, "show")
          syncNativePlayerToHost()
      }

    def withAttachedNativeWindow[A](label: String)(use: js.Dynamic => IO[A]): IO[A] =
      withMainWindow(label)(identity).flatMap(window => ensureNativePlayerAttached(window) *> use(window))

    def decodePlaybackSnapshot(raw: String, window: js.Dynamic): IO[PlaybackSnapshot] =
      decodePlaybackSnapshotJson(raw).map { snapshot =>
        val subtitlesEnabled = snapshot.subtitleTracks.exists(_.selected)

        snapshot.copy(
          fullscreen = window.isFullScreen().asInstanceOf[Boolean],
          subtitleTracks =
            TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = !subtitlesEnabled) ::
              snapshot.subtitleTracks.filterNot(_.id == "subtitle-off"),
          itemId = currentPlayerItem.map(_.id),
          loadRequestId = currentPlayerLoadRequestId
        )
      }

    def attachNativePlayer(window: js.Dynamic): IO[Unit] =
      ensureNativePlayerAttached(window)

    def disposeNativePlayer: IO[Unit] =
      IO {
        clearAttachedListeners()
        setAttachedWindow(None)
        clearCurrentPlayerSession()
        nativeAddon.dispose()
      }.void

    def setNativePlayerVisible(visible: Boolean): IO[Unit] =
      withAttachedNativeWindow("Setting native player visibility") { _ =>
        IO {
          if visible then syncNativePlayerToHost()
          nativeAddon.setVisible(visible)
        }.void
      }

    def prepareSnapshot(window: js.Dynamic, item: SourceItem): IO[PlaybackSnapshot] =
      decodePlaybackSnapshot(nativeAddon.snapshot(true), window).flatTap { snapshot =>
        if snapshot.loaded then IO.unit
        else shellDebug(s"native prepare snapshot not yet loaded for ${item.name}; normalizing initial playback state")
      }.map(
        _.copy(
          active = true,
          loaded = true,
          currentTime = 0d,
          duration = 0d,
          paused = false,
          ended = false,
          buffered = 0d,
          audioTracks = Nil,
          subtitleTracks = List(TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = true))
        )
      )

    def prepareNativeItem(raw: String): IO[PlayerReadyAck] =
      decodePlayerPrepareRequest(raw).flatMap { request =>
        val item = request.item
        withAttachedNativeWindow("Preparing native media") { window =>
          val (targetType, target) = sourceTarget(item)
          val options = mediaOptions(item)
          val subtitles = subtitleUris(item)
          val targetTypeCode = if targetType == "path" then 0 else 1

          IO {
            clearCurrentPlayerSession()
            syncNativePlayerToHost()
            nativeAddon.setVisible(true)
          } *>
            IO {
              nativeAddon.load(
                targetTypeCode,
                target,
                options.toJSArray,
                subtitles.toJSArray
              )
            }.handleErrorWith { error =>
              shellDebug(s"native prepare failed item=${item.name}: ${errorText(error)}") *> IO.raiseError(error)
            } *>
            IO {
              setCurrentPlayerItem(Some(item))
              setCurrentPlayerLoadRequestId(Some(request.loadRequestId))
            } *>
            prepareSnapshot(window, item).map { snapshot =>
              PlayerReadyAck(
                attached = true,
                visible = true,
                snapshot = snapshot
              )
            }
        }
      }

    def nativePlayerPlay: IO[Unit] =
      IO(nativeAddon.play()).void

    def nativePlayerPause: IO[Unit] =
      IO(nativeAddon.pause()).void

    def nativePlayerStop: IO[Unit] =
      IO(nativeAddon.stop()).void

    def nativePlayerSeekRelative(deltaSeconds: Double): IO[Unit] =
      IO(nativeAddon.seekRelative(deltaSeconds)).void

    def nativePlayerSetTime(seconds: Double): IO[Unit] =
      IO(nativeAddon.setTime(seconds)).void

    def currentTorrentSelection: IO[Option[(TorrentSession, Int)]] =
      IO(currentPlayerItem.flatMap(item => item.streamSessionId.zip(item.streamIndex).headOption)).flatMap {
        case Some((sessionId, fileIndex)) =>
          sessions.get.map(_.get(sessionId).map(_ -> fileIndex))
        case None => IO.pure(None)
      }

    def prioritizeCurrentTorrentSeek(targetSeconds: Double, duration: Double): IO[Unit] =
      currentTorrentSelection.flatMap {
        case Some((session, fileIndex)) => prioritizeTorrentSeek(session, fileIndex, targetSeconds, duration)
        case None => IO.unit
      }

    def prioritizeCurrentTorrentSeek(targetSeconds: Double): IO[Unit] =
      nativePlayerSnapshot(includeTracks = false).attempt.flatMap {
        case Right(snapshot) => prioritizeCurrentTorrentSeek(targetSeconds, snapshot.duration)
        case Left(_) => IO.unit
      }

    def prioritizeCurrentTorrentRelativeSeek(deltaSeconds: Double): IO[Unit] =
      nativePlayerSnapshot(includeTracks = false).attempt.flatMap {
        case Right(snapshot) =>
          val duration = snapshot.duration
          val targetSeconds = clampTorrentTargetSeconds(snapshot.currentTime + deltaSeconds, duration)
          prioritizeCurrentTorrentSeek(targetSeconds, duration)
        case Left(_) => IO.unit
      }

    def nativePlayerSetVolume(volume: Double): IO[Unit] =
      IO(nativeAddon.setVolume(volume)).void

    def nativePlayerSetMuted(muted: Boolean): IO[Unit] =
      IO(nativeAddon.setMuted(muted)).void

    def nativePlayerSelectAudio(trackId: String): IO[Unit] =
      parseTrackId(trackId, "backend-audio-").fold(IO.unit)(track => IO(nativeAddon.selectAudio(track)).void)

    def nativePlayerSelectSubtitle(trackId: String): IO[Unit] =
      if trackId == "subtitle-off" then IO(nativeAddon.selectSubtitle(-1)).void
      else parseTrackId(trackId, "backend-subtitle-").fold(IO.unit)(track => IO(nativeAddon.selectSubtitle(track)).void)

    def nativePlayerAddSubtitle(raw: String): IO[Unit] =
      decodeSubtitleCandidate(raw).flatMap(candidate =>
        Option(candidate.sourceUrl).filter(_.nonEmpty).fold(IO.unit)(uri => IO(nativeAddon.addSubtitle(uri)).void)
      )

    def emitPlaybackSnapshot(snapshot: PlaybackSnapshot, includeTracks: Boolean): IO[Unit] =
      sendRendererEvent(
        ShellEventEnvelope(
          `type` = "playback",
          playback = Some(snapshot),
          playbackTracksIncluded = Some(includeTracks)
        )
      )

    def nativePlayerSnapshot(includeTracks: Boolean): IO[PlaybackSnapshot] =
      mainWindow match
        case None => IO.pure(emptyPlaybackSnapshot)
        case Some(window) =>
          ensureNativePlayerAttached(window) *> decodePlaybackSnapshot(nativeAddon.snapshot(includeTracks), window)

    def pushPlaybackSnapshot(includeTracks: Boolean = true): IO[PlaybackSnapshot] =
      nativePlayerSnapshot(includeTracks).flatTap(snapshot => emitPlaybackSnapshot(snapshot, includeTracks))

    def playerCommand(
        effect: IO[Unit],
        includeTracks: Boolean = true,
        normalize: PlaybackSnapshot => PlaybackSnapshot = identity
    ): IO[String] =
      (effect *> nativePlayerSnapshot(includeTracks).map(normalize).flatTap { snapshot =>
        emitPlaybackSnapshot(snapshot, includeTracks)
      }.void).as("true")

    def toggleWindowFullscreen: IO[Unit] =
      IO {
        mainWindow.foreach { window =>
          val next = !window.isFullScreen().asInstanceOf[Boolean]
          window.setFullScreen(next)
        }
      }
