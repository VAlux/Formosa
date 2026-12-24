val scala3Version = "3.7.2"

ThisBuild / scalaVersion := scala3Version
ThisBuild / fork := true
ThisBuild / javaOptions ++= Seq(
  "--enable-native-access=ALL-UNNAMED"
)

lazy val commonSettings = Seq(
  libraryDependencies += "org.scalameta" %% "munit" % "1.3.0" % Test,
  Test / baseDirectory := (ThisBuild / baseDirectory).value
)

lazy val core = project
  .in(file("modules/core"))
  .settings(commonSettings)
  .settings(
    name := "formosa-core",
    libraryDependencies += "org.virtuslab" %% "scala-yaml" % "0.3.1",
    libraryDependencies += "com.lihaoyi" %% "fastparse" % "3.1.1",
    libraryDependencies += "com.lihaoyi" %% "ujson" % "4.4.3",
    libraryDependencies += "com.github.oshi" % "oshi-core" % "6.12.0" % Test
  )

lazy val backendGo = project
  .in(file("modules/backend-go"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(commonSettings)
  .settings(
    name := "formosa-backend-go"
  )

lazy val verifierSmt = project
  .in(file("modules/verifier-smt"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(commonSettings)
  .settings(name := "formosa-verifier-smt")

lazy val verifierAntt = project
  .in(file("modules/verifier-antt"))
  .dependsOn(core % "compile->compile;test->test")
  .settings(commonSettings)
  .settings(name := "formosa-verifier-antt")

lazy val cli = project
  .in(file("modules/cli"))
  .enablePlugins(NativeImagePlugin)
  .dependsOn(core % "compile->compile;test->test", backendGo % "compile->compile;test->test", verifierSmt, verifierAntt)
  .settings(commonSettings)
  .settings(
    name := "Formosa",
    version := "0.0.1.2",
    // Compile the version into the CLI so --version works in the JAR and the native binary.
    Compile / sourceGenerators += Def.task {
      val file = (Compile / sourceManaged).value / "entrypoint" / "BuildInfo.scala"
      IO.write(file, s"""package entrypoint\n\nobject BuildInfo:\n  val version = "${version.value}"\n""")
      Seq(file)
    }.taskValue,
    Compile / run / baseDirectory := (ThisBuild / baseDirectory).value,
    Compile / unmanagedResourceDirectories += (ThisBuild / baseDirectory).value / "skills",
    libraryDependencies += "com.monovore" %% "decline" % "2.6.2",
    assembly / mainClass := (Compile / mainClass).value,
    assembly / assemblyJarName := s"${name.value}-${version.value}-all.jar",

    // Native image output binary and build-time flags.
    // Reflection/resource config captured by the agent is stored under
    // modules/cli/src/main/resources/META-INF/native-image/ and picked up automatically.
    nativeImageGraalHome := java.nio.file.Paths.get(sys.props("java.home")),
    // Replace the plugin's default notification, which speaks aloud on macOS.
    nativeImageReady := { () => () },
    nativeImageOutput := baseDirectory.value / "target" / "formosa",
    nativeImageOptions ++= Seq(
      "--no-fallback",
      // Match the oldest macOS supported by the bundled Z3. Otherwise the linker targets the build host's version.
      "-H:NativeLinkerOption=-mmacosx-version-min=13.3",
      "-H:+ReportExceptionStackTraces",
      "--enable-url-protocols=http,https",
      "-H:+UnlockExperimentalVMOptions",
      "-H:IncludeResources=stdlib/.*|formosa-backends/.*|go/.*|prompts/.*|antt/.*|formosa/.*",
      "-H:-UnlockExperimentalVMOptions"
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

lazy val root = project
  .in(file("."))
  .aggregate(core, backendGo, verifierSmt, verifierAntt, cli)
  .settings(
    publish / skip := true,
    name := "formosa-root",
    Compile / run := (cli / Compile / run).evaluated
  )
