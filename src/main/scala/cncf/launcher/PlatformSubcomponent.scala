package cncf.launcher

import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, LinkOption, Path}
import io.circe.{HCursor, Json}
import io.circe.parser.parse

/*
 * @since   Oct. 18, 2026
 * @version Oct. 18, 2026
 */
final case class PlatformSubcomponent(
  id: String,
  os: String,
  architecture: String,
  path: String,
  executables: Vector[String]
)

object PlatformSubcomponent {
  val metadataLimit: Int = 64 * 1024
  val entryLimit: Int = 4096
  val fileLimit: Long = 128L * 1024 * 1024
  val totalLimit: Long = 256L * 1024 * 1024

  final case class Selection(
    id: String,
    os: String,
    architecture: String,
    sourceCar: Path,
    payloadRoot: Path,
    executables: Vector[String]
  ) {
    def json: Json = Json.obj(
      "schemaVersion" -> Json.fromInt(1), "id" -> Json.fromString(id),
      "os" -> Json.fromString(os), "architecture" -> Json.fromString(architecture),
      "sourceCar" -> Json.fromString(sourceCar.toString),
      "payloadRoot" -> Json.fromString(payloadRoot.toString),
      "executables" -> Json.arr(executables.map(Json.fromString)*))
  }

  def select(metadata: String, id: String, os: String, architecture: String): PlatformSubcomponent = {
    Vector(id, os, architecture).foreach(validateIdentity)
    val json = parse(metadata).fold(error => throw CncfException(s"Invalid platform metadata: ${error.message}"), identity)
    val cursor = json.hcursor
    _fields(cursor, Set("schemaVersion", "subcomponents"))
    if (cursor.get[Int]("schemaVersion").toOption != Some(1))
      throw CncfException("Unsupported platform metadata schemaVersion")
    val records = cursor.get[Vector[Json]]("subcomponents").fold(
      _ => throw CncfException("platform metadata requires a subcomponents array"), identity).map(_decode)
    if (records.map(record => (record.id, record.os, record.architecture)).distinct.size != records.size)
      throw CncfException("Duplicate platform subcomponent identity/platform")
    records.filter(record => record.id == id && record.os == os && record.architecture == architecture) match {
      case Vector(selected) => selected
      case _ => throw CncfException(s"No unique platform subcomponent for $id/$os/$architecture")
    }
  }

  def validateIdentity(value: String): Unit = {
    if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]*"))
      throw CncfException("Invalid platform identity or platform token")
  }

  def relativePath(value: String): Path = {
    val segments = value.split("/", -1).toVector
    if (value.isEmpty || value.startsWith("/") || value.contains('\\') ||
      value.exists(character => Character.isISOControl(character)) ||
      segments.head.matches("[A-Za-z]:.*") || segments.exists(segment => segment.isEmpty || segment == "." || segment == ".."))
      throw CncfException(s"Unsafe platform relative path: $value")
    val path = Path.of(value)
    if (path.isAbsolute) throw CncfException(s"Absolute platform path: $value")
    path
  }

  def readBounded(input: InputStream): String = {
    val bytes = input.readNBytes(metadataLimit + 1)
    if (bytes.length > metadataLimit) throw CncfException("Platform metadata exceeds 64 KiB")
    new String(bytes, StandardCharsets.UTF_8)
  }

  def admitAncestors(path: Path): Path = {
    if (!path.isAbsolute || path.normalize != path) throw CncfException("An absolute normalized path is required")
    var current = path.getRoot
    val iterator = path.iterator()
    while (iterator.hasNext) {
      current = current.resolve(iterator.next())
      if (Files.isSymbolicLink(current)) throw CncfException(s"Symlink path is forbidden: $current")
      if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && current != path && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
        throw CncfException(s"Path ancestor is not a directory: $current")
    }
    path
  }

  private def _decode(json: Json): PlatformSubcomponent = {
    val cursor = json.hcursor
    _fields(cursor, Set("id", "os", "architecture", "path", "executables"))
    val id = _string(cursor, "id")
    val os = _string(cursor, "os")
    val architecture = _string(cursor, "architecture")
    Vector(id, os, architecture).foreach(validateIdentity)
    val path = _string(cursor, "path")
    relativePath(path)
    val executables = cursor.get[Vector[String]]("executables").fold(
      _ => throw CncfException("Platform executables must be an array of relative paths"), identity)
    executables.foreach(relativePath)
    if (executables.distinct.size != executables.size) throw CncfException("Duplicate platform executable path")
    PlatformSubcomponent(id, os, architecture, path, executables)
  }

  private def _string(cursor: HCursor, key: String): String =
    cursor.get[String](key).fold(_ => throw CncfException(s"Missing or invalid platform field: $key"), identity)

  private def _fields(cursor: HCursor, expected: Set[String]): Unit = {
    if (!cursor.keys.exists(_.toSet == expected)) throw CncfException("Invalid platform metadata fields")
  }
}
