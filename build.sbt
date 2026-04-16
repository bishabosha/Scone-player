import org.scalajs.linker.interface.{ModuleKind, ModuleSplitStyle}
import sbt.util.Logger
import scala.scalanative.build.BuildTarget
import scala.scalanative.sbtplugin.ScalaNativePlugin
import scala.sys.process.{Process, ProcessLogger}

lazy val fastLinkAll = taskKey[Unit]("Fast-link the renderer, Electron shell, and preload bridge")
lazy val fullLinkAll = taskKey[Unit]("Full-link the renderer, Electron shell, and preload bridge")
lazy val stageBackendScalaLib = taskKey[File]("Build and stage the Scala Native BACKEND static library for node-gyp")
lazy val buildNativeAddon = taskKey[File]("Build and codesign the native BACKEND node addon for Electron")
lazy val prepareDev = taskKey[Unit]("Build the native addon as needed and fast-link the renderer, Electron shell, and preload bridge")
lazy val prepareProd = taskKey[Unit]("Build the native addon as needed and full-link the renderer, Electron shell, and preload bridge")

ThisBuild / organization := "dev.scone"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.8.2"

val rootDir = file(".")
val nativeDir = rootDir / "electron" / "native"
val vendoredBackendDir = rootDir / "vendor" / "backend"
val vendoredBackendHeader = vendoredBackendDir / "include" / "backend" / "backend.h"
val vendoredBackendLib = vendoredBackendDir / "lib" / "libbackend.dylib"
val vendoredBackendCoreLib = vendoredBackendDir / "lib" / "libbackendcore.dylib"
val stagedBackendScalaLib = nativeDir / "build-support" / "libbackendscala.a"
val nativeAddonOutput = nativeDir / "build" / "Release" / "backend_player.node"
val nativeAddonSources = Seq(
  rootDir / "package.json",
  rootDir / "package-lock.json",
  rootDir / "build.sbt",
  rootDir / "project" / "plugins.sbt",
  vendoredBackendHeader,
  vendoredBackendLib,
  vendoredBackendCoreLib,
  nativeDir / "binding.gyp",
  nativeDir / "backend_player.mm",
  nativeDir / "backend_player_scala.h"
)

def runCommand(command: Seq[String], cwd: File, log: Logger, env: (String, String)*): Unit = {
  val exitCode = Process(command, cwd, env*).!(
    ProcessLogger(
      line => log.info(line),
      line => log.error(line)
    )
  )
  if (exitCode != 0) sys.error(s"${command.mkString(" ")} exited with code $exitCode")
}

def newestMtime(files: Iterable[File]): Long =
  files.iterator.filter(_.exists).map(_.lastModified).foldLeft(0L)(math.max)

def missingFiles(files: Iterable[File]): Seq[File] =
  files.iterator.filterNot(_.exists).toSeq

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
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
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
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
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
      val log = streams.value.log
      val linked = (Compile / nativeLink).value
      val shouldStage = !stagedBackendScalaLib.exists || linked.lastModified > stagedBackendScalaLib.lastModified

      if (shouldStage) {
        IO.createDirectory(stagedBackendScalaLib.getParentFile)
        IO.copyFile(linked, stagedBackendScalaLib, preserveLastModified = true)
        log.info(s"Staged Scala Native BACKEND library to ${stagedBackendScalaLib.getAbsolutePath}")
      }

      stagedBackendScalaLib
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
    Compile / fastLinkJS / scalaJSLinkerConfig ~= (_.withSourceMap(false)),
    buildNativeAddon := {
      val log = streams.value.log
      val python = sys.env.getOrElse("PYTHON", "/usr/bin/python3")
      val stagedLib = (backendNative / stageBackendScalaLib).value
      val missingBackendInputs = missingFiles(Seq(vendoredBackendHeader, vendoredBackendLib, vendoredBackendCoreLib))
      if (missingBackendInputs.nonEmpty) {
        sys.error(
          s"Vendored BACKEND files are missing: ${missingBackendInputs.map(_.getAbsolutePath).mkString(", ")}. " +
            "Run ./scripts/vendor_backend.sh (or npm run backend:vendor) to copy BACKEND into vendor/backend."
        )
      }
      val inputs = (nativeAddonSources :+ stagedLib).filter(_.exists).toSet
      val shouldRebuild =
        !nativeAddonOutput.exists || newestMtime(inputs) > nativeAddonOutput.lastModified

      if (shouldRebuild) {
        runCommand(
          Seq("node", "./node_modules/node-gyp/bin/node-gyp.js", "rebuild", "--directory", "electron/native"),
          rootDir,
          log,
          "PYTHON" -> python
        )
        runCommand(
          Seq("codesign", "--force", "--sign", "-", nativeAddonOutput.getAbsolutePath),
          rootDir,
          log
        )
      }

      if (!nativeAddonOutput.exists) {
        sys.error(s"Native addon was not produced at ${nativeAddonOutput.getAbsolutePath}")
      }

      if (shouldRebuild) {
        log.info(s"Native addon ready at ${nativeAddonOutput.getAbsolutePath}")
      } else {
        log.info(s"Native addon is up to date at ${nativeAddonOutput.getAbsolutePath}")
      }

      nativeAddonOutput
    },
    prepareDev := {
      buildNativeAddon.value
      fastLinkAll.value
    },
    prepareProd := {
      buildNativeAddon.value
      fullLinkAll.value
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
