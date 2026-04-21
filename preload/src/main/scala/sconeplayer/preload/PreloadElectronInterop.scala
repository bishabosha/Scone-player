package sconeplayer.preload

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val contextBridge: ContextBridge = js.native
  val ipcRenderer: IpcRenderer = js.native

@js.native
trait ContextBridge extends js.Object:
  def exposeInMainWorld(apiKey: String, api: js.Any): Unit = js.native

@js.native
trait IpcRenderer extends js.Object:
  def invoke(channel: String, args: js.Any*): js.Promise[js.Any] = js.native
  def on[A](
      channel: String,
      listener: js.Function2[js.Any, A, Unit]
  ): IpcRenderer = js.native
  def removeListener[A](
      channel: String,
      listener: js.Function2[js.Any, A, Unit]
  ): IpcRenderer = js.native
