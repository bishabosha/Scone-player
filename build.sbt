import org.scalajs.linker.interface.{ModuleKind, ModuleSplitStyle}

lazy val fastLinkAll = taskKey[Unit]("Fast-link the renderer, Electron shell, and preload bridge")
lazy val fullLinkAll = taskKey[Unit]("Full-link the renderer, Electron shell, and preload bridge")

ThisBuild / organization := "dev.scone"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.3.3"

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
