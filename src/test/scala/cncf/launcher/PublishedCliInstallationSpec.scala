package cncf.launcher

import java.nio.file.{Files, Path}
import org.scalatest.wordspec.AnyWordSpec
import scala.sys.process.*

/*
 * @since   Oct. 31, 2026
 * @version Nov. 28, 2026
 * @author  ASAMI, Tomoharu
 */
final class PublishedCliInstallationSpec extends AnyWordSpec with CncfLauncherSpecSupport {
  "A published CNCF command" should {
    "retain its requested name and a moving version selector without preparing sources" in {
      Given("an empty host with no project or source classpath")
      _with_host { paths =>
        val launcher = new CncfLauncher(paths, FakeResolver(), FakeInvoker())
        When("a repository component is registered without a concrete version")
        launcher.run(Vector("install-cli", "sample", "--published-target", "org.example.Sample")) shouldBe 0
        Then("the requested command delegates future resolution to the normal launcher")
        val script = Files.readString(paths.home.resolve("bin/sample"))
        script should include("fixed_target='org.example.Sample:newest'")
        script should include("runtime_version=''")
        script should include("command --force-exit --no-default-components")
        Files.exists(paths.cwd.resolve("target/cncf.d")) shouldBe false
        CncfCommandParser.parse(Vector("install-cli", "sample"))
          .asInstanceOf[CncfCommand.InstallCli].installedName shouldBe "sample-dev"
      }
    }

    "select the newest catalog version and prefer stable at an equal base version" in {
      Given("a registered moving target and a local repository index")
      _with_host { paths =>
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        val index = paths.localRepository.resolve("repository/catalog/index.json")
        Files.createDirectories(index.getParent)
        val catalog = paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml")
        Files.createDirectories(catalog.getParent)
        val payload = "{\"text\":\"literal $HOME; a b\"}"
        val invocation = Vector("--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest", "command", "example.read", "--input", payload)
        for ((versions, version) <- Vector(
          Vector("0.2.0", "0.3.0-SNAPSHOT") -> "0.3.0-SNAPSHOT",
          Vector("0.3.0-SNAPSHOT", "0.3.0") -> "0.3.0",
          Vector("0.9.0", "0.10.0-SNAPSHOT") -> "0.10.0-SNAPSHOT")) {
          Files.writeString(index, _index(versions.head))
          Files.writeString(catalog, "versions:\n" + versions.map { v =>
            val car = _published_car(paths, v)
            s"  - version: $v\n    status: active\n    file: ${paths.localRepository.relativize(car)}\n"
          }.mkString)
          val selectedcar = paths.localRepository.resolve(s"repository/car/org/example/example-sample/$version/example-sample-$version.car")
          When(s"normal startup observes publication $version")
          launcher.run(invocation) shouldBe 0
          Then("CNCF receives the selected published CAR and the literal operation arguments")
          invoker.lastArgs should contain(s"--component-file=$selectedcar")
          invoker.lastArgs.exists(_.startsWith("--textus.component=")) shouldBe false
          invoker.lastArgs.exists(_.startsWith("--textus.component.version=")) shouldBe false
          invoker.lastArgs.takeRight(4) shouldBe Vector("command", "example.read", "--input", payload)
          invoker.lastClasspath shouldBe Vector(paths.cwd.resolve("fake-cncf-0.5.3-SNAPSHOT.jar"))
        }
        Given("the local repository index is missing")
        Files.delete(index)
        When("the same moving target is requested again")
        val failure = intercept[CncfException](launcher.run(invocation))
        Then("startup refuses the missing index")
        failure shouldBe a[CncfException]
      }
    }

    "use the standard published CAR location when an enabled catalog version omits its file" in {
      Given("an enabled catalog version and its actual CAR at the standard local location")
      _with_host { paths =>
        val car = _published_car(paths, "0.3.0")
        _write(paths.localRepository.resolve("repository/catalog/index.json"), _index("0.3.0"))
        _write(paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml"),
          "versions:\n  - version: 0.3.0\n    status: active\n")
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        When("normal startup resolves the newest target without an explicit catalog file")
        val code = launcher.run(Vector("--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest", "command", "example.read"))
        Then("the existing standard CAR is passed through the normal component-file activation")
        code shouldBe 0
        invoker.lastArgs should contain(s"--component-file=$car")
        invoker.lastArgs.exists(_.startsWith("--textus.component=")) shouldBe false
        invoker.lastArgs.exists(_.startsWith("--textus.component.version=")) shouldBe false
      }
    }

    "preserve literal activation-like operation arguments after the delimiter when resolving newest" in {
      Given("a published CAR and operation arguments matching the generated activation pair")
      _with_host { paths =>
        val car = _published_car(paths, "0.3.0")
        _write(paths.localRepository.resolve("repository/catalog/index.json"), _index("0.3.0"))
        _write(paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml"),
          "versions:\n  - version: 0.3.0\n    status: active\n")
        val suffix = Vector("command", "example.read", "--",
          "--textus.component=org.example.Sample", "--textus.component.version=newest")
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        When("normal startup replaces the leading newest activation pair")
        val code = launcher.run(Vector("--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest") ++ suffix)
        Then("only the leading pair changes and the entire literal operation suffix is retained")
        code shouldBe 0
        invoker.lastArgs shouldBe Vector(s"--component-file=$car") ++ suffix
      }
    }

    "refuse missing disabled or out-of-root published CAR selections before invocation" in {
      for (problem <- Vector("missing", "disabled", "outside")) {
        Given(s"a local catalog whose selected CAR is $problem")
        _with_host { paths =>
          val version = "0.3.0"
          val car = _published_car(paths, version)
          val file = if (problem == "outside") {
            val outside = paths.localRepository.resolve("outside.car")
            Files.writeString(outside, "fixture")
            "repository/car/../../outside.car"
          } else paths.localRepository.relativize(car).toString
          if (problem == "missing") Files.delete(car)
          val status = if (problem == "disabled") "disabled" else "active"
          _write(paths.localRepository.resolve("repository/catalog/index.json"), _index(version))
          _write(paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml"),
            s"versions:\n  - version: $version\n    status: $status\n    file: $file\n")
          val invoker = FakeInvoker()
          val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
          When("normal startup resolves the newest target")
          val failure = intercept[CncfException](launcher.run(Vector("org.example.Sample:newest", "command", "example.read")))
          Then("resolution fails before CNCF receives any arguments")
          failure.getMessage should include(if (problem == "disabled") "no enabled version" else "missing or invalid CAR")
          invoker.lastArgs shouldBe empty
        }
      }
    }

    "search the local CAR repository after explicit repositories for a newest published command" in {
      Given("a published CAR and a caller supplying both a search repository and a literal repository argument")
      _with_host { paths =>
        val version = "0.3.0"
        val car = _published_car(paths, version)
        _write(paths.localRepository.resolve("repository/catalog/index.json"), _index(version))
        _write(paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml"),
          s"versions:\n  - version: $version\n    status: active\n")
        val carroot = paths.localRepository.resolve("repository/car")
        val explicitrepository = paths.cwd.resolve("caller-repository")
        val bootstrap = Vector("command", "--force-exit", "--no-default-components",
          s"--repository-dir=$explicitrepository", "example.read")
        val literal = Vector("--", "--repository-dir=literal-repository")
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        When("the wrapper requests the newest published version")
        launcher.run(Vector("--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest") ++ bootstrap ++ literal) shouldBe 0
        Then("the primary CAR is activated and the local repository is appended to the search arguments")
        And("default component activation stays disabled and the literal suffix is preserved")
        invoker.lastArgs shouldBe (Vector(s"--component-file=$car") ++ bootstrap ++
          Vector(s"--repository-dir=$carroot") ++ literal)
      }
    }

    "resolve the exact pinned version on each no-default invocation" in {
      Given("two catalog versions and a pinned published command")
      _with_host { paths =>
        val version = "0.3.0-SNAPSHOT"
        val car = _published_car(paths, version)
        _published_car(paths, "0.4.0")
        _write(paths.localRepository.resolve("repository/catalog/index.json"), _index(version))
        val catalog = paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml")
        _write(catalog, s"versions:\n  - version: $version\n    status: active\n  - version: 0.4.0\n    status: active\n")
        val carroot = paths.localRepository.resolve("repository/car")
        val bootstrap = Vector("command", "--force-exit", "--no-default-components", "example.read", "--input", "{\"x\":\"$HOME\"}")
        val literal = Vector("--", "--textus.component.version=newest")
        val suffix = bootstrap ++ literal
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        When("the existing wrapper form invokes the pinned target")
        launcher.run(Vector("--runtime", "0.5.6", s"org.example.Sample:$version") ++ suffix) shouldBe 0
        Then("the exact CAR and runtime are selected and the search repository precedes the literal suffix")
        invoker.lastArgs shouldBe (Vector(s"--component-file=$car") ++ bootstrap ++
          Vector(s"--repository-dir=$carroot") ++ literal)
        invoker.lastClasspath shouldBe Vector(paths.cwd.resolve("fake-cncf-0.5.6.jar"))
        When("the same SNAPSHOT publication is replaced with conflicting metadata")
        _published_car(paths, version, "Other")
        Then("the next invocation reads it again and rejects it")
        intercept[CncfException](launcher.run(Vector(s"org.example.Sample:$version") ++ suffix)).getMessage should include("metadata conflicts")
      }
    }

    "reject invalid fixed selections without changing ordinary target-first execution" in {
      for (problem <- Vector("missing-version", "disabled", "duplicate", "noncanonical", "wrong-version", "catalog-conflict", "symlink")) {
        Given(s"a fixed target with $problem")
        _with_host { paths =>
          val version = "0.3.0-SNAPSHOT"
          val car = _published_car(paths, version)
          _write(paths.localRepository.resolve("repository/catalog/index.json"), _index(version))
          val status = if (problem == "disabled") "disabled" else "active"
          val selected = if (problem == "missing-version") "0.2.0" else version
          val header = if (problem == "catalog-conflict") "namespace: org.other\n" else ""
          val duplicate = if (problem == "duplicate") s"  - version: $version\n    status: active\n" else ""
          _write(paths.localRepository.resolve("repository/catalog/car/org/example/example-sample.yaml"),
            s"${header}versions:\n  - version: $version\n    status: $status\n$duplicate")
          if (problem == "wrong-version") _published_car(paths, version, "Sample", "0.2.0")
          if (problem == "symlink") {
            val outside = paths.cwd.resolve("outside.car")
            Files.move(car, outside)
            Files.createSymbolicLink(car, outside)
          }
          val target = if (problem == "noncanonical") "example-sample" else "org.example.Sample"
          val invoker = FakeInvoker()
          val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
          When("a published wrapper requests the fixed selection")
          intercept[CncfException](launcher.run(Vector(s"$target:$selected", "command", "--force-exit", "--no-default-components", "example.read")))
          Then("CNCF is not invoked")
          invoker.lastArgs shouldBe empty
        }
      }
      Given("a general fixed target without the published wrapper boundary")
      _with_host { paths =>
        val invoker = FakeInvoker()
        val launcher = new CncfLauncher(paths, FakeResolver(), invoker)
        When("the target is executed without local catalog activation")
        launcher.run(Vector("org.example.Sample:0.3.0", "command", "example.read")) shouldBe 0
        Then("the original name and version are delegated")
        invoker.lastArgs shouldBe Vector("--textus.component=org.example.Sample", "--textus.component.version=0.3.0", "command", "example.read")
      }
    }

    "transport literal parameters and host cwd through its generated executable" in {
      Given("a generated command and a bounded observing CNCF executable")
      _with_host { paths =>
        val launcher = new CncfLauncher(paths, FakeResolver(), FakeInvoker())
        launcher.run(Vector("--runtime", "0.5.3-SNAPSHOT", "install-cli", "sample",
          "--published-target=org.example.Sample")) shouldBe 0
        val tools = paths.cwd.resolve("tools")
        Files.createDirectories(tools)
        val cncf = tools.resolve("cncf")
        Files.writeString(cncf, "#!/bin/bash\nprintf '%s\\0' \"$PWD\" \"$@\"\nexit 17\n")
        cncf.toFile.setExecutable(true)
        val output = new java.io.ByteArrayOutputStream()
        val payload = "{\"text\":\"literal $HOME; a b\"}"
        When("the installed command invokes the normal launcher from the host")
        val code = Process(Vector(paths.home.resolve("bin/sample").toString,
          "example.read", "--input", payload), paths.cwd.toFile,
          "PATH" -> s"$tools:${sys.env.getOrElse("PATH", "")}").#>(output).!
        Then("selector, JSON, cwd and the actual exit status retain their boundaries")
        code shouldBe 17
        new String(output.toByteArray, java.nio.charset.StandardCharsets.UTF_8).split("\u0000").toVector shouldBe Vector(
          paths.cwd.toString, "--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest",
          "command", "--force-exit", "--no-default-components", "example.read", "--input", payload)
      }
    }

    "replace a prior command symlink while preserving its referent" in {
      Given("an existing command symlink into a source repository")
      _with_host { paths =>
        val source = paths.cwd.resolve("old-script")
        Files.writeString(source, "original source\n")
        val command = paths.home.resolve("bin/sample")
        Files.createDirectories(command.getParent)
        Files.createSymbolicLink(command, source)
        val launcher = new CncfLauncher(paths, FakeResolver(), FakeInvoker())
        val arguments = Vector("install-cli", "sample", "--published-target", "org.example.Sample")
        When("replacement is not authorized")
        intercept[CncfException](launcher.run(arguments))
        Then("the existing link is retained")
        Files.isSymbolicLink(command) shouldBe true
        When("the normal overwrite option is selected")
        launcher.run(arguments :+ "--overwrite") shouldBe 0
        Then("the generated file replaces only the symlink")
        Files.isSymbolicLink(command) shouldBe false
        Files.readString(source) shouldBe "original source\n"
      }
    }

    "reject mixing a published component with source development activation" in {
      Given("published and source target options in one installation")
      for (source <- Vector(Vector("--project-dev", "."), Vector("--component-dev-dir", "../other"))) {
        When("the command is parsed")
        val outcome = scala.util.Try(CncfCommandParser.parse(
          Vector("install-cli", "sample", "--published-target", "org.example.Sample") ++ source))
        Then("the conflicting target is rejected")
        outcome.failed.get shouldBe a[CncfException]
      }
    }
  }

  private def _with_host(f: LauncherPaths => Unit): Unit = {
    val target = Path.of("target").toAbsolutePath.normalize
    Files.createDirectories(target)
    val root = Files.createTempDirectory(target, "published-cli-")
    val home = Files.createDirectories(root.resolve("home"))
    val host = Files.createDirectories(root.resolve("host with spaces"))
    f(LauncherPaths(home, host))
  }

  private def _index(version: String): String =
    s"""{"schemaVersion":"cncf.component-repository-index.v2","generatedAt":"2026-10-31T00:00:00Z","artifacts":[{"kind":"car","namespace":"org.example","id":"Sample","artifactId":"example-sample","catalog":"car/org/example/example-sample.yaml","status":"active","latestSnapshot":"$version"}]}"""

  private def _published_car(paths: LauncherPaths, version: String, id: String = "Sample", manifestversion: String = ""): Path = {
    val car = paths.localRepository.resolve(s"repository/car/org/example/example-sample/$version/example-sample-$version.car")
    Files.createDirectories(car.getParent)
    val actualversion = if (manifestversion.isEmpty) version else manifestversion
    val zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(car))
    try {
      Vector(
        "car-runtime-manifest.json" -> s"""{"schemaVersion":"cncf.car-runtime-manifest.v1","car":{"name":"example-sample","version":"$actualversion","component":"org.example.$id"}}""",
        "abi-manifest.json" -> s"""{"format":"cozy.car.abi-manifest.v2","component":{"namespace":"org.example","id":"$id","version":"$actualversion"}}"""
      ).foreach { case (name, text) =>
        zip.putNextEntry(new java.util.zip.ZipEntry(name))
        zip.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        zip.closeEntry()
      }
    } finally zip.close()
    car
  }
}
