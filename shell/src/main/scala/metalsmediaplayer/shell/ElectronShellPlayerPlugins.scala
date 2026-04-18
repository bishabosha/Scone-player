package metalsmediaplayer.shell

import cats.effect.IO
import metalsmediaplayer.shared.*

import scala.scalajs.js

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

  def defaultPlugin(plugins: Seq[PlayerPlugin]): Option[PlayerPlugin] =
    plugins.headOption
