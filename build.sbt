import org.scalajs.linker.interface.{ModuleKind, ModuleSplitStyle}
import scala.scalanative.build.BuildTarget
import scala.scalanative.sbtplugin.ScalaNativePlugin

lazy val fastLinkAll = taskKey[Unit]("Fast-link the renderer, Electron shell, and preload bridge")
lazy val fullLinkAll = taskKey[Unit]("Full-link the renderer, Electron shell, and preload bridge")
lazy val stageBackendScalaLib = taskKey[File]("Build and stage the Scala Native BACKEND static library for node-gyp")

ThisBuild / organization := "dev.scone"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.8.2"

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

lazy val shared = project
  .in(file("shared"))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "metals-media-player-shared",
    commonScalaJsSettings
  )

lazy val shell = project
  .in(file("shell"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(shared)
  .settings(
    name := "metals-media-player-shell",
    commonScalaJsSettings,
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "dev" / "shell",
    Compile / fullLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "prod" / "shell"
  )

lazy val preload = project
  .in(file("preload"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(shared)
  .settings(
    name := "metals-media-player-preload",
    commonScalaJsSettings,
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "dev" / "preload",
    Compile / fullLinkJS / scalaJSLinkerOutputDirectory := rootDir / "electron" / "generated" / "prod" / "preload"
  )

lazy val backendNative = project
  .in(file("backend-native"))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name := "metals-media-player-backend-native",
    scalaVersion := "3.8.2",
    nativeConfig ~= { config =>
      config
        .withBuildTarget(BuildTarget.libraryStatic)
        .withCompileOptions(_ ++ Seq("-mmacosx-version-min=11.0"))
        .withLinkingOptions(_ ++ Seq("-mmacosx-version-min=11.0"))
    },
    stageBackendScalaLib := {
      val linked = (Compile / nativeLink).value
      val staged = rootDir / "electron" / "native" / "build-support" / "libbackendscala.a"
      IO.createDirectory(staged.getParentFile)
      IO.copyFile(linked, staged)
      streams.value.log.info(s"Staged Scala Native BACKEND library to ${staged.getAbsolutePath}")
      staged
    }
  )

lazy val root = project
  .in(file("."))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(shared)
  .aggregate(shared, shell, preload)
  .settings(
    name := "metals-media-player",
    commonScalaJsSettings,
    libraryDependencies ++= Seq(
      "com.armanbilge" %%% "calico" % "0.2.3",
      "com.armanbilge" %%% "fs2-dom" % "0.2.1"
    ),
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= { _.withModuleKind(ModuleKind.ESModule)
      .withModuleSplitStyle(ModuleSplitStyle.SmallModulesFor(List("metalsmediaplayer")))
    },
    fastLinkAll := Def.sequential(
      shell / Compile / fastLinkJS,
      preload / Compile / fastLinkJS,
      Compile / fastLinkJS
    ).value,
    fullLinkAll := Def.sequential(
      shell / Compile / fullLinkJS,
      preload / Compile / fullLinkJS,
      Compile / fullLinkJS
    ).value
  )
