package cncf.launcher

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.{ZipEntry, ZipFile}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/*
 * @since   Oct. 18, 2026
 * @version Oct. 18, 2026
 */
object PlatformSubcomponentStage {
  private final case class Entry(entry: ZipEntry, relative: Path, directory: Boolean)
  private val _directory_mode = PosixFilePermissions.fromString("rwxr-xr-x")
  private val _file_mode = PosixFilePermissions.fromString("rw-r--r--")
  private val _executable_mode = PosixFilePermissions.fromString("rwxr-xr-x")

  def stage(car: Path, id: String, os: String, architecture: String, destination: Path): PlatformSubcomponent.Selection = {
    if (!car.isAbsolute || !car.getFileName.toString.endsWith(".car") || !Files.isRegularFile(car, LinkOption.NOFOLLOW_LINKS))
      throw CncfException("--car requires an absolute regular local .car file")
    val source = car.toRealPath()
    val target = PlatformSubcomponent.admitAncestors(destination)
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw CncfException(s"Stage destination already exists: $target")
    Using.resource(new ZipFile(source.toFile)) { archive =>
      val all = archive.entries().asScala.toVector
      val metadata = all.filter(_.getName == "platform-subcomponents.json")
      if (metadata.size != 1 || metadata.head.isDirectory)
        throw CncfException("CAR requires exactly one regular platform-subcomponents.json")
      val component = Using.resource(archive.getInputStream(metadata.head)) { input =>
        PlatformSubcomponent.select(PlatformSubcomponent.readBounded(input), id, os, architecture)
      }
      val entries = _entries(all, component)
      val payload = target.resolve("payload").resolve(PlatformSubcomponent.relativePath(component.path).getFileName)
      try {
        _directories(target.getParent)
        Files.createDirectory(target)
        Files.setPosixFilePermissions(target, _directory_mode)
        _directories(payload)
        var total = 0L
        entries.foreach { selected =>
          val output = payload.resolve(selected.relative)
          if (selected.directory) _directories(output)
          else {
            _directories(output.getParent)
            Using.resource(archive.getInputStream(selected.entry)) { input =>
              Using.resource(Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) { stream =>
                val buffer = new Array[Byte](64 * 1024)
                var size = 0L
                var count = input.read(buffer)
                while (count != -1) {
                  size += count
                  total += count
                  if (size > PlatformSubcomponent.fileLimit || total > PlatformSubcomponent.totalLimit)
                    throw CncfException("Platform extraction exceeds streamed byte limits")
                  stream.write(buffer, 0, count)
                  count = input.read(buffer)
                }
              }
            }
            Files.setPosixFilePermissions(output, _file_mode)
          }
        }
        component.executables.foreach { executable =>
          val file = payload.resolve(PlatformSubcomponent.relativePath(executable))
          if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw CncfException(s"Platform executable is not an extracted regular file: $executable")
          Files.setPosixFilePermissions(file, _executable_mode)
        }
        val selection = PlatformSubcomponent.Selection(component.id, component.os, component.architecture,
          source, payload.toRealPath(), component.executables)
        val bytes = selection.json.noSpaces.getBytes(StandardCharsets.UTF_8)
        if (bytes.length > PlatformSubcomponent.metadataLimit) throw CncfException("Selection exceeds 64 KiB")
        val receipt = target.resolve(".selection.json.partial")
        Files.write(receipt, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        Files.setPosixFilePermissions(receipt, _file_mode)
        Files.move(receipt, target.resolve("selection.json"))
        selection
      } catch {
        case NonFatal(error) => throw CncfException(s"Platform stage failed; partial output retained at $target: ${error.getMessage}")
      }
    }
  }

  private def _entries(all: Vector[ZipEntry], component: PlatformSubcomponent): Vector[Entry] = {
    val prefix = component.path + "/"
    val selected = all.filter(entry => entry.getName == component.path || entry.getName.startsWith(prefix))
    if (selected.isEmpty || selected.size > PlatformSubcomponent.entryLimit)
      throw CncfException("Selected platform entries are missing or exceed 4096 entries")
    val entries = selected.map { entry =>
      val raw = if (entry.isDirectory) entry.getName.dropRight(1) else entry.getName
      PlatformSubcomponent.relativePath(raw)
      if (raw == component.path && !entry.isDirectory) throw CncfException("Platform payload root must be a directory")
      val relative = if (raw == component.path) Path.of("") else PlatformSubcomponent.relativePath(raw.substring(prefix.length))
      Entry(entry, relative, entry.isDirectory)
    }
    if (entries.map(_.relative).distinct.size != entries.size) throw CncfException("Duplicate selected archive path")
    val files = entries.filterNot(_.directory).map(_.relative).toSet
    if (files.isEmpty) throw CncfException("Selected platform has no regular files")
    entries.foreach { selected =>
      var ancestor = selected.relative.getParent
      while (ancestor != null) {
        if (files.contains(ancestor)) throw CncfException("Selected archive has a file/directory ancestor collision")
        ancestor = ancestor.getParent
      }
    }
    component.executables.foreach { executable =>
      if (!files.contains(PlatformSubcomponent.relativePath(executable)))
        throw CncfException(s"Missing selected platform executable: $executable")
    }
    entries
  }

  private def _directories(path: Path): Unit = {
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
      _directories(path.getParent)
      Files.createDirectory(path)
      Files.setPosixFilePermissions(path, _directory_mode)
    }
  }
}
