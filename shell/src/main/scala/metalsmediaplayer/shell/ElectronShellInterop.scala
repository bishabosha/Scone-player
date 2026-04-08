package metalsmediaplayer.shell

import metalsmediaplayer.shared.SourceItem
import metalsmediaplayer.shared.ProgressSpan
import metalsmediaplayer.shared.TorrentStatus

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val app: js.Dynamic = js.native
  val BrowserWindow: js.Dynamic = js.native
  val Menu: js.Dynamic = js.native
  val clipboard: js.Dynamic = js.native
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
@JSImport("removed-package", JSImport.Default)
object FFmpegStatic extends js.Any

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
@JSImport("node:fs", JSImport.Namespace)
object FsModule extends js.Object

@js.native
@JSImport("node:http", JSImport.Namespace)
object HttpModule extends js.Object

@js.native
@JSImport("node:os", JSImport.Namespace)
object OsModule extends js.Object

@js.native
@JSImport("node:child_process", JSImport.Namespace)
object ChildProcessModule extends js.Object

@js.native
@JSImport("node:url", JSImport.Namespace)
object UrlModule extends js.Object

@js.native
trait NativePlayerAddon extends js.Object:
  def attach(handle: js.Any): Unit = js.native
  def syncToHost(): Unit = js.native
  def dispose(): Unit = js.native
  def setVisible(visible: Boolean): Unit = js.native
  def load(targetType: Int, target: String, options: js.Array[String], subtitleUris: js.Array[String]): Unit = js.native
  def play(): Unit = js.native
  def pause(): Unit = js.native
  def stop(): Unit = js.native
  def seekRelative(deltaSeconds: Double): Unit = js.native
  def setTime(seconds: Double): Unit = js.native
  def setVolume(volume: Double): Unit = js.native
  def setMuted(muted: Boolean): Unit = js.native
  def selectAudio(trackId: Int): Unit = js.native
  def selectSubtitle(trackId: Int): Unit = js.native
  def addSubtitle(uri: String): Unit = js.native
  def snapshot(includeTracks: Boolean): String = js.native

final case class TorrentSession(
    sessionId: String,
    torrent: js.Dynamic,
    var server: Option[js.Dynamic],
    var baseUrl: Option[String],
    var activeFileIndex: Int,
    var playableItems: List[SourceItem],
    var status: TorrentStatus,
    var lastStatusEmitAt: Long,
    var cachedAvailableRanges: List[ProgressSpan],
    var lastAvailableRangesAt: Long,
    var availableRangesFileIndex: Int,
    var pendingStatusRefresh: Option[(String, String, Long)],
    var statusRefreshWorkerScheduled: Boolean
)

final case class CompatibilitySession(
    sessionId: String,
    sourcePath: String,
    tempDir: String,
    outputPath: String,
    process: js.Dynamic,
    stderr: StringBuilder
)
