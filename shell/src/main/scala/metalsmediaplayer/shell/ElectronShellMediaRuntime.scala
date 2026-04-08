package metalsmediaplayer.shell

import cats.effect.IO
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js

object ElectronShellMediaRuntime:
  trait Support:
    def httpModule: js.Dynamic
    def fsModule: js.Dynamic
    def fsPromises: js.Dynamic
    def childProcessModule: js.Dynamic
    def pathModule: js.Dynamic
    def tmpDir: String
    def ffmpegPath: Option[String]

    def promiseToIO[A](promise: js.Promise[A]): IO[A]
    def basename(value: String): String
    def resolvePath(base: String, value: String): String
    def newUrl(value: String, base: Option[String] = None): js.Dynamic
    def optString(dynamic: js.Dynamic, field: String): Option[String]
    def optDouble(dynamic: js.Dynamic, field: String): Option[Double]
    def nonBlank(value: String): Option[String]
    def directItem(
        name: String,
        playbackUrl: String,
        sourceType: String,
        path: Option[String] = None,
        uri: Option[String] = None,
        isHls: Boolean = false,
        requestHeaders: Map[String, String] = Map.empty
    ): SourceItem
    def encodeLocalMediaPath(value: String): String
    def decodeLocalMediaPath(pathname: String): Option[String]
    def decodeCompatibilityRequest(pathname: String): Option[Either[String, (CompatibilitySession, String)]]
    def writeCorsHeaders(response: js.Dynamic): Unit

  trait Context:
    val support: Support
    def localMediaToken: String

    def localMediaServer: Option[js.Dynamic]
    def setLocalMediaServer(value: Option[js.Dynamic]): Unit
    def localMediaBaseUrl: Option[String]
    def setLocalMediaBaseUrl(value: Option[String]): Unit
    def compatibilitySessions: Map[String, CompatibilitySession]
    def setCompatibilitySessions(value: Map[String, CompatibilitySession]): Unit
    def compatibilitySourceIndex: Map[String, String]
    def setCompatibilitySourceIndex(value: Map[String, String]): Unit

    def runDetached(label: String)(effect: IO[Unit]): Unit
    def shellDebug(message: String): IO[Unit]
    def errorText(error: Throwable): String
    def stat(value: String): IO[Option[js.Dynamic]]
    def isDirectory(entry: js.Dynamic): Boolean
    def serveRangedContent(
        request: js.Dynamic,
        response: js.Dynamic,
        name: String,
        length: Long
    )(streamFactory: (Long, Long) => js.Dynamic): Unit
    def closeServer(server: Option[js.Dynamic]): IO[Unit]
    def closeServerNoWait(server: Option[js.Dynamic]): IO[Unit]

    import support.*

    def ensureLocalMediaServer: IO[String] =
      localMediaBaseUrl match
        case Some(baseUrl) => IO.pure(baseUrl)
        case None => createLocalMediaServer

    def createLocalMediaServer: IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: js.Dynamic, response: js.Dynamic) => serveLocalMediaRequest(request, response))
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
              val baseUrl = s"http://127.0.0.1:${address.port.asInstanceOf[Int]}"
              setLocalMediaServer(Some(server))
              setLocalMediaBaseUrl(Some(baseUrl))
              callback(Right(baseUrl))
            )
            .asInstanceOf[js.Function0[Unit]]
        )
      }

    def localMediaUrl(value: String): IO[String] =
      ensureLocalMediaServer.map { baseUrl =>
        val encodedPath = encodeLocalMediaPath(value)
        val suffix = if encodedPath.startsWith("/") then encodedPath else s"/$encodedPath"
        s"$baseUrl/local/$localMediaToken$suffix"
      }

    def localDirectItem(name: String, value: String, sourceType: String, isHls: Boolean = false): IO[SourceItem] =
      localMediaUrl(value).map { playbackUrl =>
        directItem(name, playbackUrl, sourceType, path = Some(value), isHls = isHls)
      }

    def localSubtitleCandidate(value: String): IO[SubtitleCandidate] =
      localMediaUrl(value).map { sourceUrl =>
        SubtitleCandidate(
          id = RandomUUID(),
          name = basename(value),
          sourceUrl = sourceUrl,
          kind = "external",
          language = None
        )
      }

    def resolveLocalPlayableItem(value: String): IO[SourceItem] =
      localDirectItem(basename(value), value, "local")

    def compatibilityItem(value: String): IO[SourceItem] =
      ensureCompatibilitySession(value).flatMap { session =>
        compatibilityPlaybackUrl(session.sessionId).map { playbackUrl =>
          directItem(
            name = basename(value),
            playbackUrl = playbackUrl,
            sourceType = "local-compat",
            path = Some(value),
            isHls = false
          )
        }
      }

    def compatibilityPlaybackUrl(sessionId: String): IO[String] =
      ensureLocalMediaServer.map(baseUrl => s"$baseUrl/compat/$sessionId/compat.mp4")

    def ensureCompatibilitySession(sourcePath: String): IO[CompatibilitySession] =
      IO(compatibilitySourceIndex.get(sourcePath).flatMap(compatibilitySessions.get)).flatMap {
        case Some(session) => IO.pure(session)
        case None => createCompatibilitySession(sourcePath)
      }

    def createCompatibilitySession(sourcePath: String): IO[CompatibilitySession] =
      ffmpegPath match
        case None =>
          IO.raiseError(new RuntimeException("removed-package is unavailable, so unsupported audio cannot be transcoded."))
        case Some(binaryPath) =>
          for
            sessionId <- IO(RandomUUID())
            tempDir <- mkTempDir("metals-media-player-compat-")
            outputPath = resolvePath(tempDir, "compat.mp4")
            session <- spawnCompatibilitySession(sessionId, sourcePath, tempDir, outputPath, binaryPath)
            _ <- awaitCompatibilityOutput(session)
            _ <- IO {
              setCompatibilitySessions(compatibilitySessions.updated(sessionId, session))
              setCompatibilitySourceIndex(compatibilitySourceIndex.updated(sourcePath, sessionId))
            }
          yield session

    def mkTempDir(prefix: String): IO[String] =
      promiseToIO(
        fsPromises
          .mkdtemp(pathModule.join(tmpDir, prefix).asInstanceOf[String])
          .asInstanceOf[js.Promise[String]]
      )

    def spawnCompatibilitySession(
        sessionId: String,
        sourcePath: String,
        tempDir: String,
        outputPath: String,
        binaryPath: String
    ): IO[CompatibilitySession] =
      IO {
        val stderr = new StringBuilder
        val child = childProcessModule.spawn(
          binaryPath,
          js.Array(
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            sourcePath,
            "-map",
            "0:v:0",
            "-map",
            "0:a:0?",
            "-c:v",
            "copy",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-sn",
            "-dn",
            "-movflags",
            "+faststart",
            outputPath
          ),
          js.Dynamic.literal(stdio = js.Array("ignore", "ignore", "pipe"))
        )

        child.stderr.on(
          "data",
          js.Any
            .fromFunction1((chunk: js.Any) =>
              if stderr.length < 4000 then stderr.append(chunk.toString)
            )
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )

        CompatibilitySession(
          sessionId = sessionId,
          sourcePath = sourcePath,
          tempDir = tempDir,
          outputPath = outputPath,
          process = child,
          stderr = stderr
        )
      }

    def awaitCompatibilityExit(session: CompatibilitySession): IO[Int] =
      IO.async_[Int] { callback =>
        val process = session.process
        val closeListener =
          js.Any
            .fromFunction2((code: js.Any, _: js.Any) =>
              val exitCode =
                if js.isUndefined(code) || code == null then 0
                else code.toString.toIntOption.getOrElse(0)
              callback(Right(exitCode))
            )
            .asInstanceOf[js.Function2[js.Any, js.Any, Unit]]
        val errorListener =
          js.Any
            .fromFunction1((error: js.Any) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Any, Unit]]

        process.once("close", closeListener)
        process.once("error", errorListener)
      }

    def awaitCompatibilityOutput(session: CompatibilitySession): IO[Unit] =
      awaitCompatibilityExit(session).flatMap { exitCode =>
        if exitCode != 0 then
          IO.raiseError(
            new RuntimeException(
              nonBlank(session.stderr.toString.trim).getOrElse(s"Compatibility transcode exited with code $exitCode.")
            )
          )
        else
          stat(session.outputPath).flatMap {
            case Some(_) => IO.unit
            case None =>
              IO.raiseError(new RuntimeException("Compatibility transcode finished without producing compat.mp4."))
          }
      }

    def serveLocalMediaRequest(request: js.Dynamic, response: js.Dynamic): Unit =
      writeCorsHeaders(response)
      if request.method.toString == "OPTIONS" then
        response.writeHead(204)
        response.end()
      else
        val url = newUrl(request.url.toString, Some("http://127.0.0.1"))
        decodeCompatibilityRequest(url.pathname.toString)
          .orElse(decodeLocalMediaPath(url.pathname.toString).map(localPath => Left(localPath)))
          match
            case None =>
              response.writeHead(404)
              response.end("Not found")
            case Some(Left(localPath)) =>
              runDetached(s"serve local file: ${basename(localPath)}")(serveLocalFile(localPath, request, response))
            case Some(Right((session, relativePath))) =>
              runDetached(s"serve compatibility file: $relativePath")(serveCompatibilityFile(session, relativePath, request, response))

    def serveLocalFile(localPath: String, request: js.Dynamic, response: js.Dynamic): IO[Unit] =
      serveFilesystemPath(localPath, request, response, directoryMessage = "Directories are not supported")

    def serveCompatibilityFile(
        session: CompatibilitySession,
        relativePath: String,
        request: js.Dynamic,
        response: js.Dynamic
    ): IO[Unit] =
      serveFilesystemPath(resolvePath(session.tempDir, relativePath), request, response, directoryMessage = "Compatibility stream directories are not supported")

    def serveFilesystemPath(
        filePath: String,
        request: js.Dynamic,
        response: js.Dynamic,
        directoryMessage: String
    ): IO[Unit] =
      stat(filePath)
        .flatMap {
          case None =>
            IO {
              response.writeHead(404)
              response.end("Unknown file")
              ()
            }
          case Some(entry) if isDirectory(entry) =>
            IO {
              response.writeHead(403)
              response.end(directoryMessage)
              ()
            }
          case Some(entry) =>
            val length = optDouble(entry, "size").getOrElse(0d).toLong
            IO {
              serveRangedContent(request, response, basename(filePath), length) { (start, end) =>
                fsModule.createReadStream(filePath, js.Dynamic.literal(start = start, end = end))
              }
            }
        }
        .handleErrorWith { error =>
          IO {
            val headersSent = response.selectDynamic("headersSent").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
            val writableEnded = response.selectDynamic("writableEnded").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
            if !headersSent && !writableEnded then
              response.writeHead(500)
              response.end(nonBlank(error.getMessage).getOrElse("Failed to stream file"))
            ()
          }
        }

    def closeLocalMediaServer: IO[Unit] =
      closeServer(localMediaServer) *> IO {
        setLocalMediaServer(None)
        setLocalMediaBaseUrl(None)
      }

    def closeLocalMediaServerFast: IO[Unit] =
      closeServerNoWait(localMediaServer) *> IO {
        setLocalMediaServer(None)
        setLocalMediaBaseUrl(None)
      }

    def closeCompatibilitySessions: IO[Unit] =
      IO(compatibilitySessions.values.toList).flatMap(_.traverse_(destroyCompatibilitySession)) *> IO {
        setCompatibilitySessions(Map.empty)
        setCompatibilitySourceIndex(Map.empty)
      }

    def closeCompatibilitySessionsFast: IO[Unit] =
      IO {
        val activeSessions = compatibilitySessions.values.toList
        setCompatibilitySessions(Map.empty)
        setCompatibilitySourceIndex(Map.empty)
        activeSessions
      }.flatMap(_.traverse_(destroyCompatibilitySessionFast))

    def destroyCompatibilitySession(session: CompatibilitySession): IO[Unit] =
      IO {
        val kill = session.process.selectDynamic("kill")
        if !js.isUndefined(kill) && kill != null then
          try kill.call(session.process, "SIGKILL")
          catch case _: Throwable => ()
      } *> promiseToIO(
        fsPromises
          .rm(session.tempDir, js.Dynamic.literal(recursive = true, force = true))
          .asInstanceOf[js.Promise[js.Any]]
      ).handleErrorWith(error => shellDebug(s"compatibility cleanup failed for ${session.sessionId}: ${errorText(error)}")).void

    def destroyCompatibilitySessionFast(session: CompatibilitySession): IO[Unit] =
      IO {
        val kill = session.process.selectDynamic("kill")
        if !js.isUndefined(kill) && kill != null then
          try kill.call(session.process, "SIGKILL")
          catch case _: Throwable => ()
      } *> IO {
        runDetached(s"compatibility cleanup ${session.sessionId}")(
          promiseToIO(
            fsPromises
              .rm(session.tempDir, js.Dynamic.literal(recursive = true, force = true))
              .asInstanceOf[js.Promise[js.Any]]
          ).handleErrorWith(error => shellDebug(s"compatibility cleanup failed for ${session.sessionId}: ${errorText(error)}")).void
        )
      }
