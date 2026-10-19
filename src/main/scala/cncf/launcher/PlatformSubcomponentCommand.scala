package cncf.launcher

import java.nio.file.{Path, Paths}

/*
 * @since   Oct. 18, 2026
 * @version Oct. 18, 2026
 */
object PlatformSubcomponentCommand {
  final case class Stage(car: Path, id: String, os: String, architecture: String, destination: Path)

  val helpText: String =
    """Usage: cncf platform stage --car ABS.car --id ID --os OS --arch ARCH --destination ABS
      |       cncf platform --help
      |Stages one local CAR platform payload without running it. The destination must not exist.
      |Options are singleton; paths are literal. No runtime/configuration options apply.""".stripMargin

  def parse(args: Vector[String]): Option[Stage] = {
    if (args == Vector("--help") || args == Vector("stage", "--help")) None
    else {
      if (args.headOption != Some("stage")) throw CncfException("Expected platform stage; use platform --help")
      val allowed = Set("--car", "--id", "--os", "--arch", "--destination")
      var options = Map.empty[String, String]
      var index = 1
      while (index < args.size) {
        val key = args(index)
        if (!allowed.contains(key)) throw CncfException(s"Unknown platform stage option: $key")
        if (options.contains(key)) throw CncfException(s"Duplicate platform stage option: $key")
        if (index + 1 >= args.size || args(index + 1).startsWith("--") || args(index + 1).isEmpty)
          throw CncfException(s"$key requires a value")
        options += key -> args(index + 1)
        index += 2
      }
      val missing = allowed.diff(options.keySet)
      if (missing.nonEmpty) throw CncfException(s"Missing platform stage options: ${missing.toVector.sorted.mkString(", ")}")
      Some(Stage(Paths.get(options("--car")), options("--id"), options("--os"), options("--arch"), Paths.get(options("--destination"))))
    }
  }

  def run(args: Vector[String]): Int = parse(args) match {
    case None => println(helpText); 0
    case Some(command) =>
      val selection = PlatformSubcomponentStage.stage(command.car, command.id, command.os, command.architecture, command.destination)
      println(selection.json.noSpaces)
      0
  }
}
