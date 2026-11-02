# Runtime invocation classpath lifetime

`CncfInvoker` stabilizes the resolved classpath for each invocation before it
loads `org.goldenport.cncf.CncfMain`. Runtime selectors, including latest and
SNAPSHOT resolution, keep their existing meaning.

Each regular JAR is copied into a fresh invocation-owned temporary directory.
The classpath retains its original order and duplicates. Each occurrence has
its own subdirectory, so identical file names cannot collide and JAR names
remain unchanged. Non-JAR entries, including development class directories,
retain their original paths. Both the runtime loader URLs and the temporary
`java.class.path` property use this stabilized classpath.

Replacement of a published source JAR after copying cannot alter classes or
resources loaded later in the current invocation. A later invocation resolves
and copies its own current inputs. Copying is not a transaction with a publisher
that writes concurrently during the copy itself.

The package-private `InvocationClasspath` resource owns the loader and exactly
the paths it creates. Its idempotent, synchronized close releases the loader
before deleting those paths, and never deletes original inputs or traverses a
runtime-created directory tree. Partial acquisition and exceptional invocation
also clean up owned paths. Cleanup failures are suppressed onto the primary
failure rather than replacing it. The invoker restores the previous context
classloader and `java.class.path` even when invocation or cleanup fails.

A JVM shutdown hook is registered before loading the runtime main class. It
closes the same resource when runtime code calls `System.exit`, including force
exit. Ordinary completion removes the hook after cleanup. JVM termination that
does not run shutdown hooks, such as `Runtime.halt`, cannot provide this cleanup.

There is no persistent runtime image, manifest, fixed version selector, global
lock, source override, or eager class preload.

Executable specification:
[InvocationClasspathSpec](../../src/test/scala/cncf/launcher/InvocationClasspathSpec.scala).
