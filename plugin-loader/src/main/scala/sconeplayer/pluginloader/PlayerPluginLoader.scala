package sconeplayer.pluginloader

import sconeplayer.shared.*

import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.{JSImport, JSExportTopLevel}

@js.native
@JSImport("node:fs", JSImport.Namespace)
private object FsModule extends js.Object:
  def existsSync(path: String): Boolean = js.native
  def readdirSync(path: String, options: js.Object): js.Array[NodeDirEntry] = js.native
  def readFileSync(path: String, encoding: String): String = js.native
  def statSync(path: String): NodeStat = js.native

@js.native
private trait NodeDirEntry extends js.Object:
  val name: String = js.native
  def isDirectory(): Boolean = js.native
  def isSymbolicLink(): Boolean = js.native

@js.native
private trait NodeStat extends js.Object:
  def isDirectory(): Boolean = js.native

@js.native
@JSImport("node:path", JSImport.Namespace)
private object PathModule extends js.Object:
  def basename(path: String): String = js.native
  def join(paths: String*): String = js.native
  def resolve(paths: String*): String = js.native

@js.native
@JSImport("node:url", JSImport.Namespace)
private object UrlModule extends js.Object:
  def pathToFileURL(path: String): NodeFileUrl = js.native

@js.native
private trait NodeFileUrl extends js.Object:
  val href: String = js.native

object PlayerPluginLoader:
  private final class NodeReaddirOptions extends js.Object:
    val withFileTypes: Boolean = true

  private final class JsPlayerPluginLoadContext(
      override val app: js.Any,
      override val appRoot: String,
      override val isPackaged: Boolean,
      override val pluginDir: String,
      override val process: js.Dynamic,
      override val require: js.Function1[String, js.Any],
      override val resourcesPath: String,
      override val manifest: PlayerPluginManifest
  ) extends js.Object with PlayerPluginLoadContext

  private final class JsPlayerPluginDiscoveryResult(
      override val plugins: js.Array[DiscoveredPlayerPluginBridge],
      override val loadErrors: js.Array[String]
  ) extends js.Object with PlayerPluginDiscoveryResult

  private val readdirOptions = new NodeReaddirOptions

  private def defined(value: js.Any): Boolean =
    !(js.isUndefined(value) || value == null)

  private def pluginRoots(context: PlayerPluginDiscoveryContext): List[String] =
    val packagedRoot =
      if context.isPackaged then Some(PathModule.join(context.resourcesPath, "player-plugins"))
      else None

    val devRoot =
      if context.isPackaged then None
      else Some(PathModule.join(context.appRoot, "player-plugins"))

    (packagedRoot.toList ++ devRoot.toList).distinct

  private def pluginDirectories(root: String): List[String] =
    if !FsModule.existsSync(root) then Nil
    else
      FsModule
        .readdirSync(root, readdirOptions)
        .toList
        .filter(entry =>
          entry.isDirectory() || (
            entry.isSymbolicLink() && {
              val pluginPath = PathModule.join(root, entry.name)
              try FsModule.statSync(pluginPath).isDirectory()
              catch case _: Throwable => false
            }
          )
        )
        .map(entry => PathModule.join(root, entry.name))

  private def readPluginManifest(pluginDir: String): Option[PlayerPluginManifest] =
    val manifestPath = PathModule.join(pluginDir, "plugin.json")
    if !FsModule.existsSync(manifestPath) then None
    else Some(js.JSON.parse(FsModule.readFileSync(manifestPath, "utf8")).asInstanceOf[PlayerPluginManifest])

  private def manifestEntryPath(
      pluginDir: String,
      manifest: PlayerPluginManifest,
      isPackaged: Boolean
  ): Option[String] =
    manifest.main.toOption.flatMap { value =>
      if js.typeOf(value.asInstanceOf[js.Any]) == "string" then Some(value.asInstanceOf[String])
      else
        val entries = value.asInstanceOf[PlayerPluginMainEntries]
        if isPackaged then entries.prod.toOption
        else entries.dev.toOption
    }.map(entry => PathModule.resolve(pluginDir, entry))

  private def loadContext(
      context: PlayerPluginDiscoveryContext,
      pluginDir: String,
      manifest: PlayerPluginManifest
  ): PlayerPluginLoadContext =
    new JsPlayerPluginLoadContext(
      app = context.app,
      appRoot = context.appRoot,
      isPackaged = context.isPackaged,
      pluginDir = pluginDir,
      process = context.process,
      require = context.require,
      resourcesPath = context.resourcesPath,
      manifest = manifest
    )

  private def resolveRegistration(
      result: PlayerPluginRegistrationResult
  ): js.Promise[PlayerPluginRegistration] =
    js.Promise.resolve[PlayerPluginRegistration](
      result.asInstanceOf[PlayerPluginRegistration | js.Thenable[PlayerPluginRegistration]]
    )

  private def loadPluginModule(
      context: PlayerPluginDiscoveryContext,
      pluginDir: String
  ): js.Promise[js.Array[DiscoveredPlayerPluginBridge]] =
    readPluginManifest(pluginDir) match
      case None => js.Promise.resolve(js.Array())
      case Some(manifest) =>
        manifestEntryPath(pluginDir, manifest, context.isPackaged) match
          case None => js.Promise.resolve(js.Array())
          case Some(entryPath) =>
            val url = UrlModule.pathToFileURL(entryPath).href
            context.importModule(url).`then`[js.Array[DiscoveredPlayerPluginBridge]] { module =>
              resolveRegistration(module.register(loadContext(context, pluginDir, manifest))).`then`[js.Array[DiscoveredPlayerPluginBridge]] {
                  loaded =>
                    if defined(loaded.asInstanceOf[js.Any]) then
                      val plugin = loaded.asInstanceOf[DiscoveredPlayerPluginBridge]
                      if plugin.id.nonEmpty then js.Array(plugin)
                      else throw new RuntimeException(s"Player plugin '${manifest.id}' returned a plugin bridge without an id.")
                    else js.Array()
              }
            }

  /** result sent out to Electron main */
  trait PlayerPluginDiscoveryResult extends js.Object:
    val plugins: js.Array[DiscoveredPlayerPluginBridge]
    val loadErrors: js.Array[String]

  @js.native
  trait PlayerPluginDiscoveryContext extends js.Object:
    val app: js.Any = js.native
    val appRoot: String = js.native
    val importModule: js.Function1[String, js.Promise[PlayerPluginModule]] = js.native
    val isPackaged: Boolean = js.native
    val process: js.Dynamic = js.native
    val require: js.Function1[String, js.Any] = js.native
    val resourcesPath: String = js.native

  @JSExportTopLevel("discoverPlayerPlugins")
  def discoverPlayerPlugins(context: PlayerPluginDiscoveryContext): js.Promise[PlayerPluginDiscoveryResult] =
    val plugins = js.Array[DiscoveredPlayerPluginBridge]()
    val loadErrors = js.Array[String]()
    val allPluginDirs = pluginRoots(context).flatMap(pluginDirectories)

    def loop(remaining: List[String]): js.Promise[PlayerPluginDiscoveryResult] =
      remaining match
        case Nil =>
          js.Promise.resolve(new JsPlayerPluginDiscoveryResult(plugins, loadErrors))
        case pluginDir :: tail =>
          loadPluginModule(context, pluginDir)
            .`then`[Unit] { discovered =>
              plugins.push(discovered.toSeq*)
              ()
            }
            .`catch`(
              js.Any
                .fromFunction1((error: js.Any) =>
                  val message = s"Failed to load player plugin '${PathModule.basename(pluginDir)}': ${error.toString}"
                  loadErrors.push(message)
                  ()
                )
                .asInstanceOf[js.Function1[Any, Unit]]
            )
            .`then`(_ => loop(tail))

    loop(allPluginDirs)
