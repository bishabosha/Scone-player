package metalsmediaplayer.shell

import cats.effect.IO
import cats.effect.std.{Dispatcher, Queue}
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

private[shell] final class ElectronShellRuntimeKernel(
    val dispatcher: Dispatcher[IO],
    callbackQueue: Queue[IO, IO[Unit]],
    val state: ElectronShellState,
    support: ElectronShellRuntimeSupportBridge,
    val app: js.Dynamic,
    val ipcMain: js.Dynamic,
    val dialog: js.Dynamic,
    val menu: js.Dynamic,
    val powerSaveBlocker: js.Dynamic,
    val nativeAddon: NativePlayerAddon
):
  import support.*

  def errorText(error: Throwable): String =
    Option(error.getMessage).filter(_.nonEmpty).getOrElse(error.toString)

  def shellDebug(message: String): IO[Unit] =
    IO {
      val stamp = new js.Date().toISOString().substring(11, 23)
      s"$stamp shell $message"
    }.flatMap { entry =>
      appendDebugLog(entry).handleErrorWith { error =>
        IO(js.Dynamic.global.console.error("[metals-media-player] shell debug log append failed", error.asInstanceOf[js.Any]))
      }
    }

  def runDetached(label: String)(effect: IO[Unit]): Unit =
    dispatcher.unsafeRunAndForget(
      effect.handleErrorWith { error =>
        IO(js.Dynamic.global.console.error(s"[metals-media-player] $label failed: ${errorText(error)}", error.asInstanceOf[js.Any]))
          .handleErrorWith(_ => IO.unit) *>
          shellDebug(s"$label failed: ${errorText(error)}").handleErrorWith(_ => IO.unit)
      }
    )

  def enqueueCallback(effect: IO[Unit]): Unit =
    runDetached("callback enqueue")(callbackQueue.offer(effect))

  def callbackWorker: IO[Unit] =
    callbackQueue.take
      .flatMap { task =>
        task.handleErrorWith { error =>
          shellDebug(s"callback failure: ${errorText(error)}")
        }
      }
      .foreverM

  def sendRendererEvent(envelope: ShellEventEnvelope): IO[Unit] =
    state.rendererReady.get.flatMap { ready =>
      IO {
        if ready then
          state.mainWindow.foreach(_.webContents.send("app:event", JsonSupport.toJson(envelope)))
      }
    }

  def sendShellCommand(name: String): IO[Unit] =
    sendRendererEvent(ShellEventEnvelope(`type` = "command", name = Some(name)))

  def copyText(value: String): IO[Unit] =
    IO(ElectronModule.clipboard.writeText(value)).void

  def appendDebugLog(value: String): IO[Unit] =
    promiseToIO(fsPromises.appendFile(debugLogPath, s"$value\n", "utf8").asInstanceOf[js.Promise[js.Any]]).void

  def serveRangedContent(
      request: js.Dynamic,
      response: js.Dynamic,
      name: String,
      length: Long
  )(streamFactory: (Long, Long) => js.Dynamic): Unit =
    if length <= 0 then
      response.writeHead(404)
      response.end("Empty file")
    else
      val rangeInfo = parseRangeHeader(optString(request.headers, "range"), length)
      val start = rangeInfo._1
      val end = rangeInfo._2
      val partial = rangeInfo._3
      val chunkSize = end - start + 1
      val contentType = MimeModule.lookup(name).toString

      response.setHeader("Accept-Ranges", "bytes")
      response.setHeader("Content-Type", if contentType == "false" then "application/octet-stream" else contentType)
      response.setHeader("Content-Length", chunkSize.toString)

      if partial then
        response.setHeader("Content-Range", s"bytes $start-$end/$length")
        response.writeHead(206)
      else response.writeHead(200)

      if request.method.toString == "HEAD" then response.end()
      else
        val stream = streamFactory(start, end)

        response.once(
          "close",
          js.Any
            .fromFunction0(() =>
              val destroy = stream.selectDynamic("destroy")
              if !js.isUndefined(destroy) && destroy != null then destroy.call(stream)
            )
            .asInstanceOf[js.Function0[Unit]]
        )

        stream.once(
          "error",
          js.Any
            .fromFunction1((_: js.Dynamic) =>
              val writableEnded =
                response.selectDynamic("writableEnded").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)
              val destroyed =
                response.selectDynamic("destroyed").asInstanceOf[js.UndefOr[Boolean]].toOption.getOrElse(false)

              if !writableEnded && !destroyed then
                response.writeHead(499)
                response.end()
            )
            .asInstanceOf[js.Function1[js.Dynamic, Unit]]
        )

        stream.pipe(response)
