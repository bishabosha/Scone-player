package metalsmediaplayer.preload

import scala.scalajs.js
import scala.scalajs.js.annotation.JSImport

@js.native
@JSImport("electron", JSImport.Namespace)
object ElectronModule extends js.Object:
  val contextBridge: js.Dynamic = js.native
  val ipcRenderer: js.Dynamic = js.native
