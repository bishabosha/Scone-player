import org.scalajs.linker.interface.{ModuleKind, ModuleSplitStyle}

lazy val fastLinkAll = taskKey[Unit]("Fast-link the renderer, Electron shell, and preload bridge")
lazy val fullLinkAll = taskKey[Unit]("Full-link the renderer, Electron shell, and preload bridge")
lazy val prepareDev = taskKey[Unit]("Fast-link the renderer, Electron shell, and preload bridge")
lazy val prepareProd = taskKey[Unit]("Full-link the renderer, Electron shell, and preload bridge")
lazy val publishPluginApiLocal = taskKey[Unit]("Publish the plugin API locally for external plugin builds")

ThisBuild / organization := "io.github.bishabosha"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.8.2"
ThisBuild / licenses := Seq("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0.txt"))

val rootDir = file(".")

lazy val commonScalaJsSettings = Seq(
  libraryDependencies ++= Seq(
    "org.typelevel" %%% "cats-effect" % "3.7.0",
    "co.fs2" %%% "fs2-core" % "3.11.0",
    "org.scala-js" %%% "scalajs-dom" % "2.8.1",
    "io.circe" %%% "circe-core" % "0.14.10",
    "io.circe" %%% "circe-generic" % "0.14.10",
    "io.circe" %%% "circe-parser" % "0.14.10"
  )
)

lazy val pluginApi = project
  .in(file("shared"))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scone-plugin-api",
    moduleName := "scone-plugin-api",
    commonScalaJsSettings
  )

lazy val pluginLoader = project
  .in(file("plugin-loader"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(pluginApi)
  .settings(
    name := "scone-plugin-loader",
    commonScalaJsSettings,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule)),
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "dev" / "plugin-loader",
    Compile / fullLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "prod" / "plugin-loader"
  )

lazy val shell = project
  .in(file("shell"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(pluginApi)
  .settings(
    name := "scone-shell",
    commonScalaJsSettings,
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule)),
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "dev" / "shell",
    Compile / fullLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "prod" / "shell"
  )

lazy val preload = project
  .in(file("preload"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(pluginApi)
  .settings(
    name := "scone-preload",
    commonScalaJsSettings,
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)),
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "dev" / "preload",
    Compile / fullLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "prod" / "preload"
  )

lazy val root = project
  .in(file("."))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(pluginApi)
  .aggregate(pluginApi, pluginLoader, shell, preload)
  .settings(
    name := "scone",
    commonScalaJsSettings,
    libraryDependencies ++= Seq(
      "com.armanbilge" %%% "calico" % "0.2.3",
      "com.armanbilge" %%% "fs2-dom" % "0.2.1"
    ),
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= { _.withModuleKind(ModuleKind.ESModule)
      .withModuleSplitStyle(ModuleSplitStyle.SmallModulesFor(List("sconeplayer")))
    },
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
    prepareDev := {
      fastLinkAll.value
    },
    prepareProd := {
      fullLinkAll.value
    },
    publishPluginApiLocal := {
      (pluginApi / publishLocal).value
      ()
    },
    fastLinkAll := Def.sequential(
      pluginLoader / Compile / fastLinkJS,
      shell / Compile / fastLinkJS,
      preload / Compile / fastLinkJS,
      Compile / fastLinkJS
    ).value,
    fullLinkAll := Def.sequential(
      pluginLoader / Compile / fullLinkJS,
      shell / Compile / fullLinkJS,
      preload / Compile / fullLinkJS,
      Compile / fullLinkJS
    ).value
  )
