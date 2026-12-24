ThisBuild / scalaVersion := "3.9.0"
ThisBuild / organization := "sportsnews"
ThisBuild / version := "0.1.0"

lazy val grpcVersion = "1.86.0"

lazy val normalizer = (project in file("."))
  .enablePlugins(JavaAppPackaging)
  .settings(
    name := "normalizer",
    // The generated gRPC code comes from the contract that all apps share.
    Compile / PB.protoSources := Seq(baseDirectory.value / ".." / "contracts" / "normalizer"),
    Compile / PB.targets := Seq(scalapb.gen() -> (Compile / sourceManaged).value / "scalapb"),
    libraryDependencies ++= Seq(
      "org.jsoup" % "jsoup" % "1.24.1",
      "com.thesamet.scalapb" %% "scalapb-runtime-grpc" % scalapb.compiler.Version.scalapbVersion,
      "io.grpc" % "grpc-netty-shaded" % grpcVersion,
      "io.grpc" % "grpc-services" % grpcVersion,
      "org.scalameta" %% "munit" % "1.3.7" % Test
    ),
    scalacOptions ++= Seq(
      "-encoding",
      "utf-8",
      "-deprecation",
      "-feature",
      "-unchecked",
      "-Wunused:all",
      "-Wconf:src=.*/src_managed/.*:silent",
      "-Werror",
      // The Docker image runs Java 21, also when a newer Java builds the app.
      "-java-output-version",
      "21"
    ),
    // Own processes, so that the commands can end Java without ending sbt.
    fork := true,
    run / outputStrategy := Some(StdoutOutput),
    Compile / mainClass := Some("sportsnews.normalizer.server.Main"),
    Compile / doc / sources := Seq.empty
  )
