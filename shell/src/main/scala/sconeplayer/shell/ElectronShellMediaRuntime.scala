package sconeplayer.shell

import cats.effect.IO
import cats.syntax.all.*
import sconeplayer.shared.*

import scala.scalajs.js

object ElectronShellMediaRuntime:
  trait Support:
    def httpModule: NodeHttpFacade
    def fsModule: NodeFsFacade

    def promiseToIO[A](promise: js.Promise[A]): IO[A]
    def basename(value: String): String
    def newUrl(value: String, base: Option[String] = None): js.Dynamic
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
    def writeCorsHeaders(response: NodeHttpServerResponse): Unit

  trait Context:
    val support: Support
    def localMediaToken: String

    def localMediaServer: Option[NodeHttpServer]
    def setLocalMediaServer(value: Option[NodeHttpServer]): Unit
    def localMediaBaseUrl: Option[String]
    def setLocalMediaBaseUrl(value: Option[String]): Unit

    def runDetached(label: String)(effect: IO[Unit]): Unit
    def stat(value: String): IO[Option[NodeFsStats]]
    def isDirectory(entry: NodeFsStats): Boolean
    def serveRangedContent(
        request: NodeHttpIncomingMessage,
        response: NodeHttpServerResponse,
        name: String,
        length: Long
    )(streamFactory: (Long, Long) => NodeReadableStream): Unit
    def closeServer(server: Option[NodeHttpServer]): IO[Unit]
    def closeServerNoWait(server: Option[NodeHttpServer]): IO[Unit]

    import support.*

    def ensureLocalMediaServer: IO[String] =
      localMediaBaseUrl match
        case Some(baseUrl) => IO.pure(baseUrl)
        case None => createLocalMediaServer

    def createLocalMediaServer: IO[String] =
      IO.async_[String] { callback =>
        val server = httpModule.createServer(
          js.Any
            .fromFunction2((request: NodeHttpIncomingMessage, response: NodeHttpServerResponse) =>
              serveLocalMediaRequest(request, response)
            )
            .asInstanceOf[js.Function2[NodeHttpIncomingMessage, NodeHttpServerResponse, Unit]]
        )

        server.once(
          "error",
          js.Any
            .fromFunction1((error: js.Any) => callback(Left(js.JavaScriptException(error))))
            .asInstanceOf[js.Function1[js.Any, Unit]]
        )
        server.listen(
          0,
          "127.0.0.1",
          js.Any
            .fromFunction0(() =>
              val address = server.address()
              val baseUrl = s"http://127.0.0.1:${address.port}"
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

    def serveLocalMediaRequest(request: NodeHttpIncomingMessage, response: NodeHttpServerResponse): Unit =
      writeCorsHeaders(response)
      if request.method.toString == "OPTIONS" then
        response.writeHead(204)
        response.end()
      else
        val url = newUrl(request.url.toString, Some("http://127.0.0.1"))
        decodeLocalMediaPath(url.pathname.toString) match
          case None =>
            response.writeHead(404)
            response.end("Not found")
          case Some(localPath) =>
            runDetached(s"serve local file: ${basename(localPath)}")(serveLocalFile(localPath, request, response))

    def serveLocalFile(localPath: String, request: NodeHttpIncomingMessage, response: NodeHttpServerResponse): IO[Unit] =
      serveFilesystemPath(localPath, request, response, directoryMessage = "Directories are not supported")

    def serveFilesystemPath(
        filePath: String,
        request: NodeHttpIncomingMessage,
        response: NodeHttpServerResponse,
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
            val length = entry.size.toLong
            IO {
              serveRangedContent(request, response, basename(filePath), length) { (start, end) =>
                fsModule.createReadStream(filePath, new NodeReadStreamOptions(start, end))
              }
            }
        }
        .handleErrorWith { error =>
          IO {
            if !response.headersSent && !response.writableEnded then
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
