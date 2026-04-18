package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

object ElectronShellSourceRuntime:
  trait Support:
    def fsModule: js.Dynamic
    def fsPromises: js.Dynamic
    def childProcessModule: js.Dynamic

    def promiseToIO[A](promise: js.Promise[A]): IO[A]
    def basename(value: String): String
    def dirname(value: String): String
    def resolvePath(base: String, value: String): String
    def fileUrlToPath(value: String): String
    def newUrl(value: String, base: Option[String] = None): js.Dynamic
    def lowerExt(value: String): String
    def nonBlank(value: String): Option[String]
    def optString(dynamic: js.Dynamic, field: String): Option[String]
    def optDouble(dynamic: js.Dynamic, field: String): Option[Double]
    def optInt(dynamic: js.Dynamic, field: String): Option[Int]
    def optDynamic(dynamic: js.Dynamic, field: String): Option[js.Dynamic]
    def directItem(
        name: String,
        playbackUrl: String,
        sourceType: String,
        path: Option[String] = None,
        uri: Option[String] = None,
        isHls: Boolean = false,
        requestHeaders: Map[String, String] = Map.empty
    ): SourceItem
    def decodeSourceItem(raw: String): IO[SourceItem]

    def torrentExtensions: Set[String]
    def hlsExtensions: Set[String]
    def playlistExtensions: Set[String]
    def directMediaExtensions: Set[String]
    def subtitleExtensions: Set[String]

  trait Context:
    val support: Support
    val dialog: js.Dynamic
    val rendererReady: Ref[IO, Boolean]
    val pendingLaunchInputs: Ref[IO, List[String]]

    def mainWindow: Option[js.Dynamic]
    def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit]
    def openTorrent(input: String): IO[ResolveResponse]
    def localSubtitleCandidate(value: String): IO[SubtitleCandidate]
    def resolveLocalPlayableItem(value: String): IO[SourceItem]

    import support.*

    def dispatchResolvedInputs(inputs: List[String], prepMessage: Option[String]): IO[Unit] =
      prepMessage.traverse_(message =>
        sendRendererEvent(ShellEventEnvelope(`type` = "notice", name = Some("Preparing Media"), message = Some(message)))
      ) *> resolveMany(inputs).flatMap { response =>
        sendRendererEvent(
          ShellEventEnvelope(
            `type` = "launch-items",
            items = Some(response.items),
            errors = Some(response.errors)
          )
        )
      }

    def dispatchOrQueueInputs(inputs: List[String]): IO[Unit] =
      val clean = inputs.map(_.trim).filter(_.nonEmpty)
      if clean.isEmpty then IO.unit
      else
        rendererReady.get.flatMap {
          case false => pendingLaunchInputs.update(_ ++ clean)
          case true => dispatchResolvedInputs(clean, None)
        }

    def openMediaDialog: IO[ResolveResponse] =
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

    def openSubtitleDialog: IO[Option[SubtitleCandidate]] =
      val options = js.Dynamic.literal(
        title = "Add Subtitle",
        properties = js.Array("openFile"),
        filters = js.Array(
          js.Dynamic.literal(name = "Subtitles", extensions = js.Array("ass", "srt", "ssa", "sub", "ttml", "vtt"))
        )
      )

      promiseToIO(dialog.showOpenDialog(mainWindow.orNull, options).asInstanceOf[js.Promise[js.Dynamic]]).flatMap {
        result =>
          if result.canceled.asInstanceOf[Boolean] then IO.pure(None)
          else
            result.filePaths
              .asInstanceOf[js.Array[String]]
              .headOption
              .traverse(localSubtitleCandidate)
      }

    def resolveMany(inputs: List[String]): IO[ResolveResponse] =
      inputs.foldLeft(IO.pure(ResolveResponse(Nil, Nil))) { (accIO, input) =>
        for
          acc <- accIO
          next <- resolveSingle(input).handleError(error =>
            ResolveResponse(Nil, List(nonBlank(error.getMessage).getOrElse(s"Couldn't open $input")))
          )
          _ <- IO.cede
        yield ResolveResponse(acc.items ++ next.items, acc.errors ++ next.errors)
      }

    def resolveSingle(input: String): IO[ResolveResponse] =
      if input.startsWith("magnet:?") then openTorrent(input)
      else if input.startsWith("http://") || input.startsWith("https://") then resolveRemoteUrl(input)
      else if input.startsWith("file:") then resolveLocalPath(fileUrlToPath(input))
      else resolveLocalPath(input)

    def resolveRemoteUrl(input: String): IO[ResolveResponse] =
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

    def resolveLocalPath(value: String): IO[ResolveResponse] =
      stat(value).flatMap {
        case None => IO.pure(ResolveResponse(Nil, List(s"Couldn't find $value")))
        case Some(entry) if isDirectory(entry) =>
          IO.pure(ResolveResponse(Nil, List(s"Ignored folder $value")))
        case Some(_) =>
          val ext = lowerExt(value)
          if torrentExtensions.contains(ext) then openTorrent(value)
          else if playlistExtensions.contains(ext) then resolveLocalPlaylist(value)
          else if hlsExtensions.contains(ext) then
            resolveLocalPlayableItem(value).map { item =>
              ResolveResponse(List(item.copy(sourceType = "local-hls", isHls = true)), Nil)
            }
          else if subtitleExtensions.contains(ext) then
            IO.pure(
              ResolveResponse(
                Nil,
                List(s"${basename(value)} is a subtitle sidecar. Use Add Subtitle while an item is active.")
              )
            )
          else
            resolveLocalPlayableItem(value).map { item =>
              ResolveResponse(List(item), Nil)
            }
      }

    def resolveLocalPlaylist(value: String): IO[ResolveResponse] =
      readTextFile(value).flatMap { text =>
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else resolvePath(dirname(value), entry)
        }
        resolveMany(entries)
      }

    def resolveRemotePlaylist(value: String): IO[ResolveResponse] =
      fetchText(value).flatMap { text =>
        val base = value
        val entries = playlistEntries(text).map { entry =>
          if isLikelyUrl(entry) then entry else newUrl(entry, Some(base)).toString
        }
        resolveMany(entries)
      }

    def playlistEntries(value: String): List[String] =
      value
        .split("\n")
        .toList
        .map(_.trim)
        .filter(line => line.nonEmpty && !line.startsWith("#"))

    def isLikelyUrl(value: String): Boolean =
      value.startsWith("http://") || value.startsWith("https://") || value.startsWith("file:") || value.startsWith("magnet:?")

    def stat(value: String): IO[Option[js.Dynamic]] =
      IO.async_[Option[js.Dynamic]] { callback =>
        fsModule.stat(
          value,
          js.Any
            .fromFunction2((error: js.Any, stats: js.Dynamic) =>
              if js.isUndefined(error) || error == null then
                if js.isUndefined(stats) || stats == null then callback(Right(None))
                else callback(Right(Some(stats)))
              else callback(Right(None))
            )
            .asInstanceOf[js.Function2[js.Any, js.Dynamic, Unit]]
        )
      }

    def isDirectory(entry: js.Dynamic): Boolean =
      entry.selectDynamic("isDirectory").asInstanceOf[js.Dynamic].call(entry).asInstanceOf[Boolean]

    def readTextFile(value: String): IO[String] =
      promiseToIO(fsPromises.readFile(value, "utf8").asInstanceOf[js.Promise[String]])

    def fetchText(url: String): IO[String] =
      promiseToIO(js.Dynamic.global.fetch(url).asInstanceOf[js.Promise[js.Dynamic]]).flatMap { response =>
        promiseToIO(response.text().asInstanceOf[js.Promise[String]])
      }

    def headContentType(url: String): IO[Option[String]] =
      promiseToIO(
        js.Dynamic.global
          .fetch(url, js.Dynamic.literal(method = "HEAD", redirect = "follow"))
          .asInstanceOf[js.Promise[js.Dynamic]]
      ).attempt.flatMap {
        case Right(response) =>
          IO(response.headers.get("content-type").asInstanceOf[js.UndefOr[String]].toOption)
        case Left(_) => IO.pure(None)
      }

    def extractWebStream(url: String): IO[ResolveResponse] =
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

    def chooseBestFormat(payload: js.Dynamic): Option[js.Dynamic] =
      payload
        .selectDynamic("formats")
        .asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
        .toOption
        .map(_.toList.filter(format => optString(format, "url").nonEmpty))
        .flatMap { formats =>
          formats.sortBy(format => -formatScore(format)).headOption
        }
        .orElse(Option(payload))

    def formatScore(format: js.Dynamic): Double =
      val hasVideo = optString(format, "vcodec").exists(_ != "none")
      val hasAudio = optString(format, "acodec").exists(_ != "none")
      val height = optDouble(format, "height").getOrElse(0d)
      val bitrate = optDouble(format, "tbr").getOrElse(0d)
      (if hasVideo then 2_000_000d else 0d) + (if hasAudio then 400_000d else 0d) + height * 1000d + bitrate

    def collectHeaders(any: js.Any): Map[String, String] =
      any match
        case value if js.isUndefined(value) || value == null => Map.empty
        case dynamic =>
          js.Object
            .entries(dynamic.asInstanceOf[js.Object])
            .toList
            .map(entry => entry(0).toString -> entry(1).toString)
            .toMap

    def inspectMediaJson(raw: String): IO[String] =
      decodeSourceItem(raw).flatMap { item =>
        inspectMedia(item.path.orElse(Some(item.playbackUrl)).orElse(item.uri))
          .map(result => JsonSupport.toJson(result))
      }

    def inspectMedia(target: Option[String]): IO[Option[MediaProbe]] =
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
