package sconeplayer.shell

import cats.effect.{IO, Ref}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import sconeplayer.shared.*

import scala.concurrent.duration.DurationInt
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object ElectronShellLifecycleRuntime:
  trait Support:
    def fsPromises: js.Dynamic
    def promiseToIO[A](promise: js.Promise[A]): IO[A]
    def basename(value: String): String
    def dirname(value: String): String
    def joinPath(first: String, second: String, third: String, fourth: String = ""): String
    def debugLogPath: String
    def decodePlaybackPowerState(raw: String): IO[PlaybackPowerState]

  trait Context:
    val support: Support
    val app: js.Dynamic
    val ipcMain: js.Dynamic
    val menu: js.Dynamic
    val powerSaveBlocker: js.Dynamic
    val dispatcher: Dispatcher[IO]
    val rendererReady: Ref[IO, Boolean]
    val pendingLaunchInputs: Ref[IO, List[String]]
    val powerBlockerId: Ref[IO, Option[Int]]

    def mainWindow: Option[js.Dynamic]
    def setMainWindow(value: Option[js.Dynamic]): Unit
    def quitRequested: Boolean
    def setQuitRequested(value: Boolean): Unit

    def callbackWorker: IO[Unit]
    def runDetached(label: String)(effect: IO[Unit]): Unit
    def shellDebug(message: String): IO[Unit]
    def dispatchOrQueueInputs(inputs: List[String]): IO[Unit]
    def attachNativePlayer(window: js.Dynamic): IO[Unit]
    def disposeNativePlayer: IO[Unit]
    def resolveMany(inputs: List[String]): IO[ResolveResponse]
    def openMediaDialog: IO[ResolveResponse]
    def openSubtitleDialog: IO[Option[SubtitleCandidate]]
    def selectTorrentFile(sessionId: String, fileIndex: Int): IO[Option[SourceItem]]
    def destroyTorrentSession(sessionId: String): IO[Unit]
    def appendDebugLog(value: String): IO[Unit]
    def copyText(value: String): IO[Unit]
    def listPlayerPluginLoadErrors: IO[List[String]]
    def listPlayerPlugins: IO[List[PlayerPluginDescriptor]]
    def setActivePlayerPlugin(pluginId: String): IO[Unit]
    def setNativePlayerVisible(visible: Boolean): IO[Unit]
    def pushPlaybackSnapshot(includeTracks: Boolean): IO[Unit]
    def prepareNativeItem(raw: String): IO[PlayerReadyAck]
    def playerCommand(effect: IO[Unit], normalize: PlaybackSnapshot => PlaybackSnapshot): IO[String]
    def prioritizeCurrentTorrentRelativeSeek(deltaSeconds: Double): IO[Unit]
    def nativePlayerSeekRelative(deltaSeconds: Double): IO[Unit]
    def prioritizeCurrentTorrentSeek(seconds: Double): IO[Unit]
    def nativePlayerSetTime(seconds: Double): IO[Unit]
    def nativePlayerSetVolume(volume: Double): IO[Unit]
    def nativePlayerSetMuted(muted: Boolean): IO[Unit]
    def nativePlayerSelectAudio(trackId: String): IO[Unit]
    def nativePlayerSelectSubtitle(trackId: String): IO[Unit]
    def nativePlayerAddSubtitle(raw: String): IO[Unit]
    def nativePlayerSnapshot(includeTracks: Boolean): IO[PlaybackSnapshot]
    def toggleWindowFullscreen: IO[Unit]
    def nativePlayerPlay: IO[Unit]
    def nativePlayerPause: IO[Unit]
    def nativePlayerStop: IO[Unit]
    def sendShellCommand(name: String): IO[Unit]
    def fastQuitCleanup: IO[Unit]

    import support.*

    def start: IO[Unit] =
      for
        _ <- resetDebugLogFile
        _ <- callbackWorker.start.void
        _ <- IO(app.commandLine.appendSwitch("autoplay-policy", "no-user-gesture-required"))
        _ <- IO(registerSingleInstance())
        _ <- IO(registerAppEvents())
        _ <- IO(registerIpcHandlers())
        _ <- awaitReady
        _ <- IO(createApplicationMenu())
        _ <- createMainWindow
        _ <- dispatchOrQueueInputs(parseLaunchArguments())
      yield ()

    def registerSingleInstance(): Unit =
      if !app.requestSingleInstanceLock().asInstanceOf[Boolean] then app.quit()

    def awaitReady: IO[Unit] =
      promiseToIO(app.whenReady().asInstanceOf[js.Promise[js.Any]]).void

    def processArguments: List[String] =
      js.Dynamic.global.process.selectDynamic("argv").asInstanceOf[js.Array[String]].toList

    def hasLaunchFlag(flag: String): Boolean =
      processArguments.contains(flag)

    lazy val debugUiEnabled: Boolean =
      hasLaunchFlag("--debug-ui")

    def parseLaunchArguments(): List[String] =
      processArguments
        .drop(1)
        .filterNot(_.startsWith("--"))
        .filterNot(_.endsWith("electron/main.mjs"))
        .filterNot(_.endsWith("/electron"))
        .filterNot(_.endsWith("\\electron.exe"))

    def appBasePath: String =
      val raw = app.getAppPath().asInstanceOf[String]
      if basename(raw) == "electron" then dirname(raw) else raw

    def preloadPath: String =
      val mode = if app.isPackaged.asInstanceOf[Boolean] then "prod" else "dev"
      joinPath(appBasePath, "electron", "generated", s"$mode/preload/main.js")

    def loadRenderer(window: js.Dynamic): IO[Unit] =
      if app.isPackaged.asInstanceOf[Boolean] then
        promiseToIO(
          window.loadFile(joinPath(appBasePath, "dist", "index.html")).asInstanceOf[js.Promise[js.Any]]
        ).void
      else promiseToIO(window.loadURL("http://127.0.0.1:5173").asInstanceOf[js.Promise[js.Any]]).void

    def createMainWindow: IO[Unit] =
      val options = js.Dynamic.literal(
        width = 1480,
        height = 920,
        minWidth = 720,
        minHeight = 460,
        backgroundColor = "#00000000",
        transparent = true,
        autoHideMenuBar = true,
        titleBarStyle = (if js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin" then "hiddenInset" else "hidden"),
        titleBarOverlay =
          (if js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin" then
             false
           else
             js.Dynamic.literal(color = "#07101c", symbolColor = "#ecf4ff", height = 46)),
        webPreferences = js.Dynamic.literal(
          preload = preloadPath,
          contextIsolation = true,
          nodeIntegration = false,
          spellcheck = false
        )
      )

      val window = js.Dynamic.newInstance(ElectronModule.BrowserWindow)(options)
      setMainWindow(Some(window))

      IO {
        window.on(
          "closed",
          js.Any
            .fromFunction0(() =>
              runDetached("window closed cleanup")(
                IO {
                  setMainWindow(None)
                } *> disposeNativePlayer *> rendererReady.set(false)
              )
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      } *> attachNativePlayer(window).attempt.void *> loadRenderer(window)

    def createApplicationMenu(): Unit =
      val template = js.Array[js.Any]()

      if isMac then
        template.push(js.Dynamic.literal(role = "appMenu"))

      template.push(
        js.Dynamic.literal(
          label = "File",
          submenu = js.Array(
            menuItem("Open Files", ShellCommands.OpenFiles, "CmdOrCtrl+O"),
            menuItem("Open URL", ShellCommands.OpenUrl, "CmdOrCtrl+L"),
            menuItem("Add Subtitle", ShellCommands.OpenSubtitle, "CmdOrCtrl+Shift+O"),
            js.Dynamic.literal(`type` = "separator"),
            js.Dynamic.literal(role = "quit")
          )
        )
      )

      template.push(
        js.Dynamic.literal(
          label = "Edit",
          submenu = js.Array(
            js.Dynamic.literal(role = "undo"),
            js.Dynamic.literal(role = "redo"),
            js.Dynamic.literal(`type` = "separator"),
            js.Dynamic.literal(role = "cut"),
            js.Dynamic.literal(role = "copy"),
            js.Dynamic.literal(role = "paste"),
            js.Dynamic.literal(role = "pasteAndMatchStyle"),
            js.Dynamic.literal(role = "delete"),
            js.Dynamic.literal(role = "selectAll")
          )
        )
      )

      template.push(
        js.Dynamic.literal(
          label = "Playback",
          submenu = js.Array(
            menuItem("Return Home", ShellCommands.GoHome, "CmdOrCtrl+Shift+H"),
            menuItem("Play or Pause", ShellCommands.TogglePlayback),
            menuItem("Toggle Fullscreen", ShellCommands.ToggleFullscreen, fullscreenAccelerator)
          )
        )
      )

      template.push(js.Dynamic.literal(role = "windowMenu"))

      menu.setApplicationMenu(menu.buildFromTemplate(template))

    def isMac: Boolean =
      js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin"

    def fullscreenAccelerator: String =
      if isMac then "Ctrl+Command+F" else "F11"

    def menuItem(
        label: String,
        commandName: String,
        accelerator: js.UndefOr[String] = js.undefined
    ): js.Dynamic =
      js.Dynamic.literal(
        label = label,
        accelerator = accelerator,
        click = js.Any
          .fromFunction0(() => enqueueCallback(sendShellCommand(commandName)))
          .asInstanceOf[js.Function0[Unit]]
      )

    def enqueueCallback(effect: IO[Unit]): Unit

    def registerAppEvents(): Unit =
      app.on(
        "second-instance",
        js.Any
          .fromFunction2((_: js.Any, argv: js.Array[String]) =>
            mainWindow.foreach { window =>
              if window.isMinimized().asInstanceOf[Boolean] then window.restore()
              window.focus()
            }
            enqueueCallback(dispatchOrQueueInputs(argv.toList))
          )
          .asInstanceOf[js.Function2[js.Any, js.Array[String], Unit]]
      )

      app.on(
        "open-file",
        js.Any
          .fromFunction2((event: js.Dynamic, filePath: String) =>
            event.preventDefault()
            enqueueCallback(dispatchOrQueueInputs(List(filePath)))
          )
          .asInstanceOf[js.Function2[js.Dynamic, String, Unit]]
      )

      app.on(
        "activate",
        js.Any
          .fromFunction0(() =>
            if ElectronModule.BrowserWindow.getAllWindows().length.asInstanceOf[Int] == 0 then
              enqueueCallback(createMainWindow.void)
          )
          .asInstanceOf[js.Function0[Unit]]
      )

      app.on(
        "window-all-closed",
        js.Any
          .fromFunction0(() =>
            if js.Dynamic.global.process.platform.asInstanceOf[String] != "darwin" then app.quit()
          )
          .asInstanceOf[js.Function0[Unit]]
      )

      app.on(
        "before-quit",
        js.Any
          .fromFunction1((event: js.Dynamic) =>
            if !quitRequested then
              setQuitRequested(true)
              event.preventDefault()
              mainWindow.foreach(window =>
                try window.hide()
                catch case _: Throwable => ()
              )
              runDetached("quit cleanup")(
                fastQuitCleanup
                  .timeoutTo(1.second, shellDebug("quit cleanup timed out; forcing exit"))
                  .attempt *>
                  IO(app.exit(0))
              )
          )
          .asInstanceOf[js.Function1[js.Dynamic, Unit]]
      )

    def registerIpcHandlers(): Unit =
      handle0(ShellIpcChannels.RendererReady)(rendererReady.set(true).as("true"))
      handle0(ShellIpcChannels.ConsumePendingLaunches)(
        for
          queued <- pendingLaunchInputs.get
          _ <- pendingLaunchInputs.set(Nil)
          response <- resolveMany(queued)
        yield JsonSupport.toJson(response)
      )
      handle0(ShellIpcChannels.OpenMediaDialog)(openMediaDialog.map(JsonSupport.toJson))
      handle0(ShellIpcChannels.OpenSubtitleDialog)(openSubtitleDialog.map(value => JsonSupport.toJson(value)))
      handle1(ShellIpcChannels.ResolveInput)(value => resolveMany(List(value)).map(JsonSupport.toJson))
      handle1(ShellIpcChannels.ResolvePaths)(values => resolveMany(values.toList).map(JsonSupport.toJson))
      handle1(ShellIpcChannels.SelectTorrentFile)(payload =>
        selectTorrentFile(
          payload.sessionId,
          payload.fileIndex
        ).map(value => JsonSupport.toJson(value))
      )
      handle1(ShellIpcChannels.CloseTorrentSession)(destroyTorrentSession(_).as("null"))
      handle0(ShellIpcChannels.DebugLogPath)(IO.pure(debugLogPath))
      handle0(ShellIpcChannels.DebugUiEnabled)(IO.pure(debugUiEnabled.toString))
      handle1(ShellIpcChannels.AppendDebugLog)(appendDebugLog(_).as("true"))
      handle1(ShellIpcChannels.CopyText)(copyText(_).as("true"))
      handle1(ShellIpcChannels.InspectMedia)(inspectMediaJson)
      handle1(ShellIpcChannels.SetPlaybackState)(raw =>
        decodePlaybackPowerState(raw).flatMap(updatePowerSaveBlocker).as("true")
      )
      handle0(ShellIpcChannels.ListPlayerPluginLoadErrors)(listPlayerPluginLoadErrors.map(errors => JsonSupport.toJson(errors.toVector)))
      handle0(ShellIpcChannels.ListPlayerPlugins)(listPlayerPlugins.map(plugins => JsonSupport.toJson(plugins.toVector)))
      handle1(ShellIpcChannels.SetActivePlayerPlugin)(pluginId => setActivePlayerPlugin(pluginId).as("true"))
      handle1(ShellIpcChannels.SetPlayerVisible)(visible =>
        if visible then setNativePlayerVisible(true) *> pushPlaybackSnapshot(includeTracks = true).as("true")
        else setNativePlayerVisible(false).as("true")
      )
      handle1(ShellIpcChannels.PreparePlayerItem)(raw => prepareNativeItem(raw).map(JsonSupport.toJson))
      handle0(ShellIpcChannels.PlayerPlay)(
        playerCommand(
          nativePlayerPlay,
          snapshot => snapshot.copy(active = snapshot.loaded || snapshot.active, paused = false, ended = false)
        )
      )
      handle0(ShellIpcChannels.PlayerPause)(
        playerCommand(
          nativePlayerPause,
          snapshot => snapshot.copy(paused = true, active = snapshot.loaded || snapshot.active)
        )
      )
      handle0(ShellIpcChannels.PlayerStop)(playerCommand(nativePlayerStop, identity))
      handle1(ShellIpcChannels.PlayerSeekRelative)(deltaSeconds =>
        playerCommand(prioritizeCurrentTorrentRelativeSeek(deltaSeconds) *> nativePlayerSeekRelative(deltaSeconds), identity)
      )
      handle1(ShellIpcChannels.PlayerSetTime)(seconds =>
        playerCommand(prioritizeCurrentTorrentSeek(seconds) *> nativePlayerSetTime(seconds), identity)
      )
      handle1(ShellIpcChannels.PlayerSetVolume)(volume => playerCommand(nativePlayerSetVolume(volume), identity))
      handle1(ShellIpcChannels.PlayerSetMuted)(muted => playerCommand(nativePlayerSetMuted(muted), identity))
      handle1(ShellIpcChannels.PlayerSelectAudio)(trackId =>
        playerCommand(nativePlayerSelectAudio(trackId), ElectronShellPlaybackSupport.overrideSelectedAudioTrack(_, trackId))
      )
      handle1(ShellIpcChannels.PlayerSelectSubtitle)(trackId =>
        playerCommand(nativePlayerSelectSubtitle(trackId), ElectronShellPlaybackSupport.overrideSelectedSubtitleTrack(_, trackId))
      )
      handle1(ShellIpcChannels.PlayerAddSubtitle)(raw => playerCommand(nativePlayerAddSubtitle(raw), identity))
      handle1(ShellIpcChannels.PlayerSnapshot)(includeTracks => nativePlayerSnapshot(includeTracks).map(JsonSupport.toJson))
      handle0(ShellIpcChannels.ToggleFullscreen)(toggleWindowFullscreen *> pushPlaybackSnapshot(includeTracks = true).as("true"))

    def handle0(channel: ShellIpcCall0[String])(effect: => IO[String]): Unit =
      ipcMain.handle(
        channel.name,
        js.Any
          .fromFunction1((_: js.Any) => dispatcher.unsafeToPromise(effect))
          .asInstanceOf[js.Function1[js.Any, js.Promise[String]]]
      )

    def handle1[A](channel: ShellIpcCall1[A, String])(effect: A => IO[String]): Unit =
      ipcMain.handle(
        channel.name,
        js.Any
          .fromFunction2((_: js.Any, arg: A) => dispatcher.unsafeToPromise(effect(arg)))
          .asInstanceOf[js.Function2[js.Any, A, js.Promise[String]]]
      )

    def inspectMediaJson(raw: String): IO[String]

    def resetDebugLogFile: IO[Unit] =
      promiseToIO(fsPromises.writeFile(debugLogPath, "", "utf8").asInstanceOf[js.Promise[js.Any]]).void

    def updatePowerSaveBlocker(state: PlaybackPowerState): IO[Unit] =
      val shouldHold = state.playing && !state.paused
      powerBlockerId.get.flatMap {
        case None if shouldHold =>
          IO(powerSaveBlocker.start("prevent-display-sleep").asInstanceOf[Int]).flatMap(id => powerBlockerId.set(Some(id)))
        case Some(id) if !shouldHold && powerSaveBlocker.isStarted(id).asInstanceOf[Boolean] =>
          IO(powerSaveBlocker.stop(id)) *> powerBlockerId.set(None)
        case _ => IO.unit
      }
