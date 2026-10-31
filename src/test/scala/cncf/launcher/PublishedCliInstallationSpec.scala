package cncf.launcher

import java.nio.file.{Files, Path}
import org.scalatest.wordspec.AnyWordSpec
import scala.sys.process.*

/*
 * @since   Oct. 31, 2026
 * @version Oct. 31, 2026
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
        val invocation = Vector("--runtime", "0.5.3-SNAPSHOT", "org.example.Sample:newest", "command", "example.read")
        for ((versions, version) <- Vector(
          Vector("0.2.0", "0.3.0-SNAPSHOT") -> "0.3.0-SNAPSHOT",
          Vector("0.3.0-SNAPSHOT", "0.3.0") -> "0.3.0",
          Vector("0.9.0", "0.10.0-SNAPSHOT") -> "0.10.0-SNAPSHOT")) {
          Files.writeString(index, _index(versions.head))
          Files.writeString(catalog, "versions:\n" + versions.map(v => s"  - version: $v\n    status: active\n").mkString)
          When(s"normal startup observes publication $version")
          launcher.run(invocation) shouldBe 0
          Then("CNCF receives the actual local snapshot version")
          invoker.lastArgs should contain(s"--textus.component.version=$version")
          invoker.lastArgs should not contain "--textus.component.version=newest"
        }
        And("a missing local snapshot is a startup failure")
        Files.delete(index)
        intercept[CncfException](launcher.run(invocation))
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
}
