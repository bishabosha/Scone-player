package metalsmediaplayer.shell

import cats.effect.{IO, Ref}
import metalsmediaplayer.shared.*

import scala.scalajs.js

final class ElectronShellState private (
    val rendererReady: Ref[IO, Boolean],
    val pendingLaunchInputs: Ref[IO, List[String]],
    val sessions: Ref[IO, Map[String, TorrentSession]],
    val powerBlockerId: Ref[IO, Option[Int]],
    val localMediaToken: String
):
  var mainWindow: Option[js.Dynamic] = None
  var localMediaServer: Option[js.Dynamic] = None
  var localMediaBaseUrl: Option[String] = None
  var compatibilitySessions: Map[String, CompatibilitySession] = Map.empty
  var compatibilitySourceIndex: Map[String, String] = Map.empty
  var attachedWindow: Option[js.Dynamic] = None
  var attachedPlayerPluginId: Option[String] = None
  var attachedListeners: List[() => Unit] = Nil
  var quitRequested: Boolean = false
  var activePlayerPluginId: Option[String] = None
  var currentPlayerItem: Option[SourceItem] = None
  var currentPlayerLoadRequestId: Option[Long] = None

object ElectronShellState:
  def create(): ElectronShellState =
    ElectronShellState(
      rendererReady = Ref.unsafe[IO, Boolean](false),
      pendingLaunchInputs = Ref.unsafe[IO, List[String]](Nil),
      sessions = Ref.unsafe[IO, Map[String, TorrentSession]](Map.empty),
      powerBlockerId = Ref.unsafe[IO, Option[Int]](None),
      localMediaToken = RandomUUID()
    )
