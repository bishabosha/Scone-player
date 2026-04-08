package metalsmediaplayer.shell

import cats.effect.{IO, IOApp}
import cats.effect.std.{Dispatcher, Queue}

object ElectronShellMain extends IOApp.Simple:
  def run: IO[Unit] =
    Dispatcher.parallel[IO].use { dispatcher =>
      Queue.unbounded[IO, IO[Unit]].flatMap { callbackQueue =>
        val runtime = ElectronShellRuntime(dispatcher, callbackQueue)
        runtime.start *> IO.never
      }
    }
