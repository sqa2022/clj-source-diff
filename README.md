# clj-source-diff

Compare the JVM Clojure source selected for one namespace on two classpaths. For example, compare the directories used in development with the JAR an application actually ships. The tool prints an EDN report with the selected path, SHA-256 and all source candidates on each side. It opens the files directly and does not load the inspected namespace.

## Try it

From this checkout, with the Clojure CLI installed, run this command in a POSIX shell:

```sh
clojure -M:run demo.which 'examples/portable:examples/jvm' examples/portable
```

On Windows, use `;` for the classpath separator:

```powershell
clojure -M:run demo.which 'examples/portable;examples/jvm' examples/portable
```

The first classpath selects `examples/jvm/demo/which.clj`, which defines `origin` as `:jvm`. The second selects `examples/portable/demo/which.cljc`, which defines it as `:portable`. Portable source appears first on the first classpath, but the JVM searches all roots for `.clj` before falling back to `.cljc`. Within one extension it searches roots in order. These are the [Clojure library loading rules](https://clojure.org/reference/libs).

To inspect an artifact, use the project's expanded classpath as the first argument after the namespace and the source JAR as the second. Run the tool from its own checkout. Relative paths on both classpaths resolve against that working directory. Pass explicit directories and JARs. A shell glob or a tools.deps alias is not an expanded classpath.

| EDN `:result` | Exit code | Meaning |
| --- | --- | --- |
| `:same` | 0 | Both sides select the same source path within their root and the same bytes. The root itself may change. |
| `:changed`, `:added`, `:removed` | 1 | The selected source path or bytes changed, or the namespace exists on only one side. |
| `:unknown-aot`, `:missing-both` | 2 | A compiled namespace initializer needs JVM resolution, or the namespace is absent from both classpaths. |

Invalid input also exits 2. This initial version covers regular source directories and ordinary JARs on the JVM. It does not model implicit JAR manifest classpaths, multi-release overlays, custom class loaders or ClojureScript. If any explicit root contains the namespace's AOT initializer, the report lists it and declines to predict a winner.

## Verify the example

```sh
clojure -M:test
```

The tests create a source JAR from the portable fixture, launch separate JVMs, and require `demo.which` from the development classpath and the release JAR. They also verify first-root precedence between two `.clj` files, byte-preserving repackaging, hyphenated namespace paths, AOT reporting and the CLI's nonzero status for a changed release. The suite only writes to a temporary directory. The library is callable as `clj-source-diff.core/compare-sources` with a namespace and two ordered vectors of directory or JAR paths.
