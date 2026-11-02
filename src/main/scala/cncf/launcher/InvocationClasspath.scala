package cncf.launcher

import java.net.URLClassLoader
import java.nio.file.{Files, Path}
import scala.collection.mutable.ArrayBuffer

/*
 * @since   Nov.  1, 2026
 * @version Nov.  1, 2026
 * @author  ASAMI, Tomoharu
 */
private[launcher] final class InvocationClasspath private (
  val classpath: Vector[Path],
  val loader: URLClassLoader,
  val directory: Path,
  private val _owned_paths: Vector[Path]
) extends AutoCloseable {
  private var _closed = false
  private var _hook_registered = false
  private val _shutdown_hook = new Thread(() => close(), "cncf-invocation-classpath-cleanup")

  private def _register_shutdown_hook(): Unit = synchronized {
    Runtime.getRuntime.addShutdownHook(_shutdown_hook)
    _hook_registered = true
  }

  override def close(): Unit = synchronized {
    if (!_closed) {
      _closed = true
      var failure: Throwable = null
      def _attempt_(action: => Unit): Unit = {
        try action catch {
          case error: Throwable =>
            if (failure == null) failure = error
            else if (failure ne error) failure.addSuppressed(error)
        }
      }

      // Release open ZIP handles before deleting any invocation-owned entry.
      _attempt_(loader.close())
      _owned_paths.reverseIterator.foreach(path => _attempt_ { Files.deleteIfExists(path); () })
      if (_hook_registered && Thread.currentThread() != _shutdown_hook) {
        _attempt_ {
          try Runtime.getRuntime.removeShutdownHook(_shutdown_hook) catch {
            // Shutdown has already started; its hook also uses this synchronized close.
            case _: IllegalStateException => ()
          }
          ()
        }
      }
      _hook_registered = false
      if (failure != null) throw failure
    }
  }
}

private[launcher] object InvocationClasspath {
  def open(classpath: Vector[Path], temporaryParent: Option[Path] = None): InvocationClasspath = {
    val directory = temporaryParent match {
      case Some(parent) => Files.createTempDirectory(parent, "cncf-invocation-classpath-")
      case None => Files.createTempDirectory("cncf-invocation-classpath-")
    }
    val ownedpaths = ArrayBuffer(directory)
    var loader: URLClassLoader = null
    var resource: InvocationClasspath = null
    try {
      val stabilized = classpath.zipWithIndex.map { case (entry, index) =>
        if (Files.isRegularFile(entry) && entry.getFileName.toString.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
          val entrydirectory = directory.resolve(index.toString)
          ownedpaths += entrydirectory
          Files.createDirectory(entrydirectory)
          val target = entrydirectory.resolve(entry.getFileName)
          // Track the target before copy so a partially created file is also owned.
          ownedpaths += target
          Files.copy(entry, target)
          target
        } else {
          entry
        }
      }
      loader = new URLClassLoader(stabilized.map(_.toUri.toURL).toArray, ClassLoader.getPlatformClassLoader)
      resource = new InvocationClasspath(stabilized, loader, directory, ownedpaths.toVector)
      resource._register_shutdown_hook()
      resource
    } catch {
      case primary: Throwable =>
        def _cleanup_(action: => Unit): Unit = {
          try action catch {
            case error: Throwable => if (primary ne error) primary.addSuppressed(error)
          }
        }
        if (resource != null) {
          _cleanup_(resource.close())
        } else {
          if (loader != null) _cleanup_(loader.close())
          ownedpaths.reverseIterator.foreach(path => _cleanup_ { Files.deleteIfExists(path); () })
        }
        throw primary
    }
  }
}
