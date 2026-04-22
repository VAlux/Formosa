val scala3Version = "3.7.2"

lazy val root = project
  .in(file("."))
  .enablePlugins(NativeImagePlugin)
  .settings(
    name := "Formosa",
    version := "0.1.0-SNAPSHOT",
    scalaVersion := scala3Version,
    libraryDependencies += "org.scalameta" %% "munit" % "1.1.1" % Test,
    libraryDependencies += "com.monovore" %% "decline" % "2.4.1",
    libraryDependencies += "org.virtuslab" %% "scala-yaml" % "0.0.8",
    libraryDependencies += "com.lihaoyi" %% "fastparse" % "3.1.1",
    libraryDependencies += "com.lihaoyi" %% "ujson" % "4.2.1",
    libraryDependencies += "com.github.oshi" % "oshi-core" % "6.8.2" % Test,
    ThisBuild / fork := true,
    ThisBuild / javaOptions ++= Seq(
      "--enable-native-access=ALL-UNNAMED"
    ),
    assembly / mainClass := (Compile / mainClass).value,
    assembly / assemblyJarName := s"${name.value}-${version.value}-all.jar",

    // Native image output binary and build-time flags.
    // Reflection/resource config captured by the agent is stored under
    // src/main/resources/META-INF/native-image/ and picked up automatically.
    nativeImageGraalHome := java.nio.file.Paths.get(sys.props("java.home")),
    nativeImageOutput := baseDirectory.value / "target" / "formosa",
    nativeImageOptions ++= Seq(
      "--no-fallback",
      "-H:+ReportExceptionStackTraces",
      // Include bundled resources used by the packaged runtime.
      "-H:IncludeResources=wabt/.*",
      "-H:IncludeResources=runtime/providers/.*",
      "-H:IncludeResources=stdlib/.*",
    ),

    // Merge strategy to avoid META-INF hell (tweak as needed)
    assembly / assemblyMergeStrategy := {
      case PathList("META-INF", xs @ _*) =>
        xs.map(_.toLowerCase) match {
          case ("manifest.mf") :: Nil => MergeStrategy.discard
          case ("index.list") :: Nil  => MergeStrategy.discard
          case xs if xs.exists(_.endsWith(".sf")) || xs.exists(_.endsWith(".rsa")) =>
            MergeStrategy.discard
          case _ => MergeStrategy.first
        }
      case PathList("module-info.class")     => MergeStrategy.discard
      case x if x.endsWith("reference.conf") => MergeStrategy.concat
      case _                                 => MergeStrategy.first
    }
  )
