val scala3Version = "3.7.2"

lazy val root = project
  .in(file("."))
  .settings(
    name := "Formosa",
    version := "0.1.0-SNAPSHOT",
    scalaVersion := scala3Version,
    libraryDependencies += "org.scalameta" %% "munit" % "1.1.1" % Test,
    libraryDependencies += "com.monovore" %% "decline" % "2.4.1",
    libraryDependencies += "org.virtuslab" %% "scala-yaml" % "0.0.8",
    libraryDependencies += "io.cequence" %% "openai-scala-client" % "1.2.0",
    libraryDependencies += "com.lihaoyi" %% "fastparse" % "3.1.1",
    libraryDependencies += "com.lihaoyi" %% "ujson" % "4.2.1",
    libraryDependencies += "org.graalvm.polyglot" % "polyglot" % "24.2.2",
    libraryDependencies += "org.graalvm.polyglot" % "wasm" % "24.2.2" % Runtime,
    libraryDependencies += "com.github.oshi" % "oshi-core" % "6.8.2" % Test,
    ThisBuild / fork := true,
    ThisBuild / javaOptions ++= Seq(
      "--enable-native-access=ALL-UNNAMED",
      "-XX:+UnlockExperimentalVMOptions",
      "-XX:+EnableJVMCI"
    ),
    assembly / mainClass := (Compile / mainClass).value,
    assembly / assemblyJarName := s"${name.value}-${version.value}-all.jar",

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
