# Payload WIP

A Scala 3 library for driving Cargo, rustup, and rustc from JVM code. Typed results, structured diagnostics, streaming build output, and a Cargo-like display — without shelling out and scraping text.

```scala
val api = RustProject.init(ProjectKind.Binary, os.pwd / "rust")
api.configure(
  PackageConfig(
    settings = PackageSettings(edition = Some("2021"), version = Some("0.1.0")),
    deps = Seq(Dep.crate("anyhow", "1"), Dep.crate("tokio", "1", features = Seq("rt-multi-thread"))),
  )
)
val b = api.build()
if !b.success then sys.exit(b.exitCode)
val r = api.runArtifact("app")
```

## Install

This library still for show

Requires `cargo`, `rustc`, and `rustup` on `PATH` for the methods that use them.

## Quick start

### Create a crate and build it

```scala
import rustapi.*

val api = RustProject.init(ProjectKind.Binary, os.pwd / "hello")
api.configure(
  PackageConfig(
    settings = PackageSettings(
      edition = Some("2021"), version = Some("0.1.0"),
      description = Some("hello from rustapi"),
    ),
    deps = Seq(Dep.crate("anyhow", "1")),
  )
)

os.write.over(api.root / "src" / "main.rs", """fn main() { println!("hi"); }""")

val b = api.build(release = true)
if !b.success then
  b.errors.foreach(d => System.err.print(d.rendered.getOrElse(d.message)))
  sys.exit(b.exitCode)
```

### A workspace with two libraries and a binary

```scala
val ws = RustProject.init(ProjectKind.Workspace, os.pwd / "work")
val tcp   = ws.newLibrary("tcp")
val utils = ws.newLibrary("utils")
val app   = ws.newBinary("app")

tcp.configure(PackageConfig(deps =
  Dep.crate("tokio", "1", features = Seq("net", "rt-multi-thread"))))
app.configure(PackageConfig(deps = Seq(
  Dep.local("tcp",   tcp.root),
  Dep.local("utils", utils.root),
  Dep.crate("anyhow", "1"),
)))

val b = ws.build()   // one cargo build at the workspace root
val t = ws.test()    // one cargo test, all members
```

`newLibrary`/`newBinary` create the crate (`cargo new --lib/--bin`), append it to `[workspace] members`, and invalidate the metadata cache.

## Dependencies

`Dep` has three variants, with smart constructors:

```scala
Dep.crate("rayon", "1.10")
Dep.crate("tokio", "1", features = Seq("rt-multi-thread", "macros"), defaultFeatures = false)
Dep.crate("log", "0.4", optional = true)
Dep.local("tcp", os.pwd / "tcp")
Dep.git("foo", "https://github.com/example/foo", branch = Some("main"))
```

Add via `PackageConfig` or directly:

```scala
api.addDependency(Dep.crate("serde", "1", features = Seq("derive")))
api.addDevDependency(Dep.crate("tempfile", "3"))
api.addBuildDependency(Dep.crate("cbindgen", "0.27"))
api.removeDependency("serde")
```

All `add*` calls are **idempotent** — if the dependency is already in the right section of `Cargo.toml`, nothing runs and nothing is logged. `Adding rayon v1.10 to dependencies for parallel` prints only when a write happens, matching `cargo add`.

## Build / check / test

```scala
val b: BuildResult = api.build(
  release     = false,
  target      = None,
  features    = Seq("foo"),
  allFeatures = false,
  locked      = false,
  offline     = false,
)

val c: CheckResult = api.check(allTargets = true)
val k: CheckResult = api.clippy(denyWarnings = true)
val t: TestResult  = api.test(filter = Some("sums"))
```

`BuildResult` extends `CommandResult`:

```scala
b.success / b.exitCode
b.artifacts       // workspace members only
b.allArtifacts    // including dependencies
b.diagnostics     // List[Diagnostic]
b.errors / b.warnings
b.rawStdout / b.rawStderr
```

`build` streams: each `Compiling <name> v<ver>` prints as the artifact record arrives; `Finished … in X.XXs` prints on success.

`test` runs **one** `cargo test` at the workspace root. On success, it prints Cargo's `Compiling`/`Finished`/`Running` lines and only non-empty `test result:` summaries. On failure, it prints Cargo's `error:` lines and the failing test's full output (assertion, panic, `test result: FAILED.`), filtering passing-suite noise.

For structured per-test events:

```scala
val (tr, events) = api.testJson()
// events: List[TestEvent] — name, status ("started"/"ok"/"failed"/"ignored"), stdout, suite
```

## Run

```scala
api.run(args = Seq("--verbose"), release = true)       // cargo run
api.runExample("demo", args = Seq("42"))               // cargo run --example
api.runArtifact("app", args = Seq("--port", "8080"))   // target/{debug,release}/app directly
api.runBinary(os.pwd / "some-binary")                  // an arbitrary binary
```

`run` / `runExample` / `runArtifact` inherit stdio, so the program gets a TTY, colors, stdin, and Ctrl-C. `runBinary` captures.

`runArtifact("app", release = true)` returns exit 127 if the binary isn't built — build first (`api.build(release = true)`), or use `run` which builds-and-runs.

## Output and rendering

Cargo's `Compiling`/`Finished`/`Running` lines are re-rendered through `Render.verb`:

```
   Compiling tcp v0.1.0 (/home/…/tcp)
    Finished `dev` profile [unoptimized + debuginfo] target(s) in 0.83s
     Running unittests src/lib.rs (target/debug/deps/tcp-…)
```

Colors are disabled when `NO_COLOR` is set or there's no console. Use `Render` directly:

```scala
println(Render.verb("Compiling", "foo v0.1.0"))
println(Render.ok("✓ done"))
println(Render.fail("✗ failed"))
```

Bring your own `Log` to capture or re-route output:

```scala
val quiet = new Log {
  def info(s: String) = (); def warn(s: String) = ()
  def error(s: String) = (); def debug(s: String) = (); def trace(s: String) = ()
}
api.withLog(quiet).build()
```

## Context

`RustProjectApi` is immutable; `with*` returns a new instance sharing the same caches with a modified `Context`:

```scala
api
  .withEnv(Map("RUST_LOG" -> "debug", "CARGO_TARGET_DIR" -> "/tmp/target"))
  .withTimeout(5.minutes)
  .withCheck(true)              // throw CargoError on nonzero exit
  .withWorkingDir(someDir)
  .withLog(customLog)
```

`Context` carries `cwd`, `env`, `timeout`, `check`, `log`. `env0` merges `CARGO_TERM_COLOR=never` and `RUST_BACKTRACE=0` for parseable Cargo output.

### `CARGO_TARGET_DIR`

Set it once on the API so every `cargo` invocation agrees:

```scala
val target = os.pwd / "out" / "rust-target"
val api = RustProject.init(ProjectKind.Binary, crateDir)
  .withEnv(Map("CARGO_TARGET_DIR" -> target.toString))
```

`targetDirFromMetadata()` asks `cargo metadata` and returns the resolved target dir (honors `CARGO_TARGET_DIR`, `.cargo/config.toml`, and workspaces):

```scala
val bin = api.targetDirFromMetadata() / "release" / "app"
```

## Manifest editing

```scala
api.setEdition("2021")
api.setPackageVersion("0.2.0")
api.setDescription("…")
api.setLicense("MIT OR Apache-2.0")
api.setAuthors(Seq("You <you@example.com>"))

api.addFeature("logging")
api.addFeature("logging", enable = false)
api.listFeatures()          // List[(String, Seq[String])]
api.hasFeature("logging")

api.addBin("server", "src/bin/server.rs")
api.addExample("demo", "examples/demo.rs")

api.readConfig() / api.writeConfig(text)    // .cargo/config.toml
```

Writes go through one `writeManifest` that compares bytes first and skips identical content, so an unchanged `configure` doesn't bump `Cargo.toml`'s mtime and trigger a Cargo rebuild.

## Metadata

```scala
api.metadata()                 // cached cargo metadata (ujson.Value)
api.refreshMetadata()          // force re-read
api.packageName()              // Option[String]
api.workspaceRoot()            // os.Path
api.targetDirFromMetadata()    // os.Path
api.workspaceMemberIds()       // Set[String]
api.packages()                 // List[ujson.Value]
api.dependencies()             // Seq[DependencyInfo]
api.dependencyNames()          // Set[String]
```

The cache is invalidated automatically by `writeManifest`, `cargo add`/`remove`, `generateLockfile`, and `ensureWorkspaceMember`.

## Toolchain

```scala
api.installedToolchains()
api.installToolchain("1.80.0")
api.setDefaultToolchain("1.80.0")
api.overrideToolchain("1.80.0")          // writes rust-toolchain.toml
api.installedComponents()
api.addTarget("wasm32-unknown-unknown")
api.which("rustc")
api.rustcSysroot()
api.hostTriple()
```

`requireToolchain` / `requireTarget` / `requireComponent` install-if-missing.

## Direct `rustc`

```scala
val c = api.rustcCheck(file)
val b = api.rustcCompile(file, outDir = os.pwd / "out", crateType = "bin")
api.rustcExplain("E0308")
api.lints()
```

## Error handling

Every subprocess that must succeed throws `CargoError`:

```scala
try api.build()
catch case e: CargoError =>
  System.err.println(e.detail)   // message, exit code, command, cwd, stdout, stderr
```

Methods that return a result type (`build`, `test`, `check`, …) don't throw — they return `success = false` and the full stdout/stderr. Check `result.success` and `sys.exit(result.exitCode)` yourself (or use `.withCheck(true)`).

`RustProjectApi.safe { api.build() }` gives `Either[CargoError, BuildResult]`.

## Parsers (standalone)

The Cargo JSON parsers don't need a `RustProjectApi` instance:

```scala
import rustapi.Parser

Parser.parseArtifacts(jsonLines)     // List[Artifact]
Parser.parseDiagnostics(jsonLines)   // List[Diagnostic]
Parser.parseMessage(ujson)           // Diagnostic
Parser.parseTestEvents(jsonLines)    // List[TestEvent]
Parser.parseTestResults(jsonLines)   // List[String]
```

`Artifact` exposes `name`, `version` (parsed from `package_id`), `kind`, `fresh`, `manifestPath`, `srcPath`, `displaySource` (`Some(dir)` for path deps), `isBuildScript`, `isTestTarget`, `primaryFile`.

## Mill integration

```scala
object rust extends Module:

  def runBin(): Command[Unit] = Task.Command:
    val crateDir  = moduleDir                // crate lives in moduleDir/rust
    val targetDir = Task.dest / "target"            // stable for a Task
    val bin       = targetDir / "release" / "rust"

    val api = RustProject.init(ProjectKind.Binary, crateDir)
      // .withEnv(Map("CARGO_TARGET_DIR" -> targetDir.toString))
    api.configure(
      PackageConfig(
        settings = PackageSettings(
          edition     = Some("2021"),
          version     = Some("0.1.0"),
          description = Some("memory-safe FFI bindings with a C ABI"),
          license     = Some("MIT OR Apache-2.0"),
          repository  = Some("https://github.com/example/safer-ffi"),
          authors     = Some(Seq("Your Name <you@example.com>"))
        ),
        deps      = Seq(RDep.crate("libc", "0.2"),
                        RDep.crate("thiserror", "2"),
                        RDep.crate("log", "0.4", optional = true)),
        devDeps   = Seq(RDep.crate("tempfile", "3")),
        buildDeps = Seq(RDep.crate("cbindgen", "0.27"))
      )
    )
    api.run(release = true)



`runBin` is a `Command` — Mill hashes its inputs (`rust/src/*.rs`, `Cargo.toml`) and skips the body when unchanged. 

> Import `rustapi.Dep as RDep` in `build.mill` — Mill's `mill.scalalib._` also defines `Dep`.

## Testing

```bash
mill project.test
```

Covers the JSON parsers against real Cargo output shapes, `Dep` display/argv, the `Toml` scanner, and end-to-end `fmt --check` / `build`+`test` / `addDependency`-idempotency against a temp crate (skipped when `cargo` isn't installed).

## Design notes

- **Facade.** `RustProjectApi` is a thin facade over domain classes — `Proc` (the only thing that spawns), `Context` (cwd/env/timeout/check/log), `Metadata` (the `cargo metadata` cache), `Manifest` (TOML read/write), `Deps`, `Build`, `Test`, `Run`, `Toolchain`, `Rustc`, `Cargo`. The domain objects are public (`api.meta`, `api.deps`, …) if you'd rather bypass the delegates.
- **One target dir, one cwd.** `Context.cwd` is the single "where do I run"; `workspaceRoot()` is the explicit workspace query. `CARGO_TARGET_DIR` is read through `targetDirFromMetadata()`.
- **No effect-system dependency.** Everything is synchronous. Wrap in `IO`/`ZIO`/`Kyo` at the call site if you want WIP.

