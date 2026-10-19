package cncf.launcher

import java.nio.charset.StandardCharsets
import java.nio.file.Files

/*
 * @since   May. 17, 2026
 *  version Jun.  8, 2026
 *  version Aug.  6, 2026
 * @version Oct. 18, 2026
 * @author  ASAMI, Tomoharu
 */
object CncfLauncherMain {
  def main(args: Array[String]): Unit = {
    LauncherPaths.admitApplicationHome()
    val effectiveargs = _args_from_file().getOrElse(args.toVector)
    val code =
      try {
        if (effectiveargs.headOption.contains("platform"))
          PlatformSubcomponentCommand.run(effectiveargs.tail)
        else {
          val result = CncfLauncher().run(effectiveargs)
          if (effectiveargs.isEmpty || Set(Vector("help"), Vector("--help"), Vector("-h"),
            Vector("launcher", "help"), Vector("launcher", "--help")).contains(effectiveargs))
            println("Platform payload staging: cncf platform --help")
          result
        }
      }
      catch {
        case e: CncfException =>
          Console.err.println(e.getMessage)
          e.code
        case e: Throwable =>
          Console.err.println(e.getMessage)
          1
      }
    if (code != 0)
      sys.exit(code)
  }

  private def _args_from_file(): Option[Vector[String]] =
    sys.env.get("CNCF_LAUNCHER_ARGS_FILE").map { filename =>
      val bytes = Files.readAllBytes(java.nio.file.Paths.get(filename))
      if (bytes.isEmpty)
        Vector.empty
      else
        new String(bytes, StandardCharsets.UTF_8).split("\u0000", -1).toVector.dropRight(1)
    }
}
