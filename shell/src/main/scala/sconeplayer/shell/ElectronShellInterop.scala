package sconeplayer.shell

import sconeplayer.shared.SourceItem
import sconeplayer.shared.ProgressSpan
import sconeplayer.shared.TorrentStatus
import sconeplayer.shared.DiscoveredPlayerPluginBridge

import scala.scalajs.js
import scala.scalajs.js.annotation.{JSImport, JSName}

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
class WebTorrent(options: js.UndefOr[WebTorrentOptions] = js.undefined) extends js.Object:
  def add(torrentId: String): WebTorrentTorrent = js.native
  def destroy(callback: js.Function0[Unit]): Unit = js.native

final class WebTorrentOptions(
    val dht: Boolean,
    val tracker: Boolean,
    val utp: Boolean,
    val maxConns: Int
) extends js.Object

@js.native
trait WebTorrentTorrent extends js.Object:
  val files: js.Array[WebTorrentFile] = js.native
  val bitfield: WebTorrentBitfield = js.native
  val name: String = js.native
  val pieceLength: Double = js.native
  val lastPieceLength: Double = js.native
  val pieces: js.Array[js.Any] = js.native
  val progress: Double = js.native
  val downloadSpeed: Double = js.native
  val uploadSpeed: Double = js.native
  val numPeers: Int = js.native
  val infoHash: String = js.native
  def critical(start: Int, end: Int): Unit = js.native
  def destroy(callback: js.Function0[Unit]): Unit = js.native
  def on(event: String, listener: js.Function0[Unit]): Unit = js.native
  def on(event: String, listener: js.Function1[js.Any, Unit]): Unit = js.native

@js.native
trait WebTorrentFile extends js.Object:
  val name: String = js.native
  val length: Double = js.native
  val downloaded: Double = js.native
  val offset: Double = js.native
  @JSName("_startPiece")
  val startPiece: Int = js.native
  @JSName("_endPiece")
  val endPiece: Int = js.native
  def select(priority: Int): Unit = js.native
  def deselect(): Unit = js.native
  def createReadStream(options: NodeReadStreamOptions): NodeReadableStream = js.native

@js.native
trait WebTorrentBitfield extends js.Object:
  def get(pieceIndex: Int): Boolean = js.native

@js.native
trait WebTorrentEventError extends js.Object:
  val message: String = js.native

@js.native
@JSImport("youtube-dl-exec", JSImport.Default)
object YoutubeDl extends js.Object:
  def apply(url: String, options: js.Any): js.Promise[String] = js.native

@js.native
@JSImport("ffprobe-static", JSImport.Default)
object FFProbeStatic extends js.Object:
  val path: js.UndefOr[String] = js.native

@js.native
@JSImport("mime-types", JSImport.Namespace)
object MimeModule extends js.Object:
  def lookup(name: String): js.Any = js.native

@js.native
trait NodePathFacade extends js.Object:
  def extname(path: String): String = js.native
  def basename(path: String): String = js.native
  def dirname(path: String): String = js.native
  def resolve(paths: String*): String = js.native
  def join(paths: String*): String = js.native

@js.native
trait NodeFsPromisesFacade extends js.Object:
  def appendFile(path: String, data: String, encoding: String): js.Promise[js.Any] = js.native
  def readFile(path: String, encoding: String): js.Promise[String] = js.native
  def writeFile(path: String, data: String, encoding: String): js.Promise[js.Any] = js.native

@js.native
trait NodeFsFacade extends js.Object:
  def stat(path: String, callback: js.Function2[js.Any, NodeFsStats, Unit]): Unit = js.native
  def createReadStream(path: String, options: NodeReadStreamOptions): NodeReadableStream = js.native

@js.native
trait NodeFsStats extends js.Object:
  val size: Double = js.native
  def isDirectory(): Boolean = js.native

final class NodeReadStreamOptions(startValue: Long, endValue: Long) extends js.Object:
  val start: Double = startValue.toDouble
  val end: Double = endValue.toDouble

@js.native
trait NodeReadableStream extends js.Object:
  def on(event: String, listener: js.Function1[js.Any, Unit]): Unit = js.native
  def once(event: String, listener: js.Function1[js.Any, Unit]): Unit = js.native
  def pipe(destination: js.Any): Unit = js.native
  def destroy(): Unit = js.native

@js.native
trait NodeHttpFacade extends js.Object:
  def createServer(listener: js.Function2[NodeHttpIncomingMessage, NodeHttpServerResponse, Unit]): NodeHttpServer =
    js.native

@js.native
trait NodeHttpServer extends js.Object:
  def once(event: String, listener: js.Function1[js.Any, Unit]): Unit = js.native
  def listen(port: Int, host: String, callback: js.Function0[Unit]): Unit = js.native
  def address(): NodeHttpServerAddress = js.native
  def close(callback: js.Function0[Unit]): Unit = js.native

@js.native
trait NodeHttpServerAddress extends js.Object:
  val port: Int = js.native

@js.native
trait NodeHttpIncomingMessage extends js.Object:
  val method: String = js.native
  val url: String = js.native
  val headers: NodeIncomingHttpHeaders = js.native

@js.native
trait NodeIncomingHttpHeaders extends js.Object:
  val range: js.UndefOr[String] = js.native

@js.native
trait NodeHttpServerResponse extends js.Object:
  val headersSent: Boolean = js.native
  val writableEnded: Boolean = js.native
  val destroyed: Boolean = js.native
  def setHeader(name: String, value: String): Unit = js.native
  def writeHead(statusCode: Int): Unit = js.native
  def end(data: js.UndefOr[String] = js.undefined): Unit = js.native
  def once(event: String, listener: js.Function0[Unit]): Unit = js.native

@js.native
trait NodeOsFacade extends js.Object:
  def tmpdir(): String = js.native

@js.native
trait NodeChildProcessFacade extends js.Object:
  def spawn(command: String, args: js.Array[String]): NodeChildProcess = js.native

@js.native
trait NodeChildProcess extends js.Object:
  val stdout: NodeReadableStream = js.native
  def on(event: String, listener: js.Function1[js.Any, Unit]): Unit = js.native

@js.native
trait NodeUrlFacade extends js.Object:
  def fileURLToPath(value: String): String = js.native

@js.native
@JSImport("node:crypto", "randomUUID")
object RandomUUID extends js.Function0[String]:
  override def apply(): String = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
object NodePathModule extends NodePathFacade

@js.native
@JSImport("node:fs/promises", JSImport.Namespace)
object FsPromisesModule extends NodeFsPromisesFacade

@js.native
@JSImport("node:fs", JSImport.Namespace)
object FsModule extends NodeFsFacade

@js.native
@JSImport("node:http", JSImport.Namespace)
object HttpModule extends NodeHttpFacade

@js.native
@JSImport("node:os", JSImport.Namespace)
object OsModule extends NodeOsFacade

@js.native
@JSImport("node:child_process", JSImport.Namespace)
object ChildProcessModule extends NodeChildProcessFacade

@js.native
@JSImport("node:url", JSImport.Namespace)
object UrlModule extends NodeUrlFacade

final case class TorrentSession(
    sessionId: String,
    torrent: WebTorrentTorrent,
    var server: Option[NodeHttpServer],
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
