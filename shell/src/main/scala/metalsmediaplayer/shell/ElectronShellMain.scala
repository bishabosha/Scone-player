package metalsmediaplayer.shell

import cats.effect.{IO, IOApp, Ref}
import cats.effect.std.Dispatcher
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Decoder
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val app: js.Dynamic = js.native
  val BrowserWindow: js.Dynamic = js.native
  val Menu: js.Dynamic = js.native
  val dialog: js.Dynamic = js.native
  val ipcMain: js.Dynamic = js.native
  val powerSaveBlocker: js.Dynamic = js.native

@js.native
@JSImport("webtorrent", JSImport.Default)
class WebTorrent(options: js.UndefOr[js.Any] = js.undefined) extends js.Object:
  def add(torrentId: js.Any): js.Dynamic = js.native
  def destroy(callback: js.Function0[Unit]): Unit = js.native

@js.native
@JSImport("youtube-dl-exec", JSImport.Default)
object YoutubeDl extends js.Object:
  def apply(url: String, options: js.Any): js.Promise[String] = js.native

@js.native
@JSImport("ffprobe-static", JSImport.Default)
object FFProbeStatic extends js.Object:
  val path: js.UndefOr[String] = js.native

@js.native
@JSImport("mime-types", JSImport.Namespace)
object MimeModule extends js.Object:
  def lookup(name: String): js.Any = js.native

@js.native
@JSImport("node:crypto", "randomUUID")
object RandomUUID extends js.Function0[String]:
  override def apply(): String = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
object NodePathModule extends js.Object

@js.native
@JSImport("node:fs/promises", JSImport.Namespace)
object FsPromisesModule extends js.Object

@js.native
@JSImport("node:http", JSImport.Namespace)
object HttpModule extends js.Object

@js.native
@JSImport("node:child_process", JSImport.Namespace)
object ChildProcessModule extends js.Object

@js.native
@JSImport("node:url", JSImport.Namespace)
object UrlModule extends js.Object

final case class TorrentSession(
    sessionId: String,
    torrent: js.Dynamic,
    var server: Option[js.Dynamic],
    var baseUrl: Option[String],
    var activeFileIndex: Int,
    var playableItems: List[SourceItem],
    var status: TorrentStatus
)

object ElectronShellMain extends IOApp.Simple:
  private val pathModule = NodePathModule.asInstanceOf[js.Dynamic]
  private val fsPromises = FsPromisesModule.asInstanceOf[js.Dynamic]
  private val httpModule = HttpModule.asInstanceOf[js.Dynamic]
  private val childProcessModule = ChildProcessModule.asInstanceOf[js.Dynamic]
  private val urlModule = UrlModule.asInstanceOf[js.Dynamic]

  private val videoExtensions = Set(
    ".3gp",
    ".avi",
    ".flv",
    ".m2ts",
    ".m4v",
    ".mkv",
    ".mov",
    ".mp4",
    ".mpeg",
    ".mpg",
    ".ogv",
    ".ts",
    ".webm",
    ".wmv"
  )

  private val directMediaExtensions = videoExtensions ++ Set(".aac", ".flac", ".m4a", ".mp3", ".ogg", ".opus", ".wav")
  private val subtitleExtensions = Set(".ass", ".srt", ".ssa", ".sub", ".ttml", ".vtt")
  private val playlistExtensions = Set(".m3u")
  private val hlsExtensions = Set(".m3u8")
  private val torrentExtensions = Set(".torrent")
  private val bonusHints = List("sample", "trailer", "extras", "featurette", "behind", "preview")

  private def promiseToIO[A](promise: js.Promise[A]): IO[A] =
    IO.fromFuture(IO(promise.toFuture))

  private def optString(dynamic: js.Dynamic, field: String): Option[String] =
    dynamic.selectDynamic(field).asInstanceOf[js.UndefOr[String]].toOption

  private def optDouble(dynamic: js.Dynamic, field: String): Option[Double] =
    dynamic.selectDynamic(field).asInstanceOf[js.UndefOr[Double]].toOption

  private def optInt(dynamic: js.Dynamic, field: String): Option[Int] =
    dynamic.selectDynamic(field).asInstanceOf[js.UndefOr[Int]].toOption

  private def optDynamic(dynamic: js.Dynamic, field: String): Option[js.Dynamic] =
    dynamic.selectDynamic(field).asInstanceOf[js.UndefOr[js.Dynamic]].toOption

  private def nonBlank(value: String): Option[String] =
    Option(value).filter(_.nonEmpty)

  private def newUrl(value: String, base: Option[String] = None): js.Dynamic =
    base match
      case Some(baseValue) => js.Dynamic.newInstance(js.Dynamic.global.URL)(value, baseValue)
      case None => js.Dynamic.newInstance(js.Dynamic.global.URL)(value)

  private def decodeIO[A: Decoder](raw: String): IO[A] =
    IO.fromEither(JsonSupport.fromJson[A](raw).leftMap(new RuntimeException(_)))

  private def lowerExt(value: String): String =
    pathModule.extname(value).asInstanceOf[String].toLowerCase

  private def basename(value: String): String =
    pathModule.basename(value).asInstanceOf[String]

  private def dirname(value: String): String =
    pathModule.dirname(value).asInstanceOf[String]

  private def resolvePath(base: String, value: String): String =
    pathModule.resolve(base, value).asInstanceOf[String]

  private def joinPath(first: String, second: String, third: String, fourth: String = ""): String =
    if fourth.nonEmpty then pathModule.join(first, second, third, fourth).asInstanceOf[String]
    else pathModule.join(first, second, third).asInstanceOf[String]

  private def pathToFileUrl(value: String): String =
    urlModule.pathToFileURL(value).toString().asInstanceOf[String]

  private def fileUrlToPath(value: String): String =
    urlModule.fileURLToPath(value).asInstanceOf[String]

  private def defaultTorrentStatus(sessionId: String): TorrentStatus =
    TorrentStatus(
      phase = "opening",
      message = "Opening torrent…",
      sessionId = sessionId,
      name = None,
      currentFileName = None,
      progress = 0,
      currentFileProgress = 0,
      downloadSpeed = 0,
      uploadSpeed = 0,
      peers = 0,
      infoHash = None
    )

  private def directItem(
      name: String,
      playbackUrl: String,
      sourceType: String,
      path: Option[String] = None,
      uri: Option[String] = None,
      isHls: Boolean = false,
      requestHeaders: Map[String, String] = Map.empty
  ): SourceItem =
    SourceItem(
      id = RandomUUID(),
      kind = if path.nonEmpty then "file" else "url",
      name = name,
      path = path,
      uri = uri,
      playbackUrl = playbackUrl,
      sourceType = sourceType,
      streamSessionId = None,
      streamIndex = None,
      subtitleCandidates = Nil,
      requestHeaders = requestHeaders,
      isHls = isHls
    )

  private def subtitleCandidateFromPath(value: String): SubtitleCandidate =
    SubtitleCandidate(
      id = RandomUUID(),
      name = basename(value),
      sourceUrl = pathToFileUrl(value),
      kind = "external",
      language = None
    )

  private final class ShellRuntime(dispatcher: Dispatcher[IO]):
    private val app = ElectronModule.app
    private val ipcMain = ElectronModule.ipcMain
    private val dialog = ElectronModule.dialog
    private val menu = ElectronModule.Menu
    private val powerSaveBlocker = ElectronModule.powerSaveBlocker

    private val rendererReady = Ref.unsafe[IO, Boolean](false)
    private val pendingLaunchInputs = Ref.unsafe[IO, List[String]](Nil)
    private val sessions = Ref.unsafe[IO, Map[String, TorrentSession]](Map.empty)
    private val powerBlockerId = Ref.unsafe[IO, Option[Int]](None)

    private val torrentClient =
      new WebTorrent(js.Dynamic.literal(dht = true, tracker = true, maxConns = 55))

    private var mainWindow: Option[js.Dynamic] = None

    def start: IO[Unit] =
      for
        _ <- IO(registerSingleInstance())
        _ <- IO(registerAppEvents())
        _ <- IO(registerIpcHandlers())
        _ <- awaitReady
        _ <- IO(createApplicationMenu())
        _ <- createMainWindow
        _ <- dispatchOrQueueInputs(parseLaunchArguments())
      yield ()

    private def registerSingleInstance(): Unit =
      if !app.requestSingleInstanceLock().asInstanceOf[Boolean] then app.quit()

    private def awaitReady: IO[Unit] =
      promiseToIO(app.whenReady().asInstanceOf[js.Promise[js.Any]]).void

    private def parseLaunchArguments(): List[String] =
      val argv = js.Dynamic.global.process.selectDynamic("argv").asInstanceOf[js.Array[String]].toList
      argv
        .drop(1)
        .filterNot(_.startsWith("--"))
        .filterNot(_.endsWith("electron/main.mjs"))
        .filterNot(_.endsWith("/electron"))
        .filterNot(_.endsWith("\\electron.exe"))

    private def appBasePath: String =
      val raw = app.getAppPath().asInstanceOf[String]
      if basename(raw) == "electron" then dirname(raw) else raw

    private def preloadPath: String =
      val mode = if app.isPackaged.asInstanceOf[Boolean] then "prod" else "dev"
      joinPath(appBasePath, "electron", "generated", s"$mode/preload/main.js")

    private def loadRenderer(window: js.Dynamic): IO[Unit] =
      if app.isPackaged.asInstanceOf[Boolean] then
        promiseToIO(
          window.loadFile(joinPath(appBasePath, "dist", "index.html")).asInstanceOf[js.Promise[js.Any]]
        ).void
      else promiseToIO(window.loadURL("http://127.0.0.1:5173").asInstanceOf[js.Promise[js.Any]]).void

    private def createMainWindow: IO[Unit] =
      val options = js.Dynamic.literal(
        width = 1480,
        height = 920,
        minWidth = 960,
        minHeight = 620,
        backgroundColor = "#05070b",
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
      mainWindow = Some(window)

      IO {
        window.on(
          "closed",
          js.Any
            .fromFunction0(() =>
              mainWindow = None
              dispatcher.unsafeRunAndForget(rendererReady.set(false))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      } *> loadRenderer(window)

    private def createApplicationMenu(): Unit =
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

    private def isMac: Boolean =
      js.Dynamic.global.process.platform.asInstanceOf[String] == "darwin"

    private def fullscreenAccelerator: String =
      if isMac then "Ctrl+Command+F" else "F11"

    private def menuItem(
        label: String,
        commandName: String,
        accelerator: js.UndefOr[String] = js.undefined
    ): js.Dynamic =
      js.Dynamic.literal(
        label = label,
        accelerator = accelerator,
        click = js.Any
          .fromFunction0(() => dispatcher.unsafeRunAndForget(sendShellCommand(commandName)))
          .asInstanceOf[js.Function0[Unit]]
      )

    private def registerAppEvents(): Unit =
      app.on(
        "second-instance",
        js.Any
          .fromFunction2((_: js.Any, argv: js.Array[String]) =>
            mainWindow.foreach { window =>
              if window.isMinimized().asInstanceOf[Boolean] then window.restore()
              window.focus()
            }
            dispatcher.unsafeRunAndForget(dispatchOrQueueInputs(argv.toList))
          )
          .asInstanceOf[js.Function2[js.Any, js.Array[String], Unit]]
      )

      app.on(
        "open-file",
        js.Any
          .fromFunction2((event: js.Dynamic, filePath: String) =>
            event.preventDefault()
            dispatcher.unsafeRunAndForget(dispatchOrQueueInputs(List(filePath)))
          )
          .asInstanceOf[js.Function2[js.Dynamic, String, Unit]]
      )

      app.on(
        "activate",
        js.Any
          .fromFunction0(() =>
            if ElectronModule.BrowserWindow.getAllWindows().length.asInstanceOf[Int] == 0 then
              dispatcher.unsafeRunAndForget(createMainWindow.void)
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
          .fromFunction0(() =>
            dispatcher.unsafeRunAndForget(
              updatePowerSaveBlocker(PlaybackPowerState(playing = false, paused = true)) *>
                destroyAllTorrents
            )
          )
          .asInstanceOf[js.Function0[Unit]]
      )

    private def registerIpcHandlers(): Unit =
      handle0("app:renderer-ready")(rendererReady.set(true).as("true"))
      handle0("app:consume-pending-launches")(
        for
          queued <- pendingLaunchInputs.get
          _ <- pendingLaunchInputs.set(Nil)
          response <- resolveMany(queued)
        yield JsonSupport.toJson(response)
      )
      handle0("dialog:open-media")(openMediaDialog.map(JsonSupport.toJson))
      handle0("dialog:open-subtitle")(openSubtitleDialog.map(value => JsonSupport.toJson(value)))
      handle1[String]("source:resolve-input")(value => resolveMany(List(value)).map(JsonSupport.toJson))
      handle1[js.Array[String]]("source:resolve-paths")(values => resolveMany(values.toList).map(JsonSupport.toJson))
      handle1[js.Dynamic]("torrent:select-file")(payload =>
        selectTorrentFile(
          payload.selectDynamic("sessionId").asInstanceOf[String],
          payload.selectDynamic("fileIndex").asInstanceOf[Int]
        ).map(value => JsonSupport.toJson(value))
      )
      handle1[String]("torrent:close-session")(destroyTorrentSession(_).as("null"))
      handle1[String]("media:inspect")(inspectMediaJson)
      handle1[String]("playback:set-state")(raw =>
        decodeIO[PlaybackPowerState](raw).flatMap(updatePowerSaveBlocker).as("true")
      )

    private def handle0(channel: String)(effect: => IO[String]): Unit =
      ipcMain.handle(
        channel,
        js.Any
          .fromFunction1((_: js.Any) => effect.unsafeToPromise())
          .asInstanceOf[js.Function1[js.Any, js.Promise[String]]]
      )

    private def handle1[A](channel: String)(effect: A => IO[String]): Unit =
      ipcMain.handle(
        channel,
        js.Any
          .fromFunction2((_: js.Any, arg: A) => effect(arg).unsafeToPromise())
          .asInstanceOf[js.Function2[js.Any, A, js.Promise[String]]]
      )

    private def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit] =
      rendererReady.get.flatMap { ready =>
        IO {
          if ready then
            mainWindow.foreach(_.webContents.send("app:event", JsonSupport.toJson(envelope)))
        }
      }

    private def sendShellCommand(name: String): IO[Unit] =
      sendRendererEvent(ShellEventEnvelope(`type` = "command", name = Some(name)))

    private def dispatchOrQueueInputs(inputs: List[String]): IO[Unit] =
      val clean = inputs.map(_.trim).filter(_.nonEmpty)
      if clean.isEmpty then IO.unit
      else
        rendererReady.get.flatMap {
          case false => pendingLaunchInputs.update(_ ++ clean)
          case true =>
            resolveMany(clean).flatMap { response =>
              sendRendererEvent(
                ShellEventEnvelope(
                  `type` = "launch-items",
                  items = Some(response.items),
                  errors = Some(response.errors)
                )
              )
            }
        }

    private def openMediaDialog: IO[ResolveResponse] =
      val options = js.Dynamic.literal(
        title = "Open Media",
        properties = js.Array("openFile", "multiSelections"),
        filters = js.Array(
          js.Dynamic.literal(
            name = "Media and Sources",
            extensions = js.Array(
              "3gp",
              "avi",
              "flac",
              "m3u",
              "m3u8",
              "m4a",
              "m4v",
              "mkv",
              "mov",
              "mp3",
              "mp4",
              "ogg",
              "opus",
              "torrent",
              "wav",
              "webm",
              "wmv"
            )
          ),
          js.Dynamic.literal(name = "All Files", extensions = js.Array("*"))
        )
      )

      promiseToIO(dialog.showOpenDialog(mainWindow.orNull, options).asInstanceOf[js.Promise[js.Dynamic]]).flatMap {
        result =>
          if result.canceled.asInstanceOf[Boolean] then IO.pure(ResolveResponse(Nil, Nil))
          else resolveMany(result.filePaths.asInstanceOf[js.Array[String]].toList)
      }

    private def openSubtitleDialog: IO[Option[SubtitleCandidate]] =
      val options = js.Dynamic.literal(
        title = "Add Subtitle",
        properties = js.Array("openFile"),
        filters = js.Array(
          js.Dynamic.literal(name = "Subtitles", extensions = js.Array("ass", "srt", "ssa", "sub", "ttml", "vtt"))
        )
      )

      promiseToIO(dialog.showOpenDialog(mainWindow.orNull, options).asInstanceOf[js.Promise[js.Dynamic]]).map {
        result =>
          if result.canceled.asInstanceOf[Boolean] then None
          else
            result.filePaths
              .asInstanceOf[js.Array[String]]
              .headOption
              .map(subtitleCandidateFromPath)
      }

    private def resolveMany(inputs: List[String]): IO[ResolveResponse] =
      inputs.foldLeft(IO.pure(ResolveResponse(Nil, Nil))) { (accIO, input) =>
        for
          acc <- accIO
          next <- resolveSingle(input).handleError(error =>
            ResolveResponse(Nil, List(nonBlank(error.getMessage).getOrElse(s"Couldn't open $input")))
          )
        yield ResolveResponse(acc.items ++ next.items, acc.errors ++ next.errors)
      }

    private def resolveSingle(input: String): IO[ResolveResponse] =
      if input.startsWith("magnet:?") then openTorrent(input)
      else if input.startsWith("http://") || input.startsWith("https://") then resolveRemoteUrl(input)
      else if input.startsWith("file:") then resolveLocalPath(fileUrlToPath(input))
      else resolveLocalPath(input)

    private def resolveRemoteUrl(input: String): IO[ResolveResponse] =
      IO {
        val url = newUrl(input)
        val ext = lowerExt(url.pathname.toString)

        if torrentExtensions.contains(ext) then openTorrent(input)
        else if hlsExtensions.contains(ext) then
          IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-hls", uri = Some(input), isHls = true)), Nil))
        else if playlistExtensions.contains(ext) then resolveRemotePlaylist(input)
        else if directMediaExtensions.contains(ext) then
          IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-url", uri = Some(input))), Nil))
        else
          headContentType(input).flatMap {
            case Some(contentType) if contentType.startsWith("video/") || contentType.startsWith("audio/") =>
              IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-url", uri = Some(input))), Nil))
            case Some(contentType) if contentType.contains("mpegurl") =>
              IO.pure(ResolveResponse(List(directItem(basename(url.pathname.toString), input, "direct-hls", uri = Some(input), isHls = true)), Nil))
            case _ => extractWebStream(input)
          }
      }.flatten

    private def resolveLocalPath(value: String): IO[ResolveResponse] =
      stat(value).flatMap {
        case None => IO.pure(ResolveResponse(Nil, List(s"Couldn't find $value")))
        case Some(entry) if entry.selectDynamic("isDirectory").asInstanceOf[js.Function0[Boolean]].apply() =>
          IO.pure(ResolveResponse(Nil, List(s"Ignored folder $value")))
        case Some(_) =>
          val ext = lowerExt(value)
          if torrentExtensions.contains(ext) then openTorrent(value)
          else if playlistExtensions.contains(ext) then resolveLocalPlaylist(value)
          else if hlsExtensions.contains(ext) then
            IO.pure(
              ResolveResponse(
                List(directItem(basename(value), pathToFileUrl(value), "local-hls", path = Some(value), isHls = true)),
                Nil
              )
            )
          else if subtitleExtensions.contains(ext) then
            IO.pure(
              ResolveResponse(
                Nil,
                List(s"${basename(value)} is a subtitle sidecar. Use Add Subtitle while an item is active.")
              )
            )
          else
            IO.pure(
              ResolveResponse(
                List(directItem(basename(value), pathToFileUrl(value), "local", path = Some(value))),
                Nil
              )
            )
      }

    private def resolveLocalPlaylist(value: String): IO[ResolveResponse] =
      readTextFile(value).flatMap { text =>
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else resolvePath(dirname(value), entry)
        }
        resolveMany(entries)
      }

    private def resolveRemotePlaylist(value: String): IO[ResolveResponse] =
      fetchText(value).flatMap { text =>
        val base = value
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else newUrl(entry, Some(base)).toString
        }
        resolveMany(entries)
      }

    private def playlistEntries(value: String): List[String] =
      value
        .split("\n")
        .toList
        .map(_.trim)
        .filter(line => line.nonEmpty && !line.startsWith("#"))

    private def isLikelyUrl(value: String): Boolean =
      value.startsWith("http://") || value.startsWith("https://") || value.startsWith("file:") || value.startsWith("magnet:?")

    private def stat(value: String): IO[Option[js.Dynamic]] =
      promiseToIO(fsPromises.stat(value).asInstanceOf[js.Promise[js.Dynamic]]).attempt.map(_.toOption)

    private def readTextFile(value: String): IO[String] =
      promiseToIO(fsPromises.readFile(value, "utf8").asInstanceOf[js.Promise[String]])

    private def fetchText(url: String): IO[String] =
      promiseToIO(js.Dynamic.global.fetch(url).asInstanceOf[js.Promise[js.Dynamic]]).flatMap { response =>
        promiseToIO(response.text().asInstanceOf[js.Promise[String]])
      }

    private def headContentType(url: String): IO[Option[String]] =
      promiseToIO(
        js.Dynamic.global
          .fetch(url, js.Dynamic.literal(method = "HEAD", redirect = "follow"))
          .asInstanceOf[js.Promise[js.Dynamic]]
      ).attempt.flatMap {
        case Right(response) =>
          IO(response.headers.get("content-type").asInstanceOf[js.UndefOr[String]].toOption)
        case Left(_) => IO.pure(None)
      }

    private def extractWebStream(url: String): IO[ResolveResponse] =
      promiseToIO(
        YoutubeDl(
          url,
          js.Dynamic.literal(
            dumpSingleJson = true,
            noWarnings = true,
            noPlaylist = true,
            skipDownload = true,
            preferFreeFormats = true
          )
        )
      ).attempt.map {
        case Left(error) =>
          ResolveResponse(Nil, List(s"Couldn't extract a playable stream from $url: ${nonBlank(error.getMessage).getOrElse("unknown error")}"))
        case Right(stdout) =>
          val payload = js.JSON.parse(stdout).asInstanceOf[js.Dynamic]
          val chosen = chooseBestFormat(payload)
          val streamUrl = chosen.flatMap(f => optString(f, "url"))
          streamUrl match
            case None => ResolveResponse(Nil, List(s"No playable stream could be extracted from $url"))
            case Some(playbackUrl) =>
              val headers = collectHeaders(
                Option(payload.selectDynamic("http_headers")).getOrElse(chosen.orNull.selectDynamic("http_headers"))
              )
              val isHls =
                chosen.exists { format =>
                  val protocol = optString(format, "protocol").getOrElse("")
                  val ext = optString(format, "ext").getOrElse("")
                  protocol.contains("m3u8") || ext.contains("m3u8")
                } || playbackUrl.contains(".m3u8")

              ResolveResponse(
                List(
                  directItem(
                    name = optString(payload, "title").getOrElse(url),
                    playbackUrl = playbackUrl,
                    sourceType = "extracted-url",
                    uri = Some(url),
                    isHls = isHls,
                    requestHeaders = headers
                  )
                ),
                Nil
              )
      }

    private def chooseBestFormat(payload: js.Dynamic): Option[js.Dynamic] =
      payload
        .selectDynamic("formats")
        .asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
        .toOption
        .map(_.toList.filter(format => optString(format, "url").nonEmpty))
        .flatMap { formats =>
          formats.sortBy(format => -formatScore(format)).headOption
        }
        .orElse(Option(payload))

    private def formatScore(format: js.Dynamic): Double =
      val hasVideo = optString(format, "vcodec").exists(_ != "none")
      val hasAudio = optString(format, "acodec").exists(_ != "none")
      val height = optDouble(format, "height").getOrElse(0d)
      val bitrate = optDouble(format, "tbr").getOrElse(0d)
      (if hasVideo then 2_000_000d else 0d) + (if hasAudio then 400_000d else 0d) + height * 1000d + bitrate

    private def collectHeaders(any: js.Any): Map[String, String] =
      any match
        case value if js.isUndefined(value) || value == null => Map.empty
        case dynamic =>
          js.Object
            .entries(dynamic.asInstanceOf[js.Object])
            .toList
            .map(entry => entry(0).toString -> entry(1).toString)
            .toMap

    private def openTorrent(input: String): IO[ResolveResponse] =
      IO.async_[ResolveResponse] { callback =>
        val sessionId = RandomUUID()
        val torrent = torrentClient.add(input)
        val session = TorrentSession(
          sessionId = sessionId,
          torrent = torrent,
          server = None,
          baseUrl = None,
          activeFileIndex = 0,
          playableItems = Nil,
          status = defaultTorrentStatus(sessionId)
        )

        dispatcher.unsafeRunAndForget(sessions.update(_ + (sessionId -> session)) *> emitTorrentStatus(session))

        torrent.on(
          "infoHash",
          js.Any
            .fromFunction0(() => dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "opening", "Info hash resolved.")))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "metadata",
          js.Any
            .fromFunction0(() => dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "metadata", "Torrent metadata acquired.")))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "download",
          js.Any
            .fromFunction1((_: js.Any) =>
              dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "downloading", "Downloading and streaming."))
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        torrent.on(
          "upload",
          js.Any
            .fromFunction1((_: js.Any) =>
              dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "downloading", "Downloading and streaming."))
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        torrent.on(
          "done",
          js.Any
            .fromFunction0(() => dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "complete", "Torrent finished downloading.")))
            .asInstanceOf[js.Function0[Unit]]
        )
        torrent.on(
          "warning",
          js.Any
            .fromFunction1((warning: js.Dynamic) =>
              dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "warning", warning.message.toString))
            )
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        torrent.on(
          "error",
          js.Any
            .fromFunction1((error: js.Dynamic) =>
              val message = optString(error, "message").getOrElse("Torrent failed to open.")
              dispatcher.unsafeRunAndForget(refreshTorrentStatus(session, "error", message))
              callback(Right(ResolveResponse(Nil, List(message))))
            )
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        torrent.on(
          "ready",
          js.Any
            .fromFunction0(() =>
              dispatcher.unsafeRunAndForget(
                buildTorrentItems(session).attempt.flatMap {
                  case Left(error) => IO(callback(Right(ResolveResponse(Nil, List(error.getMessage)))))
                  case Right(response) => IO(callback(Right(response)))
                }
              )
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    private def buildTorrentItems(session: TorrentSession): IO[ResolveResponse] =
      createTorrentServer(session).flatMap { baseUrl =>
        val files = session.torrent.selectDynamic("files").asInstanceOf[js.Array[js.Dynamic]].toList
        val playableEntries = files.zipWithIndex
          .filter(entry => videoExtensions.contains(lowerExt(entry._1.selectDynamic("name").toString)))
          .sortBy(entry => -torrentFileScore(entry._1))
        val subtitleEntries = files.zipWithIndex.filter(entry => subtitleExtensions.contains(lowerExt(entry._1.selectDynamic("name").toString)))

        if playableEntries.isEmpty then
          IO.pure(ResolveResponse(Nil, List("No playable video files were found in this torrent.")))
        else
          val defaultFileIndex = playableEntries.head._2
          session.activeFileIndex = defaultFileIndex
          session.baseUrl = Some(baseUrl)
          session.playableItems = playableEntries.map { case (file, fileIndex) =>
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
              subtitleCandidates = subtitleEntries.map { case (subtitleFile, subtitleIndex) =>
                SubtitleCandidate(
                  id = s"${session.sessionId}:subtitle:$subtitleIndex",
                  name = basename(subtitleFile.selectDynamic("name").toString),
                  sourceUrl = s"$baseUrl/file/$subtitleIndex",
                  kind = "torrent-sidecar",
                  language = None
                )
              },
              requestHeaders = Map.empty,
              isHls = false
            )
          }

          refreshTorrentStatus(session, "ready", s"Ready to play ${optString(session.torrent, "name").getOrElse("torrent")}.")
            .as(ResolveResponse(session.playableItems, Nil))
      }

    private def torrentFileScore(file: js.Dynamic): Double =
      val name = file.selectDynamic("name").toString.toLowerCase
      val length = optDouble(file, "length").getOrElse(0d)
      val bonusPenalty = if bonusHints.exists(name.contains) then 350_000_000d else 0d
      val extensionBonus = if videoExtensions.contains(lowerExt(name)) then 800_000_000d else 0d
      extensionBonus + length - bonusPenalty

    private def createTorrentServer(session: TorrentSession): IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: js.Dynamic, response: js.Dynamic) => serveTorrentRequest(session, request, response))
            .asInstanceOf[js.Function2[js.Dynamic, js.Dynamic, Unit]]
        )

        server.once(
          "error",
          js.Any
            .fromFunction1((error: js.Dynamic) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )
        server.listen(
          0,
          "127.0.0.1",
          js.Any
            .fromFunction0(() =>
              val address = server.address()
              session.server = Some(server)
              callback(Right(s"http://127.0.0.1:${address.port.asInstanceOf[Int]}/session/${session.sessionId}"))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    private def serveTorrentRequest(session: TorrentSession, request: js.Dynamic, response: js.Dynamic): Unit =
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
            val files = session.torrent.selectDynamic("files").asInstanceOf[js.Array[js.Dynamic]]
            val file = files(fileIndex)
            if js.isUndefined(file) || file == null then
              response.writeHead(404)
              response.end("Unknown file")
            else
              val length = optDouble(file, "length").getOrElse(0d).toLong
              val rangeInfo = parseRangeHeader(optString(request.headers, "range"), length)
              val start = rangeInfo._1
              val end = rangeInfo._2
              val partial = rangeInfo._3
              val chunkSize = end - start + 1
              val contentType = MimeModule.lookup(file.selectDynamic("name").toString).toString

              response.setHeader("Accept-Ranges", "bytes")
              response.setHeader("Content-Type", if contentType == "false" then "application/octet-stream" else contentType)
              response.setHeader("Content-Length", chunkSize.toString)

              if partial then
                response.setHeader("Content-Range", s"bytes $start-$end/$length")
                response.writeHead(206)
              else response.writeHead(200)

              if request.method.toString == "HEAD" then response.end()
              else file.createReadStream(js.Dynamic.literal(start = start, end = end)).pipe(response)

    private def writeCorsHeaders(response: js.Dynamic): Unit =
      response.setHeader("Access-Control-Allow-Origin", "*")
      response.setHeader("Access-Control-Allow-Headers", "*")

    private def parseRangeHeader(header: Option[String], totalLength: Long): (Long, Long, Boolean) =
      header match
        case Some(value) if value.startsWith("bytes=") =>
          value.stripPrefix("bytes=").split("-", 2).toList match
            case startRaw :: endRaw :: Nil =>
              val start = if startRaw.nonEmpty then startRaw.toLongOption.getOrElse(0L) else 0L
              val end = if endRaw.nonEmpty then math.min(endRaw.toLongOption.getOrElse(totalLength - 1), totalLength - 1) else totalLength - 1
              (start, end, true)
            case _ => (0L, totalLength - 1, false)
        case _ => (0L, totalLength - 1, false)

    private def refreshTorrentStatus(session: TorrentSession, phase: String, message: String): IO[Unit] =
      val files = session.torrent.selectDynamic("files").asInstanceOf[js.Array[js.Dynamic]]
      val currentFile = if session.activeFileIndex >= 0 && session.activeFileIndex < files.length then files(session.activeFileIndex) else null
      val currentFileProgress =
        if currentFile != null then
          val downloaded = optDouble(currentFile, "downloaded").getOrElse(0d)
          val length = optDouble(currentFile, "length").getOrElse(0d)
          if length > 0 then downloaded / length else optDouble(session.torrent, "progress").getOrElse(0d)
        else 0d

      session.status = TorrentStatus(
        phase = phase,
        message = message,
        sessionId = session.sessionId,
        name = optString(session.torrent, "name"),
        currentFileName = Option(currentFile).map(_.selectDynamic("name").toString),
        progress = optDouble(session.torrent, "progress").getOrElse(0d),
        currentFileProgress = currentFileProgress,
        downloadSpeed = optDouble(session.torrent, "downloadSpeed").getOrElse(0d),
        uploadSpeed = optDouble(session.torrent, "uploadSpeed").getOrElse(0d),
        peers = optInt(session.torrent, "numPeers").getOrElse(0),
        infoHash = optString(session.torrent, "infoHash")
      )

      emitTorrentStatus(session)

    private def emitTorrentStatus(session: TorrentSession): IO[Unit] =
      sendRendererEvent(ShellEventEnvelope(`type` = "torrent-status", status = Some(session.status)))

    private def selectTorrentFile(sessionId: String, fileIndex: Int): IO[Option[SourceItem]] =
      sessions.get.map(_.get(sessionId)).flatMap {
        case None => IO.pure(None)
        case Some(session) =>
          session.activeFileIndex = fileIndex
          refreshTorrentStatus(session, session.status.phase, session.status.message) *>
            IO.pure(session.playableItems.find(_.streamIndex.contains(fileIndex)))
      }

    private def destroyTorrentSession(sessionId: String): IO[Unit] =
      sessions.modify { current =>
        val next = current - sessionId
        (next, current.get(sessionId))
      }.flatMap {
        case None => IO.unit
        case Some(session) =>
          closeServer(session.server) *> destroyTorrent(session.torrent)
      }

    private def destroyAllTorrents: IO[Unit] =
      sessions.get.flatMap(_.keys.toList.traverse_(destroyTorrentSession)) *>
        IO.async_[Unit] { callback =>
          torrentClient.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
        }

    private def closeServer(server: Option[js.Dynamic]): IO[Unit] =
      server match
        case None => IO.unit
        case Some(value) =>
          IO.async_[Unit] { callback =>
            value.close(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
          }

    private def destroyTorrent(torrent: js.Dynamic): IO[Unit] =
      IO.async_[Unit] { callback =>
        if js.isUndefined(torrent) || torrent == null then callback(Right(()))
        else torrent.destroy(js.Any.fromFunction0(() => callback(Right(()))).asInstanceOf[js.Function0[Unit]])
      }

    private def inspectMediaJson(raw: String): IO[String] =
      decodeIO[SourceItem](raw).flatMap { item =>
        inspectMedia(item.path.orElse(Some(item.playbackUrl)).orElse(item.uri))
          .map(result => JsonSupport.toJson(result))
      }

    private def inspectMedia(target: Option[String]): IO[Option[MediaProbe]] =
      target match
        case None => IO.pure(None)
        case Some(value) =>
          FFProbeStatic.path.toOption match
            case None => IO.pure(None)
            case Some(probePath) =>
              IO.async_[Option[MediaProbe]] { callback =>
                val child = childProcessModule.spawn(
                  probePath,
                  js.Array("-v", "quiet", "-print_format", "json", "-show_format", "-show_streams", value)
                )
                val output = new StringBuilder
                child.stdout.on(
                  "data",
                  js.Any
                    .fromFunction1((chunk: js.Any) => output.append(chunk.toString))
                    .asInstanceOf[js.Function1[js.Any, Unit]]
                )
                child.on(
                  "error",
                  js.Any
                    .fromFunction1((_: js.Any) => callback(Right(None)))
                    .asInstanceOf[js.Function1[js.Any, Unit]]
                )
                child.on(
                  "close",
                  js.Any
                    .fromFunction1((code: Int) =>
                      if code != 0 || output.isEmpty then callback(Right(None))
                      else
                        val parsed = js.JSON.parse(output.toString).asInstanceOf[js.Dynamic]
                        val streams =
                          parsed
                            .selectDynamic("streams")
                            .asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
                            .toOption
                            .map(_.toList)
                            .getOrElse(Nil)
                            .map { stream =>
                              MediaStream(
                                index = optInt(stream, "index").getOrElse(0),
                                codecType = optString(stream, "codec_type"),
                                codecName = optString(stream, "codec_name"),
                                width = optInt(stream, "width"),
                                height = optInt(stream, "height"),
                                channels = optInt(stream, "channels"),
                                language = optDynamic(stream, "tags").flatMap(tags => optString(tags, "language")),
                                title = optDynamic(stream, "tags").flatMap(tags => optString(tags, "title"))
                              )
                            }

                        callback(
                          Right(
                            Some(
                              MediaProbe(
                                duration =
                                  optDynamic(parsed, "format")
                                    .flatMap(format => optString(format, "duration"))
                                    .flatMap(_.toDoubleOption)
                                    .getOrElse(0d),
                                formatName = optDynamic(parsed, "format").flatMap(format => optString(format, "format_name")),
                                streams = streams,
                                tags = Map.empty
                              )
                            )
                          )
                        )
                    )
                    .asInstanceOf[js.Function1[Int, Unit]]
                )
              }

    private def updatePowerSaveBlocker(state: PlaybackPowerState): IO[Unit] =
      val shouldHold = state.playing && !state.paused
      powerBlockerId.get.flatMap {
        case None if shouldHold =>
          IO(powerSaveBlocker.start("prevent-display-sleep").asInstanceOf[Int]).flatMap(id => powerBlockerId.set(Some(id)))
        case Some(id) if !shouldHold && powerSaveBlocker.isStarted(id).asInstanceOf[Boolean] =>
          IO(powerSaveBlocker.stop(id)) *> powerBlockerId.set(None)
        case _ => IO.unit
      }

  def run: IO[Unit] =
    Dispatcher.parallel[IO].use { dispatcher =>
      val runtime = ShellRuntime(dispatcher)
      runtime.start *> IO.never
    }
