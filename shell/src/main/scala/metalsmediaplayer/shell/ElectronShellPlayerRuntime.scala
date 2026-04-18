package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js

object ElectronShellPlayerRuntime:
  trait Support:
    def emptyPlaybackSnapshot: PlaybackSnapshot
    def clampTorrentTargetSeconds(targetSeconds: Double, duration: Double): Double
    def prioritizeTorrentSeek(
        session: TorrentSession,
        fileIndex: Int,
        targetSeconds: Double,
        duration: Double
    ): IO[Unit]
    def decodePlayerPrepareRequest(raw: String): IO[PlayerPrepareRequest]
    def decodeSubtitleCandidate(raw: String): IO[SubtitleCandidate]

  trait Context:
    val support: Support
    val sessions: Ref[IO, Map[String, TorrentSession]]
    val availablePlayerPlugins: Vector[ElectronShellPlayerPlugins.PlayerPlugin]
    val availablePlayerPluginLoadErrors: Vector[String]

    def mainWindow: Option[js.Dynamic]
    def attachedWindow: Option[js.Dynamic]
    def setAttachedWindow(value: Option[js.Dynamic]): Unit
    def attachedPlayerPluginId: Option[String]
    def setAttachedPlayerPluginId(value: Option[String]): Unit
    def attachedListeners: List[() => Unit]
    def setAttachedListeners(value: List[() => Unit]): Unit
    def activePlayerPluginId: Option[String]
    def setActivePlayerPluginId(value: Option[String]): Unit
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

    def playerPluginById(pluginId: String): Option[ElectronShellPlayerPlugins.PlayerPlugin] =
      availablePlayerPlugins.find(_.descriptor.id == pluginId)

    def defaultPlayerPlugin: Option[ElectronShellPlayerPlugins.PlayerPlugin] =
      ElectronShellPlayerPlugins.defaultPlugin(availablePlayerPlugins)

    def selectedPlayerPlugin: Option[ElectronShellPlayerPlugins.PlayerPlugin] =
      activePlayerPluginId.flatMap(playerPluginById)
        .orElse(attachedPlayerPluginId.flatMap(playerPluginById))
        .orElse(defaultPlayerPlugin)

    def currentAttachedPlayerPlugin: Option[ElectronShellPlayerPlugins.PlayerPlugin] =
      attachedPlayerPluginId.flatMap(playerPluginById)

    def resolvePlayerPlugin(
        requestedPluginId: Option[String]
    ): IO[ElectronShellPlayerPlugins.PlayerPlugin] =
      requestedPluginId match
        case Some(pluginId) =>
          IO.fromOption(playerPluginById(pluginId))(
            new RuntimeException(s"Requested player plugin '$pluginId' is not available.")
          )
        case None =>
          IO.fromOption(selectedPlayerPlugin)(
            new RuntimeException("No player plugin is available.")
          )

    def listPlayerPlugins: IO[List[PlayerPluginDescriptor]] =
      IO.pure(availablePlayerPlugins.toList.map(_.descriptor))

    def listPlayerPluginLoadErrors: IO[List[String]] =
      IO.pure(availablePlayerPluginLoadErrors.toList)

    def clearAttachedListeners(): Unit =
      attachedListeners.foreach(_.apply())
      setAttachedListeners(Nil)

    def disposeAttachedPlugin(clearSession: Boolean = false): IO[Unit] =
      val plugin = currentAttachedPlayerPlugin
      IO {
        clearAttachedListeners()
        setAttachedWindow(None)
        setAttachedPlayerPluginId(None)
        if clearSession then clearCurrentPlayerSession()
      } *> plugin.fold(IO.unit)(_.dispose())

    def syncPlayerToHost(plugin: ElectronShellPlayerPlugins.PlayerPlugin): IO[Unit] =
      plugin.syncToHost().handleErrorWith(_ => IO.unit)

    def bindNativeWindowEvent(
        plugin: ElectronShellPlayerPlugins.PlayerPlugin,
        window: js.Dynamic,
        eventName: String,
        afterSync: IO[Unit] = IO.unit
    ): Unit =
      val listener =
        js.Any
          .fromFunction0(() => enqueueCallback(syncPlayerToHost(plugin) *> afterSync))
          .asInstanceOf[js.Function0[Unit]]

      window.on(eventName, listener)
      setAttachedListeners((() => window.removeListener(eventName, listener)) :: attachedListeners)

    def ensurePlayerAttached(
        plugin: ElectronShellPlayerPlugins.PlayerPlugin,
        window: js.Dynamic
    ): IO[Unit] =
      IO.defer {
        if window == null then
          IO.raiseError(new RuntimeException("A BrowserWindow is required for player attachment."))
        else
          val alreadyAttached =
            attachedPlayerPluginId.contains(plugin.descriptor.id) &&
              attachedWindow.exists(current =>
                current.selectDynamic("id").asInstanceOf[Int] == window.selectDynamic("id").asInstanceOf[Int]
              )

          if alreadyAttached then IO.unit
          else
            val detachPrevious =
              if attachedPlayerPluginId.exists(_ != plugin.descriptor.id) then disposeAttachedPlugin()
              else
                IO {
                  clearAttachedListeners()
                  setAttachedWindow(None)
                  setAttachedPlayerPluginId(None)
                }

            detachPrevious *>
              plugin.attach(window.getNativeWindowHandle()) *>
              IO {
                setAttachedWindow(Some(window))
                setAttachedPlayerPluginId(Some(plugin.descriptor.id))
                bindNativeWindowEvent(plugin, window, "resize")
                bindNativeWindowEvent(plugin, window, "enter-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
                bindNativeWindowEvent(plugin, window, "leave-full-screen", pushPlaybackSnapshot(includeTracks = true).void)
                bindNativeWindowEvent(plugin, window, "show")
              } *>
              syncPlayerToHost(plugin)
      }

    def withMainWindow[A](label: String)(use: js.Dynamic => IO[A]): IO[A] =
      IO.fromOption(mainWindow)(new RuntimeException(s"$label requires an open application window.")).flatMap(use)

    def withAttachedPlayerWindow[A](plugin: ElectronShellPlayerPlugins.PlayerPlugin, label: String)(
        use: js.Dynamic => IO[A]
    ): IO[A] =
      withMainWindow(label)(window => ensurePlayerAttached(plugin, window) *> use(window))

    def withSelectedAttachedPlayer[A](label: String)(
        use: ElectronShellPlayerPlugins.PlayerPlugin => IO[A]
    ): IO[A] =
      IO.fromOption(selectedPlayerPlugin)(new RuntimeException(s"$label requires an available player plugin."))
        .flatMap(plugin => withAttachedPlayerWindow(plugin, label)(_ => use(plugin)))

    def decorateSnapshot(
        plugin: ElectronShellPlayerPlugins.PlayerPlugin,
        snapshot: PlaybackSnapshot,
        window: js.Dynamic
    ): PlaybackSnapshot =
      val subtitlesEnabled = snapshot.subtitleTracks.exists(_.selected)

      snapshot.copy(
        fullscreen = window.isFullScreen().asInstanceOf[Boolean],
        subtitleTracks =
          TrackInfo("subtitle-off", "Subtitles Off", "subtitle", selected = !subtitlesEnabled) ::
            snapshot.subtitleTracks.filterNot(_.id == "subtitle-off"),
        pluginId = Some(plugin.descriptor.id),
        itemId = currentPlayerItem.map(_.id),
        loadRequestId = currentPlayerLoadRequestId
      )

    def prepareSnapshot(
        plugin: ElectronShellPlayerPlugins.PlayerPlugin,
        window: js.Dynamic,
        item: SourceItem,
        loadRequestId: Long
    ): IO[PlaybackSnapshot] =
      plugin.snapshot(includeTracks = true).map(decorateSnapshot(plugin, _, window)).flatTap { snapshot =>
        if snapshot.loaded then IO.unit
        else shellDebug(s"player prepare snapshot not yet loaded for ${item.name}; waiting for the first playable output")
      }.map(
        _.copy(
          pluginId = Some(plugin.descriptor.id),
          itemId = Some(item.id),
          loadRequestId = Some(loadRequestId),
          ended = false
        )
      )

    def attachNativePlayer(window: js.Dynamic): IO[Unit] =
      selectedPlayerPlugin.fold(IO.unit)(ensurePlayerAttached(_, window))

    def disposeNativePlayer: IO[Unit] =
      disposeAttachedPlugin(clearSession = true)

    def setActivePlayerPlugin(pluginId: String): IO[Unit] =
      resolvePlayerPlugin(Some(pluginId)).flatMap { plugin =>
        IO(setActivePlayerPluginId(Some(plugin.descriptor.id))) *>
          (if attachedPlayerPluginId.exists(_ != plugin.descriptor.id) then
             disposeAttachedPlugin(clearSession = true)
           else
             IO.unit)
      }

    def setNativePlayerVisible(visible: Boolean): IO[Unit] =
      if visible then
        selectedPlayerPlugin match
          case Some(plugin) =>
            withAttachedPlayerWindow(plugin, "Setting player visibility") { _ =>
              syncPlayerToHost(plugin) *> plugin.setVisible(true)
            }
          case None => IO.unit
      else currentAttachedPlayerPlugin.fold(IO.unit)(_.setVisible(false))

    def prepareNativeItem(raw: String): IO[PlayerReadyAck] =
      decodePlayerPrepareRequest(raw).flatMap { request =>
        val item = request.item

        resolvePlayerPlugin(request.pluginId).flatMap { plugin =>
          IO {
            clearCurrentPlayerSession()
            setActivePlayerPluginId(Some(plugin.descriptor.id))
          } *>
            withAttachedPlayerWindow(plugin, "Preparing media") { window =>
              syncPlayerToHost(plugin) *>
                plugin.setVisible(true) *>
                plugin.prepare(item).handleErrorWith { error =>
                  shellDebug(s"player prepare failed plugin=${plugin.descriptor.id} item=${item.name}: ${errorText(error)}") *>
                    IO.raiseError(error)
                } *>
                IO {
                  setCurrentPlayerItem(Some(item))
                  setCurrentPlayerLoadRequestId(Some(request.loadRequestId))
                } *>
                prepareSnapshot(plugin, window, item, request.loadRequestId).map { snapshot =>
                  PlayerReadyAck(
                    attached = true,
                    visible = true,
                    pluginId = plugin.descriptor.id,
                    snapshot = snapshot
                  )
                }
            }
        }
      }

    def nativePlayerPlay: IO[Unit] =
      withSelectedAttachedPlayer("Playing media")(_.play())

    def nativePlayerPause: IO[Unit] =
      withSelectedAttachedPlayer("Pausing media")(_.pause())

    def nativePlayerStop: IO[Unit] =
      withSelectedAttachedPlayer("Stopping media")(_.stop())

    def nativePlayerSeekRelative(deltaSeconds: Double): IO[Unit] =
      withSelectedAttachedPlayer("Seeking media")(_.seekRelative(deltaSeconds))

    def nativePlayerSetTime(seconds: Double): IO[Unit] =
      withSelectedAttachedPlayer("Setting media time")(_.setTime(seconds))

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
      withSelectedAttachedPlayer("Setting player volume")(_.setVolume(volume))

    def nativePlayerSetMuted(muted: Boolean): IO[Unit] =
      withSelectedAttachedPlayer("Setting player mute state")(_.setMuted(muted))

    def nativePlayerSelectAudio(trackId: String): IO[Unit] =
      withSelectedAttachedPlayer("Selecting audio track")(_.selectAudio(trackId))

    def nativePlayerSelectSubtitle(trackId: String): IO[Unit] =
      withSelectedAttachedPlayer("Selecting subtitle track")(_.selectSubtitle(trackId))

    def nativePlayerAddSubtitle(raw: String): IO[Unit] =
      decodeSubtitleCandidate(raw).flatMap(candidate =>
        withSelectedAttachedPlayer("Adding subtitle track")(_.addSubtitle(candidate))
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
          selectedPlayerPlugin match
            case None => IO.pure(emptyPlaybackSnapshot)
            case Some(plugin) =>
              ensurePlayerAttached(plugin, window) *>
                plugin.snapshot(includeTracks).map(decorateSnapshot(plugin, _, window))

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
