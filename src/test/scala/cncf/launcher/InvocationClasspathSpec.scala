package cncf.launcher

import java.io.{ByteArrayOutputStream, File}
import java.nio.charset.StandardCharsets
import java.nio.file.{DirectoryNotEmptyException, Files, Path, StandardCopyOption}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.jar.{JarEntry, JarOutputStream}
import javax.tools.ToolProvider
import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.scalatest.GivenWhenThen
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/*
 * @since   Nov.  1, 2026
 * @version Nov.  1, 2026
 * @author  ASAMI, Tomoharu
 */
final class InvocationClasspathSpec extends AnyWordSpec with Matchers with GivenWhenThen {
  "Invocation classpath" should {
    "isolate resolved JAR contents" which {
      "retain deferred classes and resources after the published path is overwritten" in {
        Given("a real runtime JAR and a different publication with deferred class and resource contents")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "old")
          val replacement = _runtime_jar(root.resolve("replacement"), "new")
          val resource = InvocationClasspath.open(Vector(original))
          try {
            _class_value(resource.loader, "fixture.Warmup") shouldBe "old"

            When("a different valid JAR overwrites the original path after the invocation loader opens its copy")
            Files.copy(replacement, original, StandardCopyOption.REPLACE_EXISTING)
            val retainedclass = _class_value(resource.loader, "fixture.TaskId")
            val retainedresource = _resource_text(resource.loader, "fixture/version.txt")
            val fresh = InvocationClasspath.open(Vector(original))
            try {
              val freshclass = _class_value(fresh.loader, "fixture.TaskId")
              val freshresource = _resource_text(fresh.loader, "fixture/version.txt")

              Then("the active invocation retains its old deferred contents and a fresh invocation sees the publication")
              retainedclass shouldBe "old"
              retainedresource shouldBe "old"
              freshclass shouldBe "new"
              freshresource shouldBe "new"
            } finally fresh.close()
          } finally resource.close()
        }
      }

      "preserve order, repeated entries, JAR names, and development directories" in {
        Given("same-named JARs, a repeated JAR, and a development resource directory in a resolved order")
        _with_directory { root =>
          val first = _runtime_jar(root.resolve("first"), "first")
          val second = _runtime_jar(root.resolve("second"), "second")
          val development = Files.createDirectories(root.resolve("classes"))
          Files.createDirectories(development.resolve("fixture"))
          Files.writeString(development.resolve("fixture/version.txt"), "directory")

          When("the invocation acquires its classpath")
          val resource = InvocationClasspath.open(Vector(first, development, second, first))
          try {
            val contents = resource.loader.getResources("fixture/version.txt").asScala.map { url =>
              Using.resource(url.openStream())(stream => new String(stream.readAllBytes(), StandardCharsets.UTF_8))
            }.toVector

            Then("every JAR occurrence has its own unchanged name and resource precedence follows the resolved order")
            resource.classpath(1) shouldBe development
            resource.classpath.filter(_ != development).map(_.getFileName.toString) shouldBe Vector.fill(3)("runtime.jar")
            resource.classpath.distinct.size shouldBe 4
            resource.loader.getURLs.toVector shouldBe resource.classpath.map(_.toUri.toURL)
            contents shouldBe Vector("first", "directory", "second", "first")
            _class_value(resource.loader, "fixture.TaskId") shouldBe "first"
          } finally resource.close()
          Files.isDirectory(development) shouldBe true
          Files.isRegularFile(first) shouldBe true
          Files.isRegularFile(second) shouldBe true
        }
      }
    }

    "own acquisition and cleanup" which {
      "close idempotently under simultaneous callers while preserving original inputs" in {
        Given("an opened real JAR and several callers sharing the same invocation resource")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "retained")
          val resource = InvocationClasspath.open(Vector(original))
          val directory = resource.directory
          val copied = resource.classpath.head
          _class_value(resource.loader, "fixture.Warmup") shouldBe "retained"
          val start = new CountDownLatch(1)
          val failures = new ConcurrentLinkedQueue[Throwable]()
          val threads = Vector.fill(6)(new Thread(() => {
            try {
              start.await()
              resource.close()
            } catch {
              case error: Throwable => failures.add(error); ()
            }
          }))

          When("all callers close the resource together and it is closed again afterwards")
          try {
            threads.foreach(_.start())
            start.countDown()
            threads.foreach(_.join(10000))
            resource.close()

            Then("cleanup succeeds once and removes only the invocation copies")
            threads.exists(_.isAlive) shouldBe false
            failures.asScala.toVector shouldBe empty
            Files.exists(copied) shouldBe false
            Files.exists(directory) shouldBe false
            Files.isRegularFile(original) shouldBe true
          } finally resource.close()
        }
      }

      "remove partial acquisition when a later classpath entry fails" in {
        Given("a regular JAR followed by an unusable classpath entry and an invocation-only temporary parent")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "retained")
          val temporaryparent = Files.createDirectory(root.resolve("invocations"))

          When("acquisition fails after copying the first JAR")
          val failure = intercept[NullPointerException] {
            InvocationClasspath.open(Vector(original, null), Some(temporaryparent))
          }
          val remaining = Using.resource(Files.list(temporaryparent))(_.iterator().asScala.toVector)

          Then("the original failure survives and all partially acquired paths are removed")
          failure.getSuppressed.toVector shouldBe empty
          remaining shouldBe empty
          Files.isRegularFile(original) shouldBe true
        }
      }
    }
  }

  "CNCF invocation lifetime" should {
    "restore launcher state" which {
      "use the stabilized property and context loader and remove copies on ordinary completion" in {
        Given("a runtime main that records its property and context-loader resource URL")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "success", _recording_body)
          val record = root.resolve("classpath.txt")
          val oldloader = Thread.currentThread().getContextClassLoader
          val oldclasspath = sys.props.get("java.class.path")

          When("the runtime returns normally")
          val status = new CncfInvoker().invoke(Vector(original), Vector(record.toString))
          val copied = Path.of(Files.readString(record))
          val resourceurl = Files.readString(root.resolve("classpath.txt.resource"))

          Then("both runtime classpath views refer to the private copy and launcher state and files are restored")
          status shouldBe 0
          copied should not be (original)
          resourceurl should include(copied.toUri.toURL.toString)
          Files.exists(copied.getParent.getParent) shouldBe false
          Files.isRegularFile(original) shouldBe true
          Thread.currentThread().getContextClassLoader shouldBe oldloader
          sys.props.get("java.class.path") shouldBe oldclasspath
        }
      }

      "clean copies and restore an absent classpath property when main throws" in {
        Given("a runtime main that records its private copy and then throws")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "failure", _recording_body + "throw new IllegalStateException(\"runtime failure\");")
          val record = root.resolve("classpath.txt")
          val oldloader = Thread.currentThread().getContextClassLoader
          val oldclasspath = sys.props.remove("java.class.path")
          try {
            When("the runtime invocation fails")
            val failure = intercept[IllegalStateException] {
              new CncfInvoker().invoke(Vector(original), Vector(record.toString))
            }
            val copied = Path.of(Files.readString(record))

            Then("the runtime failure survives and cleanup restores the absent property and context loader")
            failure.getMessage shouldBe "runtime failure"
            Files.exists(copied.getParent.getParent) shouldBe false
            Thread.currentThread().getContextClassLoader shouldBe oldloader
            sys.props.get("java.class.path") shouldBe None
            Files.isRegularFile(original) shouldBe true
          } finally {
            oldclasspath.foreach(value => sys.props.update("java.class.path", value))
          }
        }
      }

      "suppress cleanup failures without deleting files the invocation does not own" in {
        Given("a failing runtime that leaves an unowned file in the invocation temporary directory")
        _with_directory { root =>
          val body = _recording_body + """
            java.nio.file.Path copy = java.nio.file.Path.of(System.getProperty("java.class.path"));
            java.nio.file.Files.writeString(copy.getParent().getParent().resolve("unowned.txt"), "keep");
            throw new IllegalStateException("primary runtime failure");
          """
          val original = _runtime_jar(root.resolve("published"), "failure", body)
          val record = root.resolve("classpath.txt")
          val oldloader = Thread.currentThread().getContextClassLoader
          val oldclasspath = sys.props.get("java.class.path")
          var directory: Path = null
          try {
            When("main fails and cleanup cannot remove the nonempty temporary directory")
            val failure = intercept[IllegalStateException] {
              new CncfInvoker().invoke(Vector(original), Vector(record.toString))
            }
            val copied = Path.of(Files.readString(record))
            directory = copied.getParent.getParent

            Then("the primary failure retains cleanup evidence and the unowned file remains intact")
            failure.getMessage shouldBe "primary runtime failure"
            failure.getSuppressed.toVector.exists(_.isInstanceOf[DirectoryNotEmptyException]) shouldBe true
            Files.exists(copied) shouldBe false
            Files.readString(directory.resolve("unowned.txt")) shouldBe "keep"
            Thread.currentThread().getContextClassLoader shouldBe oldloader
            sys.props.get("java.class.path") shouldBe oldclasspath
          } finally {
            if (directory != null) _delete(directory)
          }
        }
      }
    }

    "clean up during JVM shutdown" which {
      "remove the private JAR directory when runtime main calls System.exit" in {
        Given("a separate JVM whose tiny runtime main records its invocation copy and exits")
        _with_directory { root =>
          val original = _runtime_jar(root.resolve("published"), "exit", _recording_body + "System.exit(17);")
          val record = root.resolve("classpath.txt")
          val java = Path.of(System.getProperty("java.home"), "bin", "java")
          val processclasspath = Vector(
            classOf[InvocationClasspathSpec], classOf[CncfInvoker],
            classOf[scala.Option[?]], classOf[scala.deriving.Mirror]
          ).map(_.getProtectionDomain.getCodeSource.getLocation.toURI).map(Path.of(_).toString).distinct.mkString(File.pathSeparator)

          When("the subprocess invokes that runtime and terminates through System.exit")
          val process = new ProcessBuilder(
            java.toString, "-cp", processclasspath, "cncf.launcher.InvocationClasspathExitProbe",
            original.toString, record.toString
          ).redirectErrorStream(true).redirectOutput(root.resolve("child.log").toFile).start()
          try {
            val terminated = process.waitFor(30, TimeUnit.SECONDS)

            Then("the hook removes the invocation copy before process termination and preserves the publication")
            withClue(Files.readString(root.resolve("child.log"), StandardCharsets.UTF_8)) {
              terminated shouldBe true
              process.exitValue() shouldBe 17
            }
            val copied = Path.of(Files.readString(record))
            copied should not be (original)
            Files.exists(copied.getParent.getParent) shouldBe false
            Files.isRegularFile(original) shouldBe true
          } finally {
            if (process.isAlive) {
              process.destroyForcibly()
              process.waitFor(10, TimeUnit.SECONDS)
            }
          }
        }
      }
    }
  }

  private val _recording_body = """
    java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]), System.getProperty("java.class.path"));
    java.net.URL resource = Thread.currentThread().getContextClassLoader().getResource("fixture/version.txt");
    java.nio.file.Files.writeString(java.nio.file.Path.of(args[0] + ".resource"), resource.toString());
  """

  private def _runtime_jar(root: Path, value: String, body: String = ""): Path = {
    val sources = Vector(
      "fixture/Warmup.java" -> s"package fixture; public class Warmup { public static String value() { return \"$value\"; } }",
      "fixture/TaskId.java" -> s"package fixture; public class TaskId { public static String value() { return \"$value\"; } }",
      "org/goldenport/cncf/CncfMain.java" -> s"package org.goldenport.cncf; public class CncfMain { public static void main(String[] args) throws Exception { $body } }"
    ).map { case (name, text) =>
      val path = root.resolve("sources").resolve(name)
      Files.createDirectories(path.getParent)
      Files.writeString(path, text, StandardCharsets.UTF_8)
      path
    }
    val classes = Files.createDirectories(root.resolve("classes"))
    val compiler = Option(ToolProvider.getSystemJavaCompiler).getOrElse(throw new IllegalStateException("JDK compiler required for tiny JAR fixtures"))
    val errors = new ByteArrayOutputStream()
    val arguments = Vector("--release", "17", "-d", classes.toString) ++ sources.map(_.toString)
    val status = compiler.run(null, null, errors, arguments*)
    if (status != 0) throw new IllegalStateException(errors.toString(StandardCharsets.UTF_8))
    val jar = root.resolve("runtime.jar")
    Using.resource(new JarOutputStream(Files.newOutputStream(jar))) { output =>
      Using.resource(Files.walk(classes)) { paths =>
        paths.iterator().asScala.filter(Files.isRegularFile(_)).foreach { path =>
          output.putNextEntry(new JarEntry(classes.relativize(path).toString.replace(File.separatorChar, '/')))
          Files.copy(path, output)
          output.closeEntry()
        }
      }
      output.putNextEntry(new JarEntry("fixture/version.txt"))
      output.write(value.getBytes(StandardCharsets.UTF_8))
      output.closeEntry()
    }
    jar
  }

  private def _class_value(loader: ClassLoader, name: String): String =
    Class.forName(name, true, loader).getMethod("value").invoke(null).asInstanceOf[String]

  private def _resource_text(loader: ClassLoader, name: String): String =
    Using.resource(loader.getResourceAsStream(name))(stream => new String(stream.readAllBytes(), StandardCharsets.UTF_8))

  private def _with_directory(f: Path => Unit): Unit = {
    val root = Files.createTempDirectory("cncf-invocation-spec-")
    try f(root) finally _delete(root)
  }

  private def _delete(root: Path): Unit = {
    if (Files.exists(root)) {
      Using.resource(Files.walk(root)) { paths =>
        paths.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_))
      }
    }
  }
}

object InvocationClasspathExitProbe {
  def main(args: Array[String]): Unit = {
    new CncfInvoker().invoke(Vector(Path.of(args(0))), Vector(args(1)))
    ()
  }
}
