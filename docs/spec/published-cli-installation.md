# Published component CLI installation

`cncf install-cli <name> --published-target <component[:version]>` installs the
requested command name against a repository component. Source-development
installation retains its existing `-dev` name and project-target behavior.
Published and source component targets are mutually exclusive.

The generated command delegates to normal `cncf <component[:version]> command`
with an operation selector and literal parameters. It retains the caller's cwd
for host configuration, excludes default components and uses normal CNCF command
termination. Explicit runtime selection is retained. Artifact and runtime
resolution remain owned by CNCF and Coursier; installation does not compile,
publish, copy runtime JARs or record an extracted CAR or source classpath.

An omitted component version records `newest`, not a concrete version.
On each invocation, the launcher finds the component through the normal local
repository index, reads its catalog and compares enabled stable and SNAPSHOT
versions numerically. A higher base version wins; a stable release wins against
the SNAPSHOT of the same base version. Disabled versions are excluded. The
resulting concrete version is delegated to CNCF. An explicitly supplied component version remains pinned. Runtime selection
is separate and follows normal launcher settings unless explicitly pinned.
For the published command wrapper, a pinned version selects that exact enabled
catalog version and activates its local CAR on every invocation, even when a
newer version is available. The canonical index identity, catalog metadata and
CAR runtime and ABI coordinates must agree; missing, disabled, ambiguous,
invalid or out-of-repository selections fail before invocation. The existing
wrapper's `command --force-exit --no-default-components` form identifies this
fixed-version activation; general fixed target-first execution retains its
normal CNCF resolution. Explicit CAR, SAR and development targets retain their
existing behavior.

For both `newest` and pinned published commands, the wrapper disables default
component activation with `--no-default-components`. The launcher adds the
standard local `repository/car` directory as a search repository so CNCF can
resolve additional CARs selected by the assembly. Explicit `--repository-dir`
entries retain search precedence, and arguments after `--` are passed through
literally.

A SNAPSHOT command resolves the current local publication on each invocation.
A missing local publication is a startup error and has no source fallback.
Existing running invocations and workflow results are not replayed by installation
or a later publication.

Without `--overwrite`, an existing command, including a dangling symlink, is
rejected. With `--overwrite`, replace a symlink itself and preserve its referent.

Executable specification: `cncf.launcher.PublishedCliInstallationSpec`.
