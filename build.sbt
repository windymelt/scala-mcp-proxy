val scala3Version = "3.3.4"

lazy val root = project
  .in(file("."))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name := "mcp-proxy",
    version := "0.1.0",
    scalaVersion := scala3Version,
    scalacOptions += "-no-indent",

    libraryDependencies ++= Seq(
      // cats-effect
      "org.typelevel" %%% "cats-effect" % "3.6.3",

      // fs2
      "co.fs2" %%% "fs2-core" % "3.12.2",
      "co.fs2" %%% "fs2-io"   % "3.12.2",

      // http4s Ember
      "org.http4s" %%% "http4s-ember-server" % "0.23.33",
      "org.http4s" %%% "http4s-ember-client" % "0.23.33",
      "org.http4s" %%% "http4s-dsl"          % "0.23.33",
      "org.http4s" %%% "http4s-circe"        % "0.23.33",

      // circe JSON
      "io.circe" %%% "circe-core"    % "0.14.8",
      "io.circe" %%% "circe-generic" % "0.14.8",
      "io.circe" %%% "circe-parser"  % "0.14.8",

      // CLI argument parsing
      "com.monovore" %%% "decline" % "2.4.1",

      // Logging
      "com.outr" %%% "scribe" % "3.9.0",

      // Test
      "org.typelevel" %%% "munit-cats-effect" % "2.1.0" % Test,
    ),
  )
