package metalsmediaplayer.shared

import scala.scalajs.js

type PlayerPluginRegistration = DiscoveredPlayerPluginBridge | Null
type PlayerPluginRegistrationResult = PlayerPluginRegistration | js.Promise[PlayerPluginRegistration]

@js.native
trait PlayerPluginMainEntries extends js.Object:
  val dev: js.UndefOr[String] = js.native
  val prod: js.UndefOr[String] = js.native

@js.native
trait PlayerPluginManifest extends js.Object:
  val id: String = js.native
  val name: js.UndefOr[String] = js.native
  val kind: js.UndefOr[String] = js.native
  val bundled: js.UndefOr[Boolean] = js.native
  val main: js.UndefOr[String | PlayerPluginMainEntries] = js.native

trait PlayerPluginLoadContext extends js.Object:
  val app: js.Any
  val appRoot: String
  val isPackaged: Boolean
  val pluginDir: String
  val process: js.Dynamic
  val require: js.Function1[String, js.Any]
  val resourcesPath: String
  val manifest: PlayerPluginManifest

trait DiscoveredPlayerPluginBridge extends js.Object:
  val id: String
  val name: String
  val kind: String
  val bundled: Boolean
  val available: js.UndefOr[Boolean]

  def attach(handle: js.Any): js.Promise[Unit]
  def syncToHost(): js.Promise[Unit]
  def dispose(): js.Promise[Unit]
  def setVisible(visible: Boolean): js.Promise[Unit]
  def prepare(itemJson: String): js.Promise[Unit]
  def play(): js.Promise[Unit]
  def pause(): js.Promise[Unit]
  def stop(): js.Promise[Unit]
  def seekRelative(deltaSeconds: Double): js.Promise[Unit]
  def setTime(seconds: Double): js.Promise[Unit]
  def setVolume(volume: Double): js.Promise[Unit]
  def setMuted(muted: Boolean): js.Promise[Unit]
  def selectAudio(trackId: String): js.Promise[Unit]
  def selectSubtitle(trackId: String): js.Promise[Unit]
  def addSubtitle(candidateJson: String): js.Promise[Unit]
  def snapshot(includeTracks: Boolean): js.Promise[String]

@js.native
trait PlayerPluginModule extends js.Object:
  def register(context: PlayerPluginLoadContext): PlayerPluginRegistrationResult = js.native

@js.native
trait PlayerPluginDiscoveryContext extends js.Object:
  val app: js.Any = js.native
  val appRoot: String = js.native
  val importModule: js.Function1[String, js.Promise[PlayerPluginModule]] = js.native
  val isPackaged: Boolean = js.native
  val process: js.Dynamic = js.native
  val require: js.Function1[String, js.Any] = js.native
  val resourcesPath: String = js.native

trait PlayerPluginDiscoveryResult extends js.Object:
  val plugins: js.Array[DiscoveredPlayerPluginBridge]
  val loadErrors: js.Array[String]
