package rustapi

import java.nio.file.Path
import toml.Toml


final case class RustProject private (root: os.Path, kind: ProjectKind):

  def manifest: os.Path = root / "Cargo.toml"
  def lockfile: os.Path = root / "Cargo.lock"

  // def init: RustProjectApi = RustProjectApi(this)

  /** Crate name from `Cargo.toml`'s `[package].name`, falling back to the
    * directory name if the manifest is missing/unreadable. */
  lazy val name: String =
    if !os.exists(manifest) then root.last
    else
      try
        Toml.entriesIn(os.read(manifest), "package")
          .get("name")
          .map(unquote)
          .filter(_.nonEmpty)
          .getOrElse(root.last)
      catch case _: Throwable => root.last

  private def unquote(s: String): String =
    val t = s.trim
    if t.length >= 2 && t.head == '"' && t.last == '"' then t.substring(1, t.length - 1)
    else t

  /** Best-effort target dir: honors `build.target-dir` in
    * `.cargo/config.toml`, else falls back to `<root>/target`. Use
    * `RustProjectApi.targetDirFromMetadata` when you have an API handle
    * and want the authoritative value (workspaces). */
  def targetDir: os.Path =
    val config = root / ".cargo" / "config.toml"
    if !os.exists(config) then root / "target"
    else
      val lines     = os.read(config).linesIterator.toVector
      val headerIdx = lines.indexWhere(_.trim == "[build]")
      if headerIdx == -1 then root / "target"
      else
        val end = lines.indexWhere(
          l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != "[build]",
          headerIdx + 1
        ) match
          case -1 => lines.length
          case i  => i
        val keyRe = """^\s*target-dir\s*=\s*"(.*)"\s*$""".r
        lines
          .slice(headerIdx + 1, end)
          .collectFirst { case keyRe(p) =>
            val path = java.nio.file.Path.of(p)
            if path.isAbsolute then os.Path(path) else root / p
          }
          .getOrElse(root / "target")

// ─────────────────────────────────────────────────────────────────────────────
// Diagnostics
// ─────────────────────────────────────────────────────────────────────────────

enum DiagnosticLevel:
  case Error, Warning, Note, Help, Ice, FailureNote, Unknown

final case class Span(
    file: String,
    lineStart: Long,
    lineEnd: Long,
    columnStart: Long,
    columnEnd: Long
)

final case class Diagnostic(
    level: DiagnosticLevel,
    message: String,
    code: Option[String],
    spans: List[Span],
    rendered: Option[String]
):
  def render: String =
    rendered.getOrElse(s"[${level}] $message${code.fold("")(c => s" ($c)")}")

// ─────────────────────────────────────────────────────────────────────────────
// Build artifacts
// ─────────────────────────────────────────────────────────────────────────────

final case class Artifact(
    kind: List[String],
    crateTypes: List[String],
    name: String,
    packageId: String,
    files: List[Path],
    fresh: Boolean = false,
    manifestPath: String = "",
    srcPath: String = ""
):
  /** Version parsed out of a Cargo package id:
    *   `"path+file:///…/tcp#0.1.0"`               → `"0.1.0"`
    *   `"registry+https://…/index#rayon@1.12.0"`  → `"1.12.0"`
    */
  def version: String =
    val hash = packageId.lastIndexOf('#')
    if hash < 0 then ""
    else
      val tail = packageId.substring(hash + 1)
      val at   = tail.lastIndexOf('@')
      if at >= 0 then tail.substring(at + 1) else tail

  /** `"rayon"` for registry deps, or the crate dir path for path deps —
    * for display. */
  def displaySource: Option[String] =
    if packageId.startsWith("path+file://") then
      val after = packageId.stripPrefix("path+file://")
      Some(after.take(after.lastIndexOf('#')))
    else None

  def isTestTarget: Boolean =
    kind.exists(k => Set("lib", "bin", "test", "example", "bench").contains(k))

  /** First filename — the compiled `.rlib`/`.so`/exe — for
    * "Running unittests (…)". */
  def primaryFile: Option[Path] = files.headOption

  def isBuildScript: Boolean = kind.contains("custom-build")

// ─────────────────────────────────────────────────────────────────────────────
// Command results
// ─────────────────────────────────────────────────────────────────────────────

sealed trait CommandResult:
  def success: Boolean
  def exitCode: Int
  def stdout: String
  def stderr: String

final case class CommandOutput(
    success: Boolean,
    exitCode: Int,
    stdout: String,
    stderr: String
) extends CommandResult

final case class CheckResult(
    success: Boolean,
    exitCode: Int,
    diagnostics: List[Diagnostic],
    rawStderr: String
) extends CommandResult:
  def stdout: String = ""
  def stderr: String = rawStderr

  def hasErrors: Boolean = diagnostics.exists(_.level == DiagnosticLevel.Error)
  def errors: List[Diagnostic]   = diagnostics.filter(_.level == DiagnosticLevel.Error)
  def warnings: List[Diagnostic] = diagnostics.filter(_.level == DiagnosticLevel.Warning)

  /** Plain-text summary of the result. */
  def summary: String =
    if success then s"ok (exit $exitCode)"
    else s"failed (exit $exitCode, ${errors.size} errors, ${warnings.size} warnings)"

final case class TestResult(
    success: Boolean,
    exitCode: Int,
    stdout: String,
    stderr: String
) extends CommandResult

final case class BuildResult(
    success: Boolean,
    exitCode: Int,
    artifacts: List[Artifact],
    diagnostics: List[Diagnostic],
    rawStdout: String,
    rawStderr: String,
    allArtifacts: List[Artifact] = Nil
) extends CommandResult:
  def stdout: String = rawStdout
  def stderr: String = rawStderr
  def errors: List[Diagnostic]   = diagnostics.filter(_.level == DiagnosticLevel.Error)
  def warnings: List[Diagnostic] = diagnostics.filter(_.level == DiagnosticLevel.Warning)

final case class CargoError(
    message: String,
    exitCode: Int,
    stdout: String,
    stderr: String,
    command: Seq[String] = Nil,
    cwd: Option[os.Path] = None
) extends RuntimeException(
      s"$message (exit=$exitCode)" +
        (if command.nonEmpty then s" [${command.mkString(" ")}]" else "") +
        cwd.fold("")(p => s" @$p")
    ):
  def detail: String =
    s"""$message
       |exit=$exitCode
       |command=${command.mkString(" ")}
       |cwd=${cwd.fold("")(_.toString)}
       |--- stdout ---
       |$stdout
       |--- stderr ---
       |$stderr""".stripMargin

// ─────────────────────────────────────────────────────────────────────────────
// Cargo metadata models
// ─────────────────────────────────────────────────────────────────────────────

final case class DependencyInfo(
    name: String,
    req: String,
    kind: String,                // "normal" | "dev" | "build"
    optional: Boolean,
    features: Seq[String],
    defaultFeatures: Boolean,
    target: Option[String],      // e.g. "cfg(unix)"
    source: Option[String]       // "path+file://...", "registry+...", etc.
)

final case class TestEvent(
    name: String,
    status: String,              // "ok" | "failed" | "ignored" | "timeout"
    stdout: String,
    timeMs: Option[Long],
    suite: Option[String]        // test target / binary the event came from
)

// ─────────────────────────────────────────────────────────────────────────────
// Package configuration
// ─────────────────────────────────────────────────────────────────────────────

final case class PackageSettings(
    edition: Option[String] = None,
    version: Option[String] = None,
    description: Option[String] = None,
    license: Option[String] = None,
    repository: Option[String] = None,
    authors: Option[Seq[String]] = None
)

final case class PackageConfig(
    settings: PackageSettings = PackageSettings(),
    deps: Seq[Dep] | Dep = Nil,
    devDeps: Seq[Dep] | Dep = Nil,
    buildDeps: Seq[Dep] | Dep = Nil
)

// ─────────────────────────────────────────────────────────────────────────────
// Dependencies
// ─────────────────────────────────────────────────────────────────────────────

sealed trait Dep:
  def name: String
  def features: Seq[String]
  def optional: Boolean
  def defaultFeatures: Boolean

  def display: String = this match
    case c: Dep.Crate => s"${c.name} ${Render.green(s"v${c.version}")}"
    case l: Dep.Local => s"${l.name} (${l.path})"
    case g: Dep.Git   =>
      val ref = g.branch.map(b => s" (branch=$b)")
        .orElse(g.rev.map(r => s" (rev=$r)"))
        .orElse(g.tag.map(t => s" (tag=$t)"))
        .getOrElse("")
      s"${g.name}$ref"

  /** The `cargo add` arg list, minus the kind flag. */
  def addArgs: Seq[String] = this match
    case c: Dep.Crate =>
      Seq("cargo", "add", "--quiet", s"${c.name}@${c.version}") ++
        Dep.featureFlags(features, optional, defaultFeatures)
    case l: Dep.Local =>
      Seq("cargo", "add", "--quiet", "--path", l.path.toString, l.name) ++
        Dep.featureFlags(features, optional, defaultFeatures)
    case g: Dep.Git =>
      Seq("cargo", "add", "--quiet", "--git", g.url) ++
        g.branch.map(b => Seq("--branch", b)).getOrElse(Nil) ++
        g.rev.map(r => Seq("--rev", r)).getOrElse(Nil) ++
        g.tag.map(t => Seq("--tag", t)).getOrElse(Nil) ++
        Seq(g.name) ++
        Dep.featureFlags(features, optional, defaultFeatures)

object Dep:

  def featureFlags(fs: Seq[String], opt: Boolean, df: Boolean): Seq[String] =
    (if fs.nonEmpty then Seq("--features", fs.mkString(",")) else Nil) ++
      (if opt then Seq("--optional") else Nil) ++
      (if !df then Seq("--no-default-features") else Nil)

  final case class Crate(
      name: String,
      version: String,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true
  ) extends Dep

  final case class Local(
      name: String,
      path: os.Path,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true
  ) extends Dep

  final case class Git(
      name: String,
      url: String,
      branch: Option[String] = None,
      rev: Option[String] = None,
      tag: Option[String] = None,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true
  ) extends Dep

  // ── smart constructors ────────────────────────────────────────────────────

  def crate(
      name: String,
      version: String,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true
  ): Crate =
    Crate(name, version, features, optional, defaultFeatures)

  def local(
      name: String,
      path: os.Path,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true
  ): Local =
    Local(name, path, features, optional, defaultFeatures)

  def git(
      name: String,
      url: String,
      branch: Option[String] = None,
      rev: Option[String] = None,
      tag: Option[String] = None,
      features: Seq[String] = Nil,
      optional: Boolean = false
  ): Git =
    Git(name, url, branch, rev, tag, features, optional)

// ─────────────────────────────────────────────────────────────────────────────
// Project kinds & construction
// ─────────────────────────────────────────────────────────────────────────────

enum ProjectKind:
  case Library, Binary, Workspace

object RustProject:

  /** Create a new crate at `pwd/name`, returning a handle to it.
    * Writes `name/Cargo.toml`, `name/src/lib.rs` or `name/src/main.rs`.
    * Errors if `name` exists and is non-empty but not a Cargo project. */
  def apply(root: os.Path, kind: ProjectKind = ProjectKind.Binary): RustProject =
    new RustProject(root, kind)

  def new_(name: String, kind: ProjectKind): RustProjectApi =
    create(os.pwd / name, name, kind)

  /** Create a new crate at `parent/name`. */
  def new_(name: String, kind: ProjectKind, parent: os.Path): RustProjectApi =
    create(parent / name, name, kind)

  /** `cargo init --lib|--bin` in an existing dir (no new subdir). */
  /** `cargo init --lib|--bin` in an existing dir (no new subdir).
  *
  * For [[ProjectKind.Workspace]], `cargo init` has no `--workspace` flag, so
  * this writes a minimal `[workspace]` manifest at `dir/Cargo.toml` directly
  * and does not run Cargo. Existing members are preserved if a workspace
  * manifest already exists. */
  def init(kind: ProjectKind = ProjectKind.Binary, dir: os.Path = os.pwd / "rust"): RustProjectApi =
    if !os.exists(dir) then
      os.makeDir(dir)
    kind match
      case ProjectKind.Workspace =>
        initWorkspace(dir)
        RustProjectApi(RustProject(dir, kind))

      case ProjectKind.Library | ProjectKind.Binary =>
        if os.exists(dir / "Cargo.toml") then RustProjectApi(RustProject(dir, kind))
        else
          val flag = kind match
            case ProjectKind.Library => "--lib"
            case ProjectKind.Binary  => "--bin"
            case ProjectKind.Workspace => throw new UnsupportedOperationException()
          runChecked(Seq("cargo", "init", flag, "--vcs", "none"), cwd = dir)
          RustProjectApi(RustProject(dir, kind))

  /** Create a `[workspace]` manifest at `dir/Cargo.toml` if absent.
    * Idempotent: an existing workspace manifest is left untouched. */
  private def initWorkspace(dir: os.Path): Unit =
    val manifest = dir / "Cargo.toml"
    if !os.exists(manifest) then
      os.makeDir.all(dir)
      os.write(manifest, """[workspace]
                          |resolver = "2"
                          |members = []
                          |""".stripMargin)

  /** `cargo new --lib|--bin name` in `parent`. Idempotent: returns the
  * existing crate if `parent/name/Cargo.toml` is present.
  *
  * For [[ProjectKind.Workspace]], `cargo new` has no workspace mode, so
  * this writes a minimal `[workspace]` manifest at `dest/Cargo.toml`
  * directly instead of invoking Cargo. */
  private def create(dest: os.Path, name: String, kind: ProjectKind): RustProjectApi =
    if os.exists(dest / "Cargo.toml") then
      RustProjectApi(RustProject(dest, kind))
    else if os.exists(dest) && os.list(dest).nonEmpty then
      throw CargoError(
        message  = s"$dest exists and is not a cargo project",
        exitCode = 101,
        stdout   = "",
        stderr   = "",
        cwd      = Some(dest)
      )
    else 
      val flag = kind match
        case ProjectKind.Library   => Some("--lib")
        case ProjectKind.Binary    => Some("--bin")
        case ProjectKind.Workspace => None
      flag match
        case Some(f) =>
          runChecked(Seq("cargo", "new", f, name, "--vcs", "none"), cwd = dest / os.up)
          RustProjectApi(RustProject(dest, kind))
        case None =>
          initWorkspace(dest)
          RustProjectApi(RustProject(dest, kind))

  private def runChecked(args: Seq[String], cwd: os.Path): Unit =
    val r = os.proc(args).call(cwd = cwd, stdout = os.Pipe, stderr = os.Pipe, check = false)
    if r.exitCode != 0 then
      throw CargoError(
        message = s"`${args.mkString(" ")}` failed",
        exitCode = r.exitCode,
        stdout = r.out.text(),
        stderr = r.err.text(),
        command = args,
        cwd = Some(cwd)
      )
