# Platform subcomponent staging

`cncf platform stage` selects and materializes one platform payload from an
ordinary, locally packaged CAR. It performs no runtime selection, download,
installation or executable invocation.

```sh
cncf platform --help
cncf platform stage --car /absolute/control-center.car \
  --id org.simplemodeling.textus.controlcenter.menubar --os darwin --arch arm64 \
  --destination /absolute/new-stage
```

All options are singleton and required. Paths are literal; the destination must
be absent and its ancestors must not be symlinks. Existing outputs are never
overwritten or deleted. A failed write retains its partial destination, without
a completed `selection.json`; retry requires a new destination.

The CAR contains one regular `platform-subcomponents.json`, at most 64 KiB:

```json
{"schemaVersion":1,"subcomponents":[{"id":"org.simplemodeling.textus.controlcenter.menubar","os":"darwin","architecture":"arm64","path":"platform/darwin-arm64/Textus Control Center.app","executables":["Contents/MacOS/TextusControlCenterMenuBar"]}]}
```

Records have exactly these fields. Identity/platform tokens are nonempty ASCII
letters, digits, dots, underscores or hyphens, beginning with a letter or digit.
Duplicate identity/platform tuples, missing selections and malformed metadata
are rejected. Paths are relative slash-separated paths with no absolute,
backslash, drive-prefix, empty, dot, dot-dot or control-character segments.
Executable paths are distinct regular files relative to the selected root.

Only the selected path is extracted to `payload/<selected-root-name>` under the
new destination. Selected archive entries are checked for duplicates and
file/directory/ancestor collisions before materialization. Limits are 4,096
selected entries, 128 MiB per file and 256 MiB total. Byte limits are enforced
while reading actual streams, including when ZIP sizes understate their data.
JDK ZIP streams create only directories and regular files, never symlinks.
Declared executables receive mode 0755, other files 0644, directories 0755;
file bytes are unchanged.

After all extraction and executable checks succeed, `selection.json` and
stdout contain the same schema-1 JSON record with exactly `schemaVersion`,
`id`, `os`, `architecture`, `sourceCar`, `payloadRoot`, `executables`.
`sourceCar` and `payloadRoot` are canonical absolute paths. Executable paths
remain relative to `payloadRoot`. This is a delivery selection, with no
content-integrity certificate, digest, signing trust or registry semantics.

The first bundled form supplies Darwin arm64 `Textus Control Center.app` to
Textus's `menu-bar install` command. Separate CAR distribution and the rest of
the producer Phase 2 roadmap remain outstanding; this route does not close
that phase.

[PlatformSubcomponentSpec](../../src/test/scala/cncf/launcher/PlatformSubcomponentSpec.scala)
defines metadata selection, bounded real ZIP extraction, permissions, failure
retention and command semantics. Native installation and login acceptance
belong to the Textus/application route.
