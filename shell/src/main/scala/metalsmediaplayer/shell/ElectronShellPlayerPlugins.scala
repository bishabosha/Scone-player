package metalsmediaplayer.shell

import cats.effect.IO
import cats.syntax.all.*
import metalsmediaplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*

private[shell] object ElectronShellPlayerPlugins:
  trait PlayerPlugin:
    def descriptor: PlayerPluginDescriptor

    def attach(windowHandle: js.Any): IO[Unit]
    def syncToHost(): IO[Unit]
    def dispose(): IO[Unit]
    def setVisible(visible: Boolean): IO[Unit]

    def prepare(item: SourceItem): IO[Unit]
    def play(): IO[Unit]
    def pause(): IO[Unit]
    def stop(): IO[Unit]
    def seekRelative(deltaSeconds: Double): IO[Unit]
    def setTime(seconds: Double): IO[Unit]
    def setVolume(volume: Double): IO[Unit]
    def setMuted(muted: Boolean): IO[Unit]
    def selectAudio(trackId: String): IO[Unit]
    def selectSubtitle(trackId: String): IO[Unit]
    def addSubtitle(candidate: SubtitleCandidate): IO[Unit]
    def snapshot(includeTracks: Boolean): IO[PlaybackSnapshot]

  private final class JsDiscoveredPlayerPlugin(bridge: DiscoveredPlayerPluginBridge) extends PlayerPlugin:
    override val descriptor: PlayerPluginDescriptor =
      PlayerPluginDescriptor(
        id = bridge.id,
        name = bridge.name,
        kind = bridge.kind,
        bundled = bridge.bundled,
        available = bridge.available.toOption.getOrElse(true)
      )

    private def decodeSnapshot(raw: String): IO[PlaybackSnapshot] =
      IO.fromEither(
        JsonSupport
          .fromJson[PlaybackSnapshot](raw)
          .leftMap(message => new RuntimeException(s"Could not decode snapshot for player plugin '${descriptor.id}': $message"))
      ).map(_.copy(pluginId = Some(descriptor.id)))

    override def attach(windowHandle: js.Any): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.attach(windowHandle)).void

    override def syncToHost(): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.syncToHost()).void

    override def dispose(): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.dispose()).void

    override def setVisible(visible: Boolean): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.setVisible(visible)).void

    override def prepare(item: SourceItem): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.prepare(JsonSupport.toJson(item))).void

    override def play(): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.play()).void

    override def pause(): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.pause()).void

    override def stop(): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.stop()).void

    override def seekRelative(deltaSeconds: Double): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.seekRelative(deltaSeconds)).void

    override def setTime(seconds: Double): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.setTime(seconds)).void

    override def setVolume(volume: Double): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.setVolume(volume)).void

    override def setMuted(muted: Boolean): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.setMuted(muted)).void

    override def selectAudio(trackId: String): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.selectAudio(trackId)).void

    override def selectSubtitle(trackId: String): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.selectSubtitle(trackId)).void

    override def addSubtitle(candidate: SubtitleCandidate): IO[Unit] =
      ElectronShellSupport.promiseToIO(bridge.addSubtitle(JsonSupport.toJson(candidate))).void

    override def snapshot(includeTracks: Boolean): IO[PlaybackSnapshot] =
      ElectronShellSupport.promiseToIO(bridge.snapshot(includeTracks)).flatMap(decodeSnapshot)

  def discover(): Vector[PlayerPlugin] =
    Option(js.Dynamic.global.selectDynamic("__playerPlugins"))
      .filterNot(value => js.isUndefined(value) || value == null)
      .map(_.asInstanceOf[js.Array[DiscoveredPlayerPluginBridge]].toVector.map(new JsDiscoveredPlayerPlugin(_)))
      .getOrElse(Vector.empty)

  def loadErrors(): Vector[String] =
    Option(js.Dynamic.global.selectDynamic("__playerPluginLoadErrors"))
      .filterNot(value => js.isUndefined(value) || value == null)
      .map(_.asInstanceOf[js.Array[String]].toVector)
      .getOrElse(Vector.empty)

  def defaultPlugin(plugins: Seq[PlayerPlugin]): Option[PlayerPlugin] =
    plugins.headOption
