val scala3Version = "3.3.4"

lazy val root = project
  .in(file("."))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name         := "mcp-proxy",
    version      := "0.1.0",
    scalaVersion := scala3Version,
    scalacOptions += "-no-indent",

    // Enable multithreading for Scala Native 0.5
    nativeConfig ~= {
      _.withMultithreading(true)
        .withCompileOptions(
          _ :+ "-D_GNU_SOURCE"
        )
    },

    // Snapshot resolver for http4s SN 0.5 builds
    resolvers += "Sonatype Central Snapshots" at
      "https://central.sonatype.com/repository/maven-snapshots/",

    libraryDependencies ++= Seq(
      // cats-effect
      "org.typelevel" %%% "cats-effect" % "3.7.0-RC1",

      // fs2
      "co.fs2" %%% "fs2-core" % "3.13.0-M8",
      "co.fs2" %%% "fs2-io"   % "3.13.0-M8",

      // http4s Ember (snapshot for SN 0.5)
      "org.http4s" %%% "http4s-ember-server" % "0.23.33-115-14130b6-SNAPSHOT",
      "org.http4s" %%% "http4s-ember-client" % "0.23.33-115-14130b6-SNAPSHOT",
      "org.http4s" %%% "http4s-dsl"          % "0.23.33-115-14130b6-SNAPSHOT",
      "org.http4s" %%% "http4s-circe"        % "0.23.33-115-14130b6-SNAPSHOT",

      // circe JSON
      "io.circe" %%% "circe-core"    % "0.14.15",
      "io.circe" %%% "circe-generic" % "0.14.15",
      "io.circe" %%% "circe-parser"  % "0.14.15",

      // CLI argument parsing
      "com.monovore" %%% "decline" % "2.6.0",

      // Logging
      "com.outr" %%% "scribe" % "3.17.0",

      // Test
      "org.typelevel" %%% "munit-cats-effect" % "2.2.0-RC1" % Test
    )
  )
