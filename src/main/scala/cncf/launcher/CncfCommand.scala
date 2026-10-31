package cncf.launcher

/*
 * @since   May. 17, 2026
 *  version Jun. 29, 2026
 *  version Jul. 28, 2026
 *  version Aug. 12, 2026
 * @version Oct. 31, 2026
 * @author  ASAMI, Tomoharu
 */
sealed trait CncfCommand

object CncfCommand {
  final case class InstallCli(
    name: String,
    projectDev: Option[String],
    operationPrefix: Option[String],
    binDir: Option[String],
    fileParams: Vector[String],
    componentDevDirs: Vector[String],
    overwrite: Boolean,
    runtimeVersion: Option[String] = None,
    runtimeSelectionPolicy: Option[RuntimeSelectionPolicy] = None,
    runtimeNoCompatiblePolicy: Option[RuntimeNoCompatiblePolicy] = None,
    runtimeDevDir: Option[String] = None,
    launcherDevDir: Option[String] = None,
    publishedTarget: Option[CncfArtifactSelector] = None
  ) extends CncfCommand {
    if (publishedTarget.nonEmpty && (projectDev.nonEmpty || componentDevDirs.nonEmpty))
      throw CncfException("--published-target cannot be combined with source development targets")
    publishedTarget.foreach { target =>
      if (target.name.startsWith("-") || target.name.contains("/") || target.name.contains("\\") ||
          target.name == "." || target.name == ".." || target.kind != CncfArtifactKind.Auto)
        throw CncfException("--published-target requires a named component[:version]")
    }
    def installedName: String =
      if (publishedTarget.nonEmpty || name.endsWith("-dev")) name else s"${name}-dev"
  }

  final case class Execute(
    args: Vector[String],
    runtimeVersion: Option[String],
    runtimeDevDir: Option[String],
    runtimeBundleDir: Option[String] = None,
    developmentTarget: Option[ExecuteDevelopmentTarget] = None
  ) extends CncfCommand

  final case class ExecuteDevelopmentTarget(
    path: String,
    explicit: Boolean
  )

  // Deprecated compatibility surface. Keep parsing/execution for existing
  // scripts, but do not advertise cncf dev commands in public help.
  sealed trait Dev extends CncfCommand {
    def options: DevOptions
  }

  final case class DevOptions(
    target: DevTarget = DevTarget.ProjectDev(None),
    artifactRepository: Option[String] = None,
    runtimeVersion: Option[String] = None,
    runtimeSelectionPolicy: Option[RuntimeSelectionPolicy] = None,
    runtimeNoCompatiblePolicy: Option[RuntimeNoCompatiblePolicy] = None,
    runtimeDevDir: Option[String] = None,
    executionProfile: Option[DevExecutionProfile] = None,
    port: Option[String] = None,
    componentDevDirs: Vector[String] = Vector.empty,
    runtimeArgs: Vector[String] = Vector.empty,
    useProjectClasspath: Boolean = true,
    includeProjectDevDir: Boolean = true,
    stopExisting: Boolean = false,
    forceExisting: Boolean = false,
    passthrough: Vector[String] = Vector.empty
  )

  object Dev {
    final case class Classpath(options: DevOptions) extends Dev
    final case class Check(options: DevOptions) extends Dev
    final case class Server(options: DevOptions) extends Dev
    final case class Stop(options: DevOptions) extends Dev
    final case class ServerEmulation(options: DevOptions, args: Vector[String]) extends Dev
    final case class Client(options: DevOptions, args: Vector[String]) extends Dev
    final case class Command(options: DevOptions, operation: String, args: Vector[String]) extends Dev
  }

  sealed trait Runtime extends CncfCommand
  object Runtime {
    final case class Version(runtimeVersion: Option[String], runtimeDevDir: Option[String]) extends Runtime
    case object Current extends Runtime
    case object LocalList extends Runtime
    case object RemoteList extends Runtime
    case object Refresh extends Runtime
    case object CatalogShow extends Runtime
    final case class Descriptor(format: String) extends Runtime
    final case class BaseProvided(format: String) extends Runtime
    case object Channels extends Runtime
    final case class Install(version: String) extends Runtime
    final case class Use(version: String, target: RuntimeUseTarget) extends Runtime
    final case class CacheStatus() extends Runtime
    final case class ConfigShow() extends Runtime
  }

  sealed trait Repository extends CncfCommand
  object Repository {
    final case class ListArtifacts(kind: Option[String], includeDevelopment: Boolean, developmentDirs: Vector[String]) extends Repository
    final case class Show(target: String, kind: Option[String], includeDevelopment: Boolean, developmentDirs: Vector[String]) extends Repository
  }

  sealed trait Supervisor extends CncfCommand
  object Supervisor {
    case object Serve extends Supervisor
  }

  sealed trait Evidence extends CncfCommand
  object Evidence {
    final case class List(format: String) extends Evidence
    final case class Show(instanceId: String, format: String) extends Evidence
  }

  sealed trait Lifecycle extends CncfCommand
  object Lifecycle {
    case object Ensure extends Lifecycle
    final case class Submit(request: LifecycleSupervisorRequest) extends Lifecycle
    final case class Lookup(requestId: String) extends Lifecycle
  }


  enum DevTarget {
    case ProjectDev(path: Option[String])
    case Name(value: String)
    case CarFile(path: String)
    case ProjectCar(path: String)
  }

  enum RuntimeUseTarget {
    case Auto, Global, Project
  }

  enum DevExecutionProfile {
    case LocalPersistent

    def name: String =
      this match {
        case LocalPersistent => "local-persistent"
      }
  }

  object DevExecutionProfile {
    def parse(value: String): DevExecutionProfile =
      value.trim.toLowerCase match {
        case "local-persistent" | "persistent-dev" =>
          DevExecutionProfile.LocalPersistent
        case other =>
          throw CncfException(s"unknown cncf dev profile: $other")
      }
  }

  case object LauncherVersion extends CncfCommand
  case object RuntimeHelp extends CncfCommand
  case object LauncherHelp extends CncfCommand
}

object CncfCommandParser {
  def parse(args: Vector[String]): CncfCommand = {
    if (args == Vector("--version") || args == Vector("version")) {
      CncfCommand.Runtime.Version(None, None)
    } else if (args == Vector("launcher", "version") || args == Vector("launcher", "--version")) {
      CncfCommand.LauncherVersion
    } else if (args == Vector("help") || args == Vector("--help") || args == Vector("-h")) {
      CncfCommand.RuntimeHelp
    } else if (args.isEmpty || args == Vector("launcher", "help") || args == Vector("launcher", "--help")) {
      CncfCommand.LauncherHelp
    } else {
      val (runtimeversion, selectionpolicy, nocompatiblepolicy, runtimedevdir, runtimebundledir, rest) = _take_global_runtime_options(args)
      if (runtimebundledir.nonEmpty && (runtimeversion.nonEmpty || selectionpolicy.nonEmpty || nocompatiblepolicy.nonEmpty || runtimedevdir.nonEmpty))
        throw CncfException("--runtime-bundle-dir cannot be combined with other runtime selection options")
      rest match {
        case Vector("--version") | Vector("version") if runtimebundledir.nonEmpty =>
          throw CncfException("--runtime-bundle-dir is supported only for direct execute commands")
        case Vector("--version") | Vector("version") =>
          CncfCommand.Runtime.Version(runtimeversion, runtimedevdir)
        case _ =>
          rest.headOption match {
            case Some("install-cli") if runtimebundledir.nonEmpty =>
              throw CncfException("--runtime-bundle-dir is supported only for direct execute commands")
            case Some("install-cli") =>
              _parse_install_cli(rest.tail, runtimeversion, selectionpolicy, nocompatiblepolicy, runtimedevdir)
            case Some("dev") if runtimebundledir.nonEmpty =>
              throw CncfException("--runtime-bundle-dir is supported only for direct execute commands")
            case Some("dev") =>
              _parse_dev(rest.tail, runtimeversion, selectionpolicy, nocompatiblepolicy, runtimedevdir)
            case Some(_) if runtimebundledir.nonEmpty && _is_runtime_execute(rest) =>
              val (executeargs, developmenttarget) = _runtime_execute(rest)
              CncfCommand.Execute(executeargs, runtimeversion, runtimedevdir, runtimebundledir, developmenttarget)
            case Some(_) if runtimebundledir.nonEmpty =>
              throw CncfException("--runtime-bundle-dir is supported only for direct execute commands")
            case Some("runtime") =>
              _parse_runtime(rest.tail)
            case Some("repository") =>
              _parse_repository(rest.tail)
            case Some("launcher") =>
              _parse_launcher(rest.tail)
            case Some(_) if _is_runtime_execute(rest) =>
              val (executeargs, developmenttarget) = _runtime_execute(rest)
              CncfCommand.Execute(executeargs, runtimeversion, runtimedevdir, None, developmenttarget)
            case Some(other) =>
              throw CncfException(s"unknown cncf command: $other")
            case None if runtimebundledir.nonEmpty =>
              throw CncfException("--runtime-bundle-dir is supported only for direct execute commands")
            case None =>
              CncfCommand.LauncherHelp
          }
      }
    }
  }

  private def _parse_launcher(args: Vector[String]): CncfCommand =
    args match {
      case Vector("supervisor", "serve") => CncfCommand.Supervisor.Serve
      case Vector("supervisor") => throw CncfException("cncf launcher supervisor requires serve")
      case Vector("lifecycle", "ensure") => CncfCommand.Lifecycle.Ensure
      case Vector("lifecycle", "lookup", requestid) => CncfCommand.Lifecycle.Lookup(_lifecycle_request_id(requestid))
      case values if values.headOption.contains("lifecycle") && values.drop(1).headOption.contains("submit") => CncfCommand.Lifecycle.Submit(_lifecycle_request(values.drop(2)))
      case Vector("lifecycle") => throw CncfException("cncf launcher lifecycle requires ensure, submit, or lookup")
      case Vector("evidence", "list", "--format", format) => CncfCommand.Evidence.List(_evidence_format(format))
      case Vector("evidence", "list", value) if value.startsWith("--format=") => CncfCommand.Evidence.List(_evidence_format(value.stripPrefix("--format=")))
      case Vector("evidence", "show", instanceid, "--format", format) => CncfCommand.Evidence.Show(_evidence_instance_id(instanceid), _evidence_format(format))
      case Vector("evidence", "show", instanceid, value) if value.startsWith("--format=") => CncfCommand.Evidence.Show(_evidence_instance_id(instanceid), _evidence_format(value.stripPrefix("--format=")))
      case Vector("evidence") => throw CncfException("cncf launcher evidence requires list or show")
      case other => throw CncfException(s"unknown cncf launcher command: ${other.mkString(" ")}")
    }

  private def _evidence_format(value: String): String =
    if (value == "json") value else throw CncfException("cncf launcher evidence format must be json")

  private def _evidence_instance_id(value: String): String =
    Option(value).map(_.trim).filter(_.nonEmpty).getOrElse(throw CncfException("cncf launcher evidence show requires an instance id"))

  private def _lifecycle_request(values: Vector[String]): LifecycleSupervisorRequest = {
    if (values.size % 2 != 0) throw CncfException("cncf launcher lifecycle submit requires named arguments")
    val entries = values.grouped(2).foldLeft(Map.empty[String, String]) { (z, pair) =>
      val key = pair.head
      val value = pair(1)
      if (!key.startsWith("--") || z.contains(key)) throw CncfException("cncf launcher lifecycle submit arguments are invalid")
      z.updated(key, value)
    }
    val allowed = Set("--request-id", "--idempotency-key", "--artifact-id", "--action", "--operator-subject-id", "--deadline-at")
    if (entries.keySet != allowed) throw CncfException("cncf launcher lifecycle submit arguments are invalid")
    val action = LifecycleAction.parse(entries("--action")).getOrElse(throw CncfException("cncf launcher lifecycle action is invalid"))
    val deadline = scala.util.Try(java.time.Instant.parse(entries("--deadline-at"))).toOption.getOrElse(throw CncfException("cncf launcher lifecycle deadline is invalid"))
    LifecycleSupervisorRequest(
      _lifecycle_required(entries, "--request-id"),
      _lifecycle_required(entries, "--idempotency-key"),
      _lifecycle_required(entries, "--artifact-id"),
      action,
      _lifecycle_required(entries, "--operator-subject-id"),
      deadline
    )
  }

  private def _lifecycle_request_id(value: String): String =
    Option(value).map(_.trim).filter(_.nonEmpty).getOrElse(throw CncfException("cncf launcher lifecycle lookup requires a request id"))

  private def _lifecycle_required(values: Map[String, String], key: String): String =
    Option(values(key)).map(_.trim).filter(_.nonEmpty).getOrElse(throw CncfException("cncf launcher lifecycle submit arguments are invalid"))

  private def _parse_repository(args: Vector[String]): CncfCommand.Repository = {
    if (args.isEmpty) throw CncfException("cncf repository requires list or show")
    val operation = args.head
    var kind: Option[String] = None
    var includedevelopment = false
    var developmentdirs = Vector.empty[String]
    var positional = Vector.empty[String]
    var i = 1
    while (i < args.length) {
      args(i) match {
        case "--kind" =>
          if (i + 1 >= args.length) throw CncfException("--kind requires car or sar")
          kind = Some(_repository_kind(args(i + 1)))
          i += 2
        case value if value.startsWith("--kind=") =>
          kind = Some(_repository_kind(value.stripPrefix("--kind=")))
          i += 1
        case "--include-development" =>
          includedevelopment = true
          i += 1
        case "--development-dir" =>
          if (i + 1 >= args.length) throw CncfException("--development-dir requires a value")
          developmentdirs :+= args(i + 1)
          i += 2
        case value if value.startsWith("--development-dir=") =>
          developmentdirs :+= value.stripPrefix("--development-dir=")
          i += 1
        case value if value.startsWith("--") => throw CncfException(s"unknown cncf repository option: $value")
        case value =>
          positional :+= value
          i += 1
      }
    }
    operation match {
      case "list" if positional.isEmpty => CncfCommand.Repository.ListArtifacts(kind, includedevelopment, developmentdirs)
      case "show" if positional.size == 1 => CncfCommand.Repository.Show(positional.head, kind, includedevelopment, developmentdirs)
      case "list" => throw CncfException("cncf repository list accepts only repository options")
      case "show" => throw CncfException("cncf repository show requires one qualified component id, artifact id, or component directory")
      case other => throw CncfException(s"unknown cncf repository command: $other")
    }
  }

  private def _repository_kind(value: String): String = value.toLowerCase match {
    case "car" => "car"
    case "sar" => "sar"
    case other => throw CncfException(s"unsupported repository artifact kind: $other")
  }

  private def _parse_install_cli(
    args: Vector[String],
    runtimeversion: Option[String],
    selectionpolicy: Option[RuntimeSelectionPolicy],
    nocompatiblepolicy: Option[RuntimeNoCompatiblePolicy],
    runtimedevdir: Option[String]
  ): CncfCommand.InstallCli = {
    var name: Option[String] = None
    var projectdev: Option[String] = None
    var publishedtarget: Option[CncfArtifactSelector] = None
    var operationprefix: Option[String] = None
    var bindir: Option[String] = None
    var fileparams = Vector.empty[String]
    var componentdevdirs = Vector.empty[String]
    var overwrite = false
    var i = 0
    while (i < args.length) {
      args(i) match {
        case "--published-target" =>
          if (i + 1 >= args.length) throw CncfException("--published-target requires a value")
          publishedtarget = Some(CncfArtifactSelector.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--published-target=") =>
          publishedtarget = Some(CncfArtifactSelector.parse(x.stripPrefix("--published-target=")))
          i += 1
        case "--project-dev" =>
          if (i + 1 >= args.length) throw CncfException("--project-dev requires a value")
          projectdev = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--project-dev=") =>
          projectdev = Some(x.stripPrefix("--project-dev="))
          i += 1
        case "--operation-prefix" =>
          if (i + 1 >= args.length) throw CncfException("--operation-prefix requires a value")
          operationprefix = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--operation-prefix=") =>
          operationprefix = Some(x.stripPrefix("--operation-prefix="))
          i += 1
        case "--bin-dir" =>
          if (i + 1 >= args.length) throw CncfException("--bin-dir requires a value")
          bindir = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--bin-dir=") =>
          bindir = Some(x.stripPrefix("--bin-dir="))
          i += 1
        case "--file-param" =>
          if (i + 1 >= args.length) throw CncfException("--file-param requires a value")
          fileparams :+= args(i + 1)
          i += 2
        case x if x.startsWith("--file-param=") =>
          fileparams :+= x.stripPrefix("--file-param=")
          i += 1
        case "--component-dev-dir" =>
          if (i + 1 >= args.length) throw CncfException("--component-dev-dir requires a value")
          componentdevdirs :+= args(i + 1)
          i += 2
        case x if x.startsWith("--component-dev-dir=") =>
          componentdevdirs :+= x.stripPrefix("--component-dev-dir=")
          i += 1
        case "--overwrite" =>
          overwrite = true
          i += 1
        case x if x.startsWith("--") =>
          throw CncfException(s"unknown cncf install-cli option: $x")
        case x =>
          if (name.isEmpty) name = Some(x)
          else throw CncfException(s"unexpected cncf install-cli argument: $x")
          i += 1
      }
    }
    CncfCommand.InstallCli(
      name.getOrElse(throw CncfException("cncf install-cli requires a command name")),
      projectdev,
      operationprefix,
      bindir,
      fileparams,
      componentdevdirs,
      overwrite,
      runtimeVersion = runtimeversion,
      runtimeSelectionPolicy = selectionpolicy,
      runtimeNoCompatiblePolicy = nocompatiblepolicy,
      runtimeDevDir = runtimedevdir,
      publishedTarget = publishedtarget
    )
  }

  private def _take_global_runtime_options(args: Vector[String]): (Option[String], Option[RuntimeSelectionPolicy], Option[RuntimeNoCompatiblePolicy], Option[String], Option[String], Vector[String]) = {
    val out = Vector.newBuilder[String]
    var runtime: Option[String] = None
    var selectionpolicy: Option[RuntimeSelectionPolicy] = None
    var nocompatiblepolicy: Option[RuntimeNoCompatiblePolicy] = None
    var runtimedevdir: Option[String] = None
    var runtimebundledir: Option[String] = None
    var i = 0
    while (i < args.length) {
      args(i) match {
        case "--runtime" =>
          if (i + 1 >= args.length)
            throw CncfException("--runtime requires a value")
          runtime = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--runtime=") =>
          runtime = Some(x.stripPrefix("--runtime="))
          i += 1
        case "--runtime-selection" =>
          if (i + 1 >= args.length)
            throw CncfException("--runtime-selection requires a value")
          selectionpolicy = Some(RuntimeSelectionPolicy.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--runtime-selection=") =>
          selectionpolicy = Some(RuntimeSelectionPolicy.parse(x.stripPrefix("--runtime-selection=")))
          i += 1
        case "--runtime-no-compatible" =>
          if (i + 1 >= args.length)
            throw CncfException("--runtime-no-compatible requires a value")
          nocompatiblepolicy = Some(RuntimeNoCompatiblePolicy.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--runtime-no-compatible=") =>
          nocompatiblepolicy = Some(RuntimeNoCompatiblePolicy.parse(x.stripPrefix("--runtime-no-compatible=")))
          i += 1
        case "--runtime-dev-dir" | "--cncf-dev-dir" =>
          if (i + 1 >= args.length)
            throw CncfException(s"${args(i)} requires a value")
          runtimedevdir = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--runtime-dev-dir=") =>
          runtimedevdir = Some(x.stripPrefix("--runtime-dev-dir="))
          i += 1
        case x if x.startsWith("--cncf-dev-dir=") =>
          runtimedevdir = Some(x.stripPrefix("--cncf-dev-dir="))
          i += 1
        case "--runtime-bundle-dir" =>
          if (i + 1 >= args.length)
            throw CncfException("--runtime-bundle-dir requires a directory")
          runtimebundledir = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--runtime-bundle-dir=") =>
          runtimebundledir = Some(x.stripPrefix("--runtime-bundle-dir="))
          i += 1
        case x =>
          out += x
          i += 1
      }
    }
    (runtime, selectionpolicy, nocompatiblepolicy, runtimedevdir, runtimebundledir, out.result())
  }

  private def _is_runtime_execute(args: Vector[String]): Boolean =
    args match {
      case Vector(mode, _*) if _is_target_mode(mode) => true
      case Vector(target, mode, _*) if !target.startsWith("-") && !_is_reserved_target(target) && _is_target_mode(mode) => true
      case xs if xs.exists(_is_target_mode) && xs.headOption.exists(_.startsWith("--")) => true
      case _ => false
    }

  private def _runtime_execute(
    args: Vector[String]
  ): (Vector[String], Option[CncfCommand.ExecuteDevelopmentTarget]) =
    args match {
      case Vector(mode, _*) if _is_target_mode(mode) =>
        val activation = _current_project_runtime_args(args.tail)
        (
          activation ++ (mode +: args.tail),
          Option.when(activation.contains("--component-dev-dir=."))(
            CncfCommand.ExecuteDevelopmentTarget(".", explicit = false)
          )
        )
      case Vector(target, mode, rest @ _*) if !target.startsWith("-") && !_is_reserved_target(target) && _is_target_mode(mode) =>
        val trimmed = target.trim
        (
          _target_runtime_args(trimmed) ++ (mode +: rest.toVector),
          Option.when(
            trimmed == "." ||
              (_is_path_like_target(trimmed) && !trimmed.endsWith(".car") && !trimmed.endsWith(".sar"))
          )(CncfCommand.ExecuteDevelopmentTarget(trimmed, explicit = true))
        )
      case _ =>
        (args, None)
    }

  private def _current_project_runtime_args(args: Vector[String]): Vector[String] =
    if (_has_explicit_activation(args)) Vector.empty
    else Vector("--component-dev-dir=.")

  private def _target_runtime_args(target: String): Vector[String] = {
    val trimmed = target.trim
    if (trimmed.isEmpty)
      throw CncfException("cncf target is empty")
    else if (trimmed == ".")
      Vector("--component-dev-dir=.")
    else if (trimmed.endsWith(".car"))
      Vector(s"--component-file=${trimmed}")
    else if (trimmed.endsWith(".sar"))
      Vector(s"--subsystem-file=${trimmed}")
    else if (_is_path_like_target(trimmed))
      Vector(s"--component-dev-dir=${trimmed}")
    else {
      val parts = trimmed.split(":", 2)
      val name = parts(0)
      val version = if (parts.length == 2) Option(parts(1)).map(_.trim).filter(_.nonEmpty) else None
      Vector(Some(s"--textus.component=${name}"), version.map(v => s"--textus.component.version=${v}")).flatten
    }
  }

  private def _has_explicit_activation(args: Vector[String]): Boolean =
    args.exists { x =>
      x == "--no-project-classpath" ||
      x == "--component-dev-dir" ||
      x.startsWith("--component-dev-dir=") ||
      x == "--component-car-dir" ||
      x.startsWith("--component-car-dir=") ||
      x == "--subsystem-sar-dir" ||
      x.startsWith("--subsystem-sar-dir=") ||
      x == "--component-file" ||
      x.startsWith("--component-file=") ||
      x == "--subsystem-file" ||
      x.startsWith("--subsystem-file=") ||
      x == "--textus.component" ||
      x.startsWith("--textus.component=") ||
      x == "--textus.subsystem" ||
      x.startsWith("--textus.subsystem=")
    }

  private def _is_path_like_target(value: String): Boolean =
    value.contains("/") || value == ".." || value.startsWith("~")

  private def _is_target_mode(value: String): Boolean =
    value == "command" || value == "server" || value == "client"

  private def _is_reserved_target(value: String): Boolean =
    Set("runtime", "install-cli", "version", "help", "launcher", "dev").contains(value)

  private def _parse_dev(
    args: Vector[String],
    runtimeversion: Option[String],
    selectionpolicy: Option[RuntimeSelectionPolicy],
    nocompatiblepolicy: Option[RuntimeNoCompatiblePolicy],
    runtimedevdir: Option[String]
  ): CncfCommand.Dev = {
    if (args.isEmpty)
      throw CncfException("cncf dev requires a subcommand")
    val subcommand = args.head
    val (pre, passthrough) = args.tail.span(_ != "--")
    val (options, rest) = _parse_dev_options(pre, runtimeversion, selectionpolicy, nocompatiblepolicy, runtimedevdir)
    val effectiveoptions =
      if (passthrough.isEmpty) options
      else options.copy(passthrough = passthrough.tail)
    subcommand match {
      case "classpath" =>
        if (rest.nonEmpty) throw CncfException("cncf dev classpath does not take positional arguments")
        CncfCommand.Dev.Classpath(effectiveoptions)
      case "check" =>
        if (rest.nonEmpty) throw CncfException("cncf dev check does not take positional arguments")
        CncfCommand.Dev.Check(effectiveoptions)
      case "server" =>
        if (rest.nonEmpty) throw CncfException(s"unknown cncf dev server arguments: ${rest.mkString(" ")}")
        CncfCommand.Dev.Server(effectiveoptions)
      case "stop" =>
        if (rest.nonEmpty) throw CncfException(s"unknown cncf dev stop arguments: ${rest.mkString(" ")}")
        CncfCommand.Dev.Stop(effectiveoptions)
      case "server-emulation" | "server-emulator" | "emulate" =>
        CncfCommand.Dev.ServerEmulation(effectiveoptions, rest)
      case "client" =>
        CncfCommand.Dev.Client(effectiveoptions, rest)
      case "command" =>
        if (rest.isEmpty) throw CncfException("cncf dev command requires an operation")
        CncfCommand.Dev.Command(effectiveoptions, rest.head, rest.tail)
      case other =>
        throw CncfException(s"unknown cncf dev command: $other")
    }
  }

  private def _parse_dev_options(
    args: Vector[String],
    runtimeversion: Option[String],
    globalselectionpolicy: Option[RuntimeSelectionPolicy],
    nocompatiblepolicy: Option[RuntimeNoCompatiblePolicy],
    globalruntimedevdir: Option[String]
  ): (CncfCommand.DevOptions, Vector[String]) = {
    val rest = Vector.newBuilder[String]
    var target: Option[CncfCommand.DevTarget] = None
    var artifactrepository: Option[String] = None
    var runtimedevdir = globalruntimedevdir
    var selectionpolicy = globalselectionpolicy
    var runtimepolicy = nocompatiblepolicy
    var executionprofile: Option[CncfCommand.DevExecutionProfile] = None
    var port: Option[String] = None
    var componentdevdirs = Vector.empty[String]
    var runtimeargs = Vector.empty[String]
    var useprojectclasspath = true
    var includeprojectdevdir = true
    var stopexisting = false
    var forceexisting = false
    var i = 0
    while (i < args.length) {
      args(i) match {
        case "--project" | "--project-activation" =>
          throw CncfException(s"${args(i)} is no longer supported; use --project-dev, --name, --car-file, or --project-car")
        case x if x.startsWith("--project=") || x.startsWith("--project-activation=") =>
          throw CncfException(s"${x.takeWhile(_ != '=')} is no longer supported; use --project-dev, --name, --car-file, or --project-car")
        case "--project-dev" =>
          if (i + 1 >= args.length) throw CncfException("--project-dev requires a value")
          target = _set_dev_target(target, CncfCommand.DevTarget.ProjectDev(Some(args(i + 1))))
          i += 2
        case x if x.startsWith("--project-dev=") =>
          target = _set_dev_target(target, CncfCommand.DevTarget.ProjectDev(Some(x.stripPrefix("--project-dev="))))
          i += 1
        case "--name" =>
          if (i + 1 >= args.length) throw CncfException("--name requires a value")
          target = _set_dev_target(target, CncfCommand.DevTarget.Name(args(i + 1)))
          i += 2
        case x if x.startsWith("--name=") =>
          target = _set_dev_target(target, CncfCommand.DevTarget.Name(x.stripPrefix("--name=")))
          i += 1
        case "--artifact-repository" =>
          if (i + 1 >= args.length) throw CncfException("--artifact-repository requires a value")
          artifactrepository = Some(_artifact_repository(args(i + 1)))
          i += 2
        case x if x.startsWith("--artifact-repository=") =>
          artifactrepository = Some(_artifact_repository(x.stripPrefix("--artifact-repository=")))
          i += 1
        case "--car-file" =>
          if (i + 1 >= args.length) throw CncfException("--car-file requires a value")
          target = _set_dev_target(target, CncfCommand.DevTarget.CarFile(args(i + 1)))
          i += 2
        case x if x.startsWith("--car-file=") =>
          target = _set_dev_target(target, CncfCommand.DevTarget.CarFile(x.stripPrefix("--car-file=")))
          i += 1
        case "--project-car" =>
          if (i + 1 >= args.length) throw CncfException("--project-car requires a value")
          target = _set_dev_target(target, CncfCommand.DevTarget.ProjectCar(args(i + 1)))
          i += 2
        case x if x.startsWith("--project-car=") =>
          target = _set_dev_target(target, CncfCommand.DevTarget.ProjectCar(x.stripPrefix("--project-car=")))
          i += 1
        case "--runtime-dev-dir" | "--cncf-dev-dir" =>
          if (i + 1 >= args.length) throw CncfException(s"${args(i)} requires a value")
          runtimedevdir = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--runtime-dev-dir=") =>
          runtimedevdir = Some(x.stripPrefix("--runtime-dev-dir="))
          i += 1
        case "--runtime-selection" =>
          if (i + 1 >= args.length) throw CncfException("--runtime-selection requires a value")
          selectionpolicy = Some(RuntimeSelectionPolicy.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--runtime-selection=") =>
          selectionpolicy = Some(RuntimeSelectionPolicy.parse(x.stripPrefix("--runtime-selection=")))
          i += 1
        case "--runtime-no-compatible" =>
          if (i + 1 >= args.length) throw CncfException("--runtime-no-compatible requires a value")
          runtimepolicy = Some(RuntimeNoCompatiblePolicy.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--runtime-no-compatible=") =>
          runtimepolicy = Some(RuntimeNoCompatiblePolicy.parse(x.stripPrefix("--runtime-no-compatible=")))
          i += 1
        case "--profile" | "--execution-profile" | "--dev-profile" =>
          if (i + 1 >= args.length) throw CncfException(s"${args(i)} requires a value")
          executionprofile = Some(CncfCommand.DevExecutionProfile.parse(args(i + 1)))
          i += 2
        case x if x.startsWith("--profile=") =>
          executionprofile = Some(CncfCommand.DevExecutionProfile.parse(x.stripPrefix("--profile=")))
          i += 1
        case x if x.startsWith("--execution-profile=") =>
          executionprofile = Some(CncfCommand.DevExecutionProfile.parse(x.stripPrefix("--execution-profile=")))
          i += 1
        case x if x.startsWith("--dev-profile=") =>
          executionprofile = Some(CncfCommand.DevExecutionProfile.parse(x.stripPrefix("--dev-profile=")))
          i += 1
        case x if x.startsWith("--cncf-dev-dir=") =>
          runtimedevdir = Some(x.stripPrefix("--cncf-dev-dir="))
          i += 1
        case "--port" =>
          if (i + 1 >= args.length) throw CncfException("--port requires a value")
          port = Some(args(i + 1))
          i += 2
        case x if x.startsWith("--port=") =>
          port = Some(x.stripPrefix("--port="))
          i += 1
        case "--no-project-classpath" =>
          useprojectclasspath = false
          includeprojectdevdir = false
          i += 1
        case "--no-project-component-dev-dir" =>
          includeprojectdevdir = false
          i += 1
        case "--component-dev-dir" =>
          if (i + 1 >= args.length) throw CncfException("--component-dev-dir requires a value")
          componentdevdirs :+= args(i + 1)
          i += 2
        case x if x.startsWith("--component-dev-dir=") =>
          componentdevdirs :+= x.stripPrefix("--component-dev-dir=")
          i += 1
        case "--stop-existing" | "--restart" =>
          stopexisting = true
          i += 1
        case "--force-existing" =>
          forceexisting = true
          i += 1
        case x if x.startsWith("--") =>
          runtimeargs :+= x
          if (!x.contains("=") && _runtime_arg_takes_value(x) && i + 1 < args.length) {
            runtimeargs :+= args(i + 1)
            i += 2
          } else {
            i += 1
          }
        case x =>
          rest ++= args.drop(i)
          i = args.length
      }
    }
    val effectivetarget = target.getOrElse(CncfCommand.DevTarget.ProjectDev(None))
    if (artifactrepository.nonEmpty && !effectivetarget.isInstanceOf[CncfCommand.DevTarget.Name])
      throw CncfException("--artifact-repository requires --name")
    (CncfCommand.DevOptions(
      target = effectivetarget,
      artifactRepository = artifactrepository,
      runtimeVersion = runtimeversion,
      runtimeSelectionPolicy = selectionpolicy,
      runtimeNoCompatiblePolicy = runtimepolicy,
      runtimeDevDir = runtimedevdir,
      executionProfile = executionprofile,
      port = port,
      componentDevDirs = componentdevdirs,
      runtimeArgs = runtimeargs,
      useProjectClasspath = useprojectclasspath,
      includeProjectDevDir = includeprojectdevdir,
      stopExisting = stopexisting,
      forceExisting = forceexisting
    ), rest.result())
  }

  private def _set_dev_target(
    current: Option[CncfCommand.DevTarget],
    next: CncfCommand.DevTarget
  ): Option[CncfCommand.DevTarget] =
    current match {
      case Some(_) => throw CncfException("cncf dev target options are mutually exclusive: use only one of --project-dev, --name, --car-file, --project-car")
      case None => Some(next)
    }

  private def _artifact_repository(value: String): String =
    Option(value).map(_.trim).filter(_.nonEmpty).getOrElse(throw CncfException("--artifact-repository requires a nonempty value"))

  private def _runtime_arg_takes_value(arg: String): Boolean = {
    val name = arg.takeWhile(_ != '=')
    name.startsWith("--textus.") ||
      name.startsWith("--cncf.") ||
      Set(
        "--workspace",
        "--repository-dir",
        "--component-dir",
        "--component-car-dir",
        "--component-sar-dir",
        "--component-factory-class",
        "--sample-main-class",
        "--subsystem-sar-dir",
        "--subsystem-dir",
        "--subsystem"
      ).contains(name)
  }

  private def _parse_runtime(args: Vector[String]): CncfCommand.Runtime =
    args match {
      case Vector("current") => CncfCommand.Runtime.Current
      case Vector("list") => CncfCommand.Runtime.LocalList
      case Vector("local", "list") => CncfCommand.Runtime.LocalList
      case Vector("remote", "list") => CncfCommand.Runtime.RemoteList
      case Vector("refresh") => CncfCommand.Runtime.Refresh
      case Vector("catalog", "show") => CncfCommand.Runtime.CatalogShow
      case Vector("descriptor") => CncfCommand.Runtime.Descriptor("yaml")
      case Vector("descriptor", "--format", format) => CncfCommand.Runtime.Descriptor(format)
      case Vector("descriptor", format) if format.startsWith("--format=") =>
        CncfCommand.Runtime.Descriptor(format.stripPrefix("--format="))
      case Vector("base-provided") => CncfCommand.Runtime.BaseProvided("yaml")
      case Vector("base-provided", "--format", format) => CncfCommand.Runtime.BaseProvided(format)
      case Vector("base-provided", format) if format.startsWith("--format=") =>
        CncfCommand.Runtime.BaseProvided(format.stripPrefix("--format="))
      case Vector("channels") => CncfCommand.Runtime.Channels
      case Vector("install", version) => CncfCommand.Runtime.Install(version)
      case Vector("use", version) =>
        CncfCommand.Runtime.Use(version, CncfCommand.RuntimeUseTarget.Auto)
      case Vector("use", version, "--global") =>
        CncfCommand.Runtime.Use(version, CncfCommand.RuntimeUseTarget.Global)
      case Vector("use", version, "--project") =>
        CncfCommand.Runtime.Use(version, CncfCommand.RuntimeUseTarget.Project)
      case Vector("cache", "status") => CncfCommand.Runtime.CacheStatus()
      case Vector("config", "show") => CncfCommand.Runtime.ConfigShow()
      case other =>
        throw CncfException(s"unknown cncf runtime command: ${other.mkString(" ")}")
    }

  val helpText: String =
    """Usage:
      |  cncf --version
      |  cncf version
      |  cncf launcher version
      |  cncf launcher evidence list --format json
      |  cncf launcher evidence show <instance-id> --format json
      |  cncf launcher lifecycle ensure
      |  cncf launcher lifecycle submit --request-id <id> --idempotency-key <key> --artifact-id <artifact> --action <start|stop|restart> --operator-subject-id <subject> --deadline-at <instant>
      |  cncf launcher lifecycle lookup <request-id>
      |  cncf [--runtime <version>] [--runtime-dev-dir <dir>] install-cli <command-base-name> [--project-dev <dir> | --published-target <component[:version]>] [--component-dev-dir <dir>...] [--operation-prefix <component.service>] [--file-param <name>...] [--bin-dir <dir>] [--overwrite]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] <target> command <operation> [args...]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] <target> server [args...]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] <target> client [args...]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] command <operation> [args...]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] server [args...]
      |  cncf [--runtime <version>|--runtime-dev-dir <dir>|--runtime-bundle-dir <dir>] client [args...]
      |  cncf runtime current
      |  cncf runtime list
      |  cncf runtime local list
      |  cncf runtime remote list
      |  cncf runtime refresh
      |  cncf runtime catalog show
      |  cncf runtime descriptor [--format yaml]
      |  cncf runtime base-provided [--format yaml]
      |  cncf runtime channels
      |  cncf runtime install <version>
      |  cncf runtime use <version>
      |  cncf runtime use <version> --global
      |  cncf runtime use <version> --project
      |  cncf runtime cache status
      |  cncf runtime config show
      |  cncf repository list [--kind car|sar] [--include-development] [--development-dir <dir>...]
      |  cncf repository show <qualified-component-id|artifact-id|component-dir> [--kind car|sar] [--include-development] [--development-dir <dir>...]
      |
      |Runtime:
      |  --runtime <version> overrides .cncf/version and ~/.cncf/version.
      |  Without --runtime, project/component runtime.cncf requirements use current-compatible selection by default.
      |  --runtime-selection=current-compatible|tested-latest|latest-compatible|newest-compatible selects the compatible runtime preference.
      |  --runtime-no-compatible=error|newest controls the fallback when no compatible runtime exists.
      |  --runtime-dev-dir <dir> uses a local CNCF runtime checkout for execute and installed development commands.
      |  --runtime-bundle-dir <dir> uses a sealed prebuilt runtime bundle for one direct execute command; it cannot be combined with other runtime selection options and is not accepted by install-cli.
      |  install-cli defers runtime selection to launcher configuration unless an explicit runtime option is supplied.
      |  An explicit --runtime or --runtime-dev-dir is pinned into the installed development command and validated against component requirements.
      |  cncf dev is deprecated; use target-first command, server, or client syntax, or install-cli for a fixed development command.
      |  Config runtime.dev-dir selects a managed development runtime when no explicit --runtime or --runtime-dev-dir is supplied.
      |  CNCF_VERSION/CNCF_RUNTIME_VERSION override the configured runtime version.
      |  CNCF_RUNTIME_DEV_DIR directly selects a local CNCF runtime checkout.
      |  CNCF_LAUNCHER_DEV_DIR directly selects a local cncf-launcher checkout.
      |  --launcher-home <dir> selects an explicit Launcher state-home root for isolated integration tests; omit it in normal operation, where cncf server uses ~/.cncf.
      |  cncf launcher evidence projects Launcher-owned shared server evidence without starting a service; list omits development directories and show returns one protected local-detail record.
      |  Legacy launcher supervisor serve and lifecycle ensure/submit/lookup commands are retired diagnostics (launcher-lifecycle-authority-retired). Use protected Control Center lifecycle Operations backed by textus-supervisor.
      |  Config development.enabled=true activates development.launcher.dev-dir and development.runtime.dev-dir.
      |  Config development.launcher.enabled and development.runtime.enabled override the common development switch independently.
      |  An enabled development selection requires its dev-dir unless a direct environment override supplies one.
      |  Config launcher.dev-dir/runtime.dev-dir are always active; development.* dev-dir values are switchable development candidates.
      |  --config <file> loads an additional launcher config file; CLI config wins over global/project config.
      |  --cncf-config <file> loads an additional CNCF runtime config file.
      |  Launcher config files may use yaml/yml, properties, props, or lightweight conf.
      |  Launcher conf/properties files support dotted key assignments such as runtime.dev-dir = <cncf-runtime-checkout>.
      |  Config cncf.launcher.dev.dir selects an sbt checkout for the launcher itself.
      |  Full JSON/XML/HOCON are CNCF runtime config formats, not launcher config formats.
      |
      |Execution:
      |  cncf command/server/client forwards to CncfMain using the selected runtime and runtime configuration.
      |  Runtime args before server/client/command are forwarded to CncfMain.
      |  Target-first execution adds target activation before command/server/client.
      |  <target> may be a component name, component:version, .car file, .sar file, or local component development directory.
      |  Named targets are resolved through configured component/subsystem repositories.
      |  Deprecated dev --name supports --artifact-repository <dir|url> to select one exclusive artifact repository.
      |  File targets activate that packaged artifact directly.
      |  Component source directories used as targets are passed as component-dev-dir runtime activation.
      |  Launcher settings load from ~/.cncf/launcher.yaml, ancestor conf/cncf/launcher.yaml and .cncf/launcher.yaml files, then cwd conf/cncf/launcher.yaml and .cncf/launcher.yaml.
      |  CNCF runtime settings load from ~/.cncf/config.yaml, ancestor conf/cncf/config.yaml and .cncf/config.yaml files, then cwd conf/cncf/config.yaml and .cncf/config.yaml.
      |  --component-dev-dir <dir> is a dependency component local override; missing dependency classpath is an error.
      |  Dependency components without local overrides are resolved by CNCF component repositories at runtime.
      |  The default local component repository is ~/.cncf/local/repository/car and ~/.cncf/local/repository/sar.
      |  Publish dependency components there with sbt cozyPublishLocalCar or sbt cozyPublishLocalSar.
      |  ~/.cncf/local is developer local publish state; ~/.cncf/cache is runtime-managed remote artifact cache.
      |  Snapshot components are local-only by default; missing snapshots should be published with sbt cozyPublishLocalCar.
      |  Repository discovery reads the local component index and only explicitly admitted development directories.
      |  Web app source lives under src/main/web; descriptor source metadata lives under src/main/web-inf.
      |  src/main/web/WEB-INF is for private Web resources, not generated descriptor source.
      |  textus server <artifact> is the CAR/SAR artifact launcher for repository-based application startup.
      |""".stripMargin
}
