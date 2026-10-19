package cncf.launcher

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.{CRC32, ZipEntry, ZipOutputStream}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import io.circe.Json
import io.circe.parser.parse
import org.scalacheck.{Gen, Prop, Test}
import org.scalatest.GivenWhenThen
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

/*
 * @since   Oct. 18, 2026
 * @version Oct. 18, 2026
 */
final class PlatformSubcomponentSpec extends AnyWordSpec with Matchers with GivenWhenThen {
  private val _token = Gen.choose(1, 12).flatMap(size => Gen.listOfN(size, Gen.alphaLowerChar)).map(_.mkString)
  private val _unsafe = Gen.oneOf("../escape", "/absolute", "a/../b", "a/./b", "a//b", "a\\b", "C:/drive", "", "a/", "a\u0000b")

  "Platform delivery selection" should {
    "select concrete payloads" which {
      "preserves generated ZIP bytes and executable modes across spaces and non-ASCII paths" in {
        Given("fifty generated identities and selected archive paths containing spaces and non-ASCII text")
        val samples = _token
        When("real metadata selection and real ZIP staging materialize each payload without executing it")
        val result = _check(samples) { token => _with_fixture { root =>
          Given("a generated selected CAR payload, declared executable and unrelated archive entry")
          val id = "org.example." + token
          val path = s"platform/darwin-arm64/Payload λ $token.app"
          val executable = s"Contents/MacOS/run $token"
          val resource = s"Contents/Resources/資料 $token.txt"
          val marker = root.resolve("must-not-run")
          val script = _bytes(s"#!/bin/sh\ntouch '$marker'\n")
          val data = _bytes(s"unchanged λ $token\u0000")
          val car = _archive(root, Some(_metadata(id, path, Vector(executable))),
            Vector(path + "/" + executable -> script, path + "/" + resource -> data, "unselected/other" -> _bytes("ignored")))
          val destination = root.resolve("new staging space λ")
          When("the production stage extracts the selected payload")
          val selection = PlatformSubcomponentStage.stage(car, id, "darwin", "arm64", destination)
          Then("file bytes and modes match the selection and the executable has not run")
          Files.readAllBytes(selection.payloadRoot.resolve(executable)).toVector shouldBe script.toVector
          Files.readAllBytes(selection.payloadRoot.resolve(resource)).toVector shouldBe data.toVector
          Files.getPosixFilePermissions(selection.payloadRoot.resolve(executable)) shouldBe PosixFilePermissions.fromString("rwxr-xr-x")
          Files.getPosixFilePermissions(selection.payloadRoot.resolve(resource)) shouldBe PosixFilePermissions.fromString("rw-r--r--")
          Files.getPosixFilePermissions(selection.payloadRoot.resolve("Contents")) shouldBe PosixFilePermissions.fromString("rwxr-xr-x")
          Files.exists(marker) shouldBe false
          Files.exists(destination.resolve("unselected")) shouldBe false
          parse(Files.readString(destination.resolve("selection.json"))).toOption shouldBe Some(selection.json)
          selection.sourceCar shouldBe car.toRealPath()
        }}
        Then("all fifty cases preserve bytes, modes, canonical provenance and the completion receipt")
        result.passed shouldBe true
        result.succeeded should be >= 50
        result.discarded shouldBe 0
      }

      "selects exactly the generated identity and platform without confusing another record" in {
        Given("fifty generated distinct platform component identities")
        val samples = _token
        When("the public metadata selector resolves each identity from a multi-platform manifest")
        val result = _check(samples) { token =>
          Given("one generated identity published for two different platforms")
          val id = "org.example." + token
          val first = _record(id, "platform/App.app", Vector("bin/run"))
          val other = first.mapObject(_.add("os", Json.fromString("linux")))
          val metadata = Json.obj("schemaVersion" -> Json.fromInt(1), "subcomponents" -> Json.arr(other, first)).noSpaces
          When("the selector requests exactly Darwin arm64")
          val selected = PlatformSubcomponent.select(metadata, id, "darwin", "arm64")
          Then("the selected record has the requested identity and platform")
          selected.id shouldBe id
          selected.os shouldBe "darwin"
          selected.architecture shouldBe "arm64"
        }
        Then("all fifty selections use the complete identity/OS/architecture tuple")
        result.passed shouldBe true
        result.succeeded should be >= 50
        result.discarded shouldBe 0
      }

      "rejects generated missing identities and OS or architecture mismatches" in {
        Given("fifty generated identities with only a Darwin arm64 record")
        val samples = _token
        When("selection requests a missing identity, another OS or another architecture")
        val result = _check(samples) { token =>
          Given("only the generated identity's Darwin arm64 payload")
          val id = "org.example." + token
          val metadata = _metadata(id, "platform/App.app", Vector("bin/run"))
          When("each required tuple member is changed independently")
          val failures = Vector(
            intercept[CncfException](PlatformSubcomponent.select(metadata, id + ".missing", "darwin", "arm64")),
            intercept[CncfException](PlatformSubcomponent.select(metadata, id, "linux", "arm64")),
            intercept[CncfException](PlatformSubcomponent.select(metadata, id, "darwin", "x86_64")))
          Then("all three requests are rejected")
          failures.size shouldBe 3
        }
        Then("all fifty mismatches fail instead of selecting a fallback payload")
        result.passed shouldBe true
        result.succeeded should be >= 50
        result.discarded shouldBe 0
      }

      "rejects duplicate records, unsupported schema and malformed metadata" in {
        Given("duplicate identity/platform records, invalid schema and malformed required fields")
        val record = _record("org.example.app", "platform/App.app", Vector("bin/run"))
        val invalid = Vector("{", "{}", _metadata("org.example.app", "platform/App.app", Vector("bin/run")).replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
          Json.obj("schemaVersion" -> Json.fromInt(1), "subcomponents" -> Json.arr(record, record)).noSpaces,
          Json.obj("schemaVersion" -> Json.fromInt(1), "subcomponents" -> Json.arr(record.mapObject(_.remove("executables")))).noSpaces)
        When("each invalid manifest is interpreted")
        val failures = invalid.map(metadata => intercept[CncfException](PlatformSubcomponent.select(metadata, "org.example.app", "darwin", "arm64")))
        Then("every malformed or non-unique selection is rejected")
        failures.size shouldBe invalid.size
      }

      "rejects generated traversal, absolute, backslash and malformed executable paths" in {
        Given("fifty generated unsafe relative path forms")
        val samples = _unsafe
        When("unsafe forms occur in either the payload root or executable metadata")
        val result = _check(samples) { path =>
          Given("the generated unsafe path in payload and executable metadata")
          val metadata = Vector(_metadata("org.example.app", path, Vector("bin/run")), _metadata("org.example.app", "platform/App.app", Vector(path)))
          When("the real selector admits the metadata paths")
          val failures = metadata.map(value => intercept[CncfException](PlatformSubcomponent.select(value, "org.example.app", "darwin", "arm64")))
          Then("neither unsafe path can become a selected payload")
          failures.size shouldBe 2
        }
        Then("all fifty cases reject unsafe metadata before any extraction")
        result.passed shouldBe true
        result.succeeded should be >= 50
        result.discarded shouldBe 0
      }
    }

    "admit archives before writing" which {
      "rejects absent, duplicate, malformed and oversized archive metadata" in {
        Given("CARs with absent, duplicate, malformed or over-64-KiB metadata")
        _with_fixture { root =>
          val valid = _metadata("org.example.app", "platform/App.app", Vector("bin/run"))
          val cases = Vector((None, Vector.empty[(String, Array[Byte])]),
            (Some(valid), Vector("platform-subcomponents.json" -> _bytes(valid))),
            (Some("{"), Vector.empty[(String, Array[Byte])]),
            (Some(" " * (PlatformSubcomponent.metadataLimit + 1)), Vector.empty[(String, Array[Byte])]))
          When("the staging entry point reads every CAR")
          cases.zipWithIndex.foreach { case ((metadata, entries), index) =>
            Given("a separate CAR for the invalid metadata case")
            val folder = Files.createDirectory(root.resolve(index.toString))
            val car = _archive(folder, metadata, entries)
            When("the production stage reads that CAR")
            val failure = intercept[CncfException](_stage(car, folder.resolve("output")))
            Then("metadata rejection leaves that destination absent")
            failure.getMessage should not be empty
            Files.exists(folder.resolve("output")) shouldBe false
          }
          Then("none of the rejected metadata cases creates a destination")
          cases.indices.foreach(index => Files.exists(root.resolve(index.toString).resolve("output")) shouldBe false)
        }
      }

      "rejects unsafe selected archive paths before creating the destination" in {
        Given("selected archive entries with traversal, empty, dot and backslash segments")
        _with_fixture { root =>
          val names = Vector("../escape", "a/../../escape", "a//b", "./b", "a\\b")
          val metadata = _metadata("org.example.app", "platform/App.app", Vector("bin/run"))
          When("each unsafe selected entry is staged alongside the declared executable")
          names.zipWithIndex.foreach { case (name, index) =>
            Given("one real ZIP containing the unsafe selected entry")
            val folder = Files.createDirectory(root.resolve(index.toString))
            val car = _archive(folder, Some(metadata), Vector("platform/App.app/bin/run" -> _bytes("executable"), "platform/App.app/" + name -> _bytes("unsafe")))
            When("the stage admits selected ZIP paths")
            val failure = intercept[CncfException](_stage(car, folder.resolve("output")))
            Then("that unsafe archive is rejected before destination creation")
            failure.getMessage should include("Unsafe")
            Files.exists(folder.resolve("output")) shouldBe false
          }
          Then("all destinations remain absent and no traversal output is materialized")
          names.indices.foreach(index => Files.exists(root.resolve(index.toString).resolve("output")) shouldBe false)
          Files.exists(root.resolve("escape")) shouldBe false
        }
      }

      "rejects duplicate selected names and file/directory or ancestor collisions" in {
        Given("duplicate files, file/directory aliases, and a file used as an ancestor")
        _with_fixture { root =>
          val variants = Vector(Vector("bin/run", "bin/run"), Vector("bin/run", "bin/run/"), Vector("bin/run", "bin", "bin/other"))
          When("each real ZIP entry table is admitted")
          variants.zipWithIndex.foreach { case (names, index) =>
            Given("one real ZIP entry table with the selected collision")
            val folder = Files.createDirectory(root.resolve(index.toString))
            val car = _archive(folder, Some(_metadata("org.example.app", "platform/App.app", Vector("bin/run"))), names.map(name => "platform/App.app/" + name -> _bytes("same")))
            When("the stage admits that table")
            val failure = intercept[CncfException](_stage(car, folder.resolve("output")))
            Then("the collision prevents materialization")
            failure.getMessage should not be empty
            Files.exists(folder.resolve("output")) shouldBe false
          }
          Then("each collision is rejected before a destination or receipt exists")
          variants.indices.foreach(index => Files.exists(root.resolve(index.toString).resolve("output")) shouldBe false)
        }
      }

      "rejects a missing executable and a file in place of the payload root" in {
        Given("a missing declared executable and an archive whose selected root is a file")
        _with_fixture { root =>
          val variants = Vector(Vector("platform/App.app/other" -> _bytes("x")), Vector("platform/App.app" -> _bytes("x")))
          When("the real stage admits the selected file table")
          variants.zipWithIndex.foreach { case (entries, index) =>
            Given("a real CAR with the missing executable or invalid root")
            val folder = Files.createDirectory(root.resolve(index.toString))
            val car = _archive(folder, Some(_metadata("org.example.app", "platform/App.app", Vector("bin/run"))), entries)
            When("the stage admits the payload")
            val failure = intercept[CncfException](_stage(car, folder.resolve("output")))
            Then("the invalid payload leaves its destination absent")
            failure.getMessage should not be empty
            Files.exists(folder.resolve("output")) shouldBe false
          }
          Then("the malformed payloads leave no completed selection")
          variants.indices.foreach(index => Files.exists(root.resolve(index.toString).resolve("output")) shouldBe false)
        }
      }
    }

    "bound materialization" which {
      "enforces actual per-file stream bytes even when ZIP metadata understates them" in {
        Given("a compressed CAR with a 128-MiB-plus-one file and a falsified small central-directory size")
        _with_fixture { root =>
          val car = _large_archive(root, 1, PlatformSubcomponent.fileLimit + 1)
          val output = root.resolve("output")
          When("the stage reads the actual selected file stream")
          val failure = intercept[CncfException](_stage(car, output))
          Then("the byte limit fails, partial output is retained, and no receipt is published")
          failure.getMessage should include("streamed byte limits")
          Files.isDirectory(output) shouldBe true
          Files.exists(output.resolve("selection.json")) shouldBe false
          Files.size(output.resolve("payload/App.app/bin/run")) should be <= PlatformSubcomponent.fileLimit
        }
      }

      "enforces total stream bytes across individually permitted files" in {
        Given("three 90-MiB compressed selected files whose declared sizes are understated")
        _with_fixture { root =>
          val car = _large_archive(root, 3, 90L * 1024 * 1024)
          val output = root.resolve("output")
          When("the stage reads more than 256 MiB in total")
          val failure = intercept[CncfException](_stage(car, output))
          Then("the total byte limit retains incomplete output without a selection receipt")
          failure.getMessage should include("streamed byte limits")
          Files.isDirectory(output) shouldBe true
          Files.exists(output.resolve("selection.json")) shouldBe false
        }
      }

      "rejects more than 4096 selected entries before writing" in {
        Given("4097 distinct selected files")
        _with_fixture { root =>
          val entries = (0 to PlatformSubcomponent.entryLimit).map(index => s"platform/App.app/bin/$index" -> _bytes("x")).toVector
          val car = _archive(root, Some(_metadata("org.example.app", "platform/App.app", Vector("bin/0"))), entries)
          When("the real stage admits the archive entry count")
          val failure = intercept[CncfException](_stage(car, root.resolve("output")))
          Then("the count limit rejects the archive with no destination")
          failure.getMessage should include("4096")
          Files.exists(root.resolve("output")) shouldBe false
        }
      }

      "preserves existing destinations and rejects symlinked destination ancestors" in {
        Given("an existing destination containing user data and a symlinked prospective parent")
        _with_fixture { root =>
          val existing = Files.createDirectory(root.resolve("existing"))
          Files.writeString(existing.resolve("keep"), "user data")
          val link = Files.createSymbolicLink(root.resolve("link"), existing)
          val car = _archive(root, Some(_metadata("org.example.app", "platform/App.app", Vector("bin/run"))), Vector("platform/App.app/bin/run" -> _bytes("not executed")))
          When("the caller requests existing, symlinked and relative destinations")
          val failures = Vector(existing, link.resolve("new"), link, Path.of("relative-stage")).map(output => intercept[CncfException](_stage(car, output)))
          Then("all are refused without overwriting or following the symlink")
          failures.size shouldBe 4
          Files.readString(existing.resolve("keep")) shouldBe "user data"
          Files.exists(existing.resolve("new")) shouldBe false
        }
      }
    }

    "expose the real command" which {
      "provides help and rejects missing, duplicate, unknown and runtime options" in {
        Given("help and invalid singleton option vectors")
        val invalid = Vector(Vector.empty, Vector("stage"), Vector("stage", "--car"), Vector("stage", "--car", "x", "--car", "y"),
          Vector("stage", "--unknown", "x"), Vector("stage", "--runtime", "recommended"), Vector("--help", "--car", "x"))
        When("the real command parses them and renders its help")
        val help = _capture(PlatformSubcomponentCommand.run(Vector("--help")))
        val failures = invalid.map(args => intercept[CncfException](PlatformSubcomponentCommand.parse(args)))
        Then("help has no staging effects and each invalid vector fails at the command boundary")
        help._1 shouldBe 0
        help._2 should include("--destination")
        failures.size shouldBe invalid.size
      }

      "stages through the real command and reports the actual receipt path" in {
        Given("a regular CAR and literal absolute paths with spaces")
        _with_fixture { root =>
          val car = _archive(root, Some(_metadata("org.example.app", "platform/App.app", Vector("bin/run"))), Vector("platform/App.app/bin/run" -> _bytes("actual bytes")))
          val output = root.resolve("CLI stage λ")
          val args = Vector("stage", "--car", car.toString, "--id", "org.example.app", "--os", "darwin", "--arch", "arm64", "--destination", output.toString)
          When("the public run method executes the staging action")
          val result = _capture(PlatformSubcomponentCommand.run(args))
          Then("stdout is the written selection and names the real extracted payload")
          result._1 shouldBe 0
          parse(result._2.trim).toOption shouldBe parse(Files.readString(output.resolve("selection.json"))).toOption
          parse(result._2.trim).toOption.get.hcursor.get[String]("payloadRoot").toOption shouldBe Some(output.resolve("payload/App.app").toRealPath().toString)
        }
      }
    }
  }

  private def _bytes(value: String): Array[Byte] = value.getBytes(StandardCharsets.UTF_8)
  private def _record(id: String, path: String, executables: Vector[String]): Json = Json.obj(
    "id" -> Json.fromString(id), "os" -> Json.fromString("darwin"), "architecture" -> Json.fromString("arm64"),
    "path" -> Json.fromString(path), "executables" -> Json.arr(executables.map(Json.fromString)*))
  private def _metadata(id: String, path: String, executables: Vector[String]): String =
    Json.obj("schemaVersion" -> Json.fromInt(1), "subcomponents" -> Json.arr(_record(id, path, executables))).noSpaces
  private def _stage(car: Path, output: Path): PlatformSubcomponent.Selection =
    PlatformSubcomponentStage.stage(car, "org.example.app", "darwin", "arm64", output)
  private def _check[A](generator: Gen[A])(body: A => Unit): Test.Result =
    Test.check(Test.Parameters.default.withMinSuccessfulTests(50).withWorkers(1), Prop.forAll(generator) { value => body(value); true })

  private def _with_fixture(body: Path => Unit): Unit = {
    val parent = Path.of(".codex-workflow/test-fixtures").toAbsolutePath.normalize
    Files.createDirectories(parent)
    val root = Files.createTempDirectory(parent, "platform-subcomponent-").toRealPath()
    try body(root) finally {
      Using.resource(Files.walk(root)) { stream => stream.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.delete) }
    }
  }

  private def _capture(action: => Int): (Int, String) = {
    val bytes = new ByteArrayOutputStream()
    val code = Using.resource(new PrintStream(bytes, true, "UTF-8")) { stream => Console.withOut(stream)(action) }
    code -> new String(bytes.toByteArray, StandardCharsets.UTF_8)
  }

  // A small real ZIP writer admits duplicate entries that ZipOutputStream deliberately refuses to create.
  private def _archive(root: Path, metadata: Option[String], entries: Vector[(String, Array[Byte])]): Path = {
    val output = new ByteArrayOutputStream()
    def _u16_(value: Int): Unit = { output.write(value & 255); output.write((value >>> 8) & 255) }
    def _u32_(value: Long): Unit = { _u16_((value & 65535).toInt); _u16_(((value >>> 16) & 65535).toInt) }
    val records = (metadata.toVector.map(value => "platform-subcomponents.json" -> _bytes(value)) ++ entries).map { case (name, bytes) =>
      val filename = _bytes(name)
      val crc = new CRC32(); crc.update(bytes)
      val offset = output.size()
      _u32_(0x04034b50L); _u16_(20); _u16_(0x800); _u16_(0); _u16_(0); _u16_(0)
      _u32_(crc.getValue); _u32_(bytes.length); _u32_(bytes.length); _u16_(filename.length); _u16_(0)
      output.write(filename); output.write(bytes)
      (filename, bytes.length, crc.getValue, offset)
    }
    val central = output.size()
    records.foreach { case (name, size, crc, offset) =>
      _u32_(0x02014b50L); _u16_(20); _u16_(20); _u16_(0x800); _u16_(0); _u16_(0); _u16_(0)
      _u32_(crc); _u32_(size); _u32_(size); _u16_(name.length); _u16_(0); _u16_(0); _u16_(0); _u16_(0); _u32_(0); _u32_(offset)
      output.write(name)
    }
    val size = output.size() - central
    _u32_(0x06054b50L); _u16_(0); _u16_(0); _u16_(records.size); _u16_(records.size); _u32_(size); _u32_(central); _u16_(0)
    Files.write(root.resolve("selected payload.car"), output.toByteArray)
  }

  private def _large_archive(root: Path, count: Int, size: Long): Path = {
    val car = root.resolve("large.car")
    Using.resource(new ZipOutputStream(Files.newOutputStream(car))) { output =>
      output.putNextEntry(new ZipEntry("platform-subcomponents.json"))
      output.write(_bytes(_metadata("org.example.app", "platform/App.app", Vector("bin/run"))))
      output.closeEntry()
      val buffer = new Array[Byte](64 * 1024)
      (0 until count).foreach { index =>
        output.putNextEntry(new ZipEntry("platform/App.app/bin/" + (if (index == 0) "run" else index.toString)))
        var remaining = size
        while (remaining > 0) { val length = math.min(remaining, buffer.length.toLong).toInt; output.write(buffer, 0, length); remaining -= length }
        output.closeEntry()
      }
    }
    val bytes = Files.readAllBytes(car)
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var offset = 0
    while (offset <= bytes.length - 46) {
      if (data.getInt(offset) == 0x02014b50) {
        val length = data.getShort(offset + 28) & 65535
        val name = new String(bytes, offset + 46, length, StandardCharsets.UTF_8)
        if (name.startsWith("platform/App.app/")) data.putInt(offset + 24, 1)
        offset += 46 + length + (data.getShort(offset + 30) & 65535) + (data.getShort(offset + 32) & 65535)
      } else offset += 1
    }
    Files.write(car, bytes)
  }
}
