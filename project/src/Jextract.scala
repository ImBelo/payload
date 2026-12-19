// src/main/scala/rustapi/Jextract.scala
package rustapi

import scala.util.Try
import scala.math.Ordering.Implicits.infixOrderingOps

/** Sub-API wrapping the JDK's `jextract` tool.
  *
  * Turns a safer-ffi-generated C header (see [[SaferFfi.headerPath]]) into
  * Java binding sources. Does NOT compile the C library or run the JVM.
  *
  * Discovery order: explicit path -> JEXT_HOME -> JAVA_HOME -> PATH (from
  * `proc.ctx.env0`, not the JVM env) -> common layouts under HOME and /opt.
  * Each candidate is validated by running `--version` and checking the
  * parsed (major, minor) >= (22, 0).
  */
final class Jextract private (
    proc: Proc,
    root: os.Path,
    explicitExe: Option[os.Path] = None,
    minVersion: (Int, Int) = (22, 0),
):
  private val log = proc.ctx.log
  private var cached: Option[os.Path] = explicitExe

  // ── path helpers ───────────────────────────────────────────────────

  /** Resolve an env value to an os.Path without crashing on relative or
    * garbage values. Relative values resolve against `root`. */
  private def envPath(name: String): Option[os.Path] =
    proc.ctx.env0.get(name).map(_.trim).filter(_.nonEmpty).flatMap { s =>
      Try(os.Path(s, root)).toOption
    }

  /** Split a PATH-style env value into candidate directories. */
  private def pathDirs(envValue: Option[String]): Seq[os.Path] =
    envValue.toSeq
      .flatMap(_.split(java.io.File.pathSeparator))
      .map(_.trim).filter(_.nonEmpty)
      .flatMap(s => Try(os.Path(s, root)).toOption)

  /** Is `p` an executable file (or symlink to one)? Never throws. */
  private def isExecutableFile(p: os.Path): Boolean =
    try
      os.exists(p) && !os.isDir(p) && java.nio.file.Files.isExecutable(p.toNIO)
    catch case _: Throwable => false


  // ── version parsing ────────────────────────────────────────────────

  /** Parse "(major, minor)" from `jextract --version` output. Accepts
    * "jextract 22", "jextract 22.0", "jextract 22.0.1", "jextract 22+35-2369".
    * Anchors to the `jextract` line so `JDK version` / `LibClang version`
    * lines are ignored. */
  private def parseVersion(text: String): Option[(Int, Int)] =
    val clean = text.replaceAll("\u001B\\[[;\\d]*m", "")
    clean.linesIterator
      .map(_.trim)
      .filter(_.nonEmpty)
      .collectFirst {
        case line if line.toLowerCase.startsWith("jextract") =>
          """(?i)jextract\s+(\d+)(?:\.(\d+))?""".r
            .findFirstMatchIn(line)
            .map { m =>
              val major = m.group(1).toInt
              val minor = Option(m.group(2)).flatMap(_.toIntOption).getOrElse(0)
              (major, minor)
            }
      }
      .flatten

  private def versionAtLeast(v: (Int, Int)): Boolean =
    v._1 > minVersion._1 || (v._1 == minVersion._1 && v._2 >= minVersion._2)

  // ── validation ─────────────────────────────────────────────────────

  private def safePath(raw: String): Option[os.Path] =
    val trimmed = raw.trim
    if trimmed.isEmpty then None
    else Try(os.Path(trimmed)).toOption

  private def safeList(dir: os.Path): Seq[os.Path] =
    if os.exists(dir) && os.isDir(dir) then
      Try(os.list(dir)).getOrElse(Seq.empty)
    else Seq.empty

  private def probeCandidates(): Seq[os.Path] =
    val env = proc.ctx.env0
    val home = env.get("HOME").flatMap(safePath)

    def expandHomeOrBin(p: os.Path): Seq[os.Path] =
      if p.last == "jextract" then Seq(p)
      else if p.last == "bin" then Seq(p / "jextract")
      else Seq(p / "bin" / "jextract", p / "jextract")

    val fromExplicit: Seq[os.Path] = explicitExe.toSeq
    val fromEnv: Seq[os.Path] =
      Seq(
        env.get("JEXT_HOME").flatMap(safePath).toSeq.flatMap(expandHomeOrBin),
        env.get("JAVA_HOME").flatMap(safePath).toSeq.flatMap(expandHomeOrBin),
      ).flatten

    val fromPathEnv: Seq[os.Path] =
      env.get("PATH").toSeq.flatMap(_.split(java.io.File.pathSeparatorChar)).flatMap(safePath).map(_ / "jextract")

    val fromWhich: Seq[os.Path] =
      val r = Try(os.proc("which", "jextract").call(check = false)).toOption
      r.filter(_.exitCode == 0)
        .flatMap(res => safePath(res.out.text()))
        .toSeq

    val jdkDirs: Seq[os.Path] = home.toSeq.flatMap { h =>
      val sdkmanJdks = safeList(h / ".sdkman" / "candidates" / "java")
      val jextractDirs = safeList(h).filter(_.last.startsWith("jextract-"))
      val nestedJextract = jextractDirs.flatMap(d => safeList(d).filter(_.last.startsWith("jextract-")))
      sdkmanJdks ++ jextractDirs ++ nestedJextract
    }
    val fromGlobs: Seq[os.Path] = jdkDirs.map(_ / "bin" / "jextract")

    (fromExplicit ++ fromEnv ++ fromPathEnv ++ fromWhich ++ fromGlobs).distinct
  /** Run `p --version`, parse, check >= minVersion. Never throws. */
  private def validateExe(p: os.Path): Boolean =
    log.info(s"validateExe: $p exists=${os.exists(p)} isFile=${os.isFile(p)}")
    if !os.exists(p) || !os.isFile(p) then false
    else
      val cwd = if os.exists(root) then root else os.pwd
      val r = Try(proc.exec(Seq(p.toString, "--version"), cwd = root, check = false)).toOption match
        case Some(res) => res
        case None      => 
          log.info(s"validateExe: $p exec failed (cwd=$cwd exists=${os.exists(cwd)})")
          return false
      log.info(s"validateExe: $p exit=${r.exitCode} out=[${r.out.text().take(80)}] err=[${r.err.text().take(80)}]")
      val combined = r.out.text() + "\n" + r.err.text()
      if r.exitCode != 0 then
        log.info(s"validateExe: $p exit != 0")
        false
      else
        val pv = parseVersion(combined)
        log.info(s"validateExe: $p parsed=$pv minVersion=$minVersion")
        println(s"pv: ${pv}")
        pv match
          case Some(v) => val ok = v >= minVersion; log.info(s"validateExe: $p ok=$ok"); ok
          case None => val ok = combined.toLowerCase.contains("jextract"); log.info(s"validateExe: $p fallback=$ok"); ok
  /** Validate `p`, throwing a descriptive CargoError if invalid. */
  private def requireValid(p: os.Path): Unit =
    if !os.exists(p) then
      throw CargoError(s"jextract: does not exist: $p", 127, "", "", cwd = Some(root))
    if os.isDir(p) then
      throw CargoError(
        s"jextract: $p is a directory, not an executable. Did you mean ${p / "bin" / "jextract"}?",
        127, "", "", cwd = Some(root)
      )
    if !isExecutableFile(p) then
      throw CargoError(s"jextract: not executable: $p", 126, "", "", cwd = Some(root))
    val r =
      try os.proc(p.toString, "--version").call(check = false, cwd = root)
      catch
        case e: Throwable =>
          throw CargoError(
            s"jextract: could not execute $p: ${e.getMessage}",
            127, "", "", cwd = Some(root)
          )
    val raw = r.out.text() + r.err.text()
    if r.exitCode != 0 then
      throw CargoError(
        s"jextract: `$p --version` failed (exit=${r.exitCode})\n$raw",
        r.exitCode, r.out.text(), r.err.text(), cwd = Some(root)
      )
    parseVersion(raw) match
      case Some(v) if versionAtLeast(v) => ()
      case Some(v) =>
        throw CargoError(
          s"jextract: version ${v._1}.${v._2} < required ${minVersion._1}.${minVersion._2} ($p)",
          1, "", "", cwd = Some(root)
        )
      case None =>
        log.warn(s"jextract: could not parse version from `--version`; proceeding ($p)")

  // ── discovery ──────────────────────────────────────────────────────

  /** Return a new Jextract bound to `p`; validates immediately. */
  def withExecutable(p: os.Path): Jextract =
    requireValid(p)
    val j = new Jextract(proc, root, Some(p), minVersion)
    j.cached = Some(p)
    j

  /** Forget the cached path so the next call re-probes. */
  def refresh(): Jextract =
    val j = new Jextract(proc, root, explicitExe, minVersion)
    j.cached = None
    j

  /** Resolve jextract, probing in priority order; cached after first hit. */
  def executable: os.Path =
    cached match
      case Some(p) if isExecutableFile(p) => p
      case _ =>
        val candidates = probeCandidates()
        candidates.find(validateExe) match
          case Some(p) =>
            cached = Some(p)
            log.debug(s"jextract: resolved to $p")
            p
          case None =>
            val tried = candidates.map(_.toString).mkString("\n  - ")
            throw CargoError(
              s"""jextract (>= ${minVersion._1}.${minVersion._2}) not found.
                 |Install JDK ${minVersion._1}+ (jextract ships in $$JAVA_HOME/bin) or the
                 |standalone build from https://jdk.java.net/jextract/,
                 |then set JEXT_HOME, put it on PATH, or pass withExecutable(...).
                 |
                 |Tried:
                 |  - $tried""".stripMargin,
              127, "", "", cwd = Some(root)
            )

  // ── run ────────────────────────────────────────────────────────────

  final case class Options(
      outputDir: os.Path,
      targetPackage: String,
      libraryName: Option[String] = None,
      headerClassName: Option[String] = None,
      includeDirs: Seq[os.Path] = Nil,
      defines: Map[String, String] = Map.empty,
      includeFunctions: Seq[String] = Nil,
      excludeFunctions: Seq[String] = Nil,
      useSystemLoadLibrary: Boolean = false,
      noSource: Boolean = false,
      extraArgs: Seq[String] = Nil,
  )

  /** Version string reported by `jextract --version`. */
  def version: String =
    val exe = executable
    val r = proc.runChecked(Seq(exe.toString, "--version"), cwd = root)
    (r.out.text() + r.err.text()).trim

  def run(header: os.Path, options: Options): os.CommandResult =
    if !os.exists(header) then
      throw CargoError(s"jextract: header not found: $header", 1, "", "", cwd = Some(root))
    os.makeDir.all(options.outputDir)
    val exe = executable
    val args = Seq(
      exe.toString,
      "--output", options.outputDir.toString,
      "--target-package", options.targetPackage,
    ) ++
      options.libraryName.map(l => Seq("--library", l)).getOrElse(Nil) ++
      options.headerClassName.map(c => Seq("--header-class-name", c)).getOrElse(Nil) ++
      options.includeDirs.flatMap(d => Seq("-I", d.toString)) ++
      options.defines.toSeq.flatMap { case (k, v) => Seq("-D", s"$k=$v") } ++
      options.includeFunctions.map(f => s"--include-function=$f") ++
      options.excludeFunctions.map(f => s"--exclude-function=$f") ++
      (if options.useSystemLoadLibrary then Seq("--use-system-load-library") else Nil) ++
      (if options.noSource then Seq("--no-source") else Nil) ++
      options.extraArgs ++
      Seq(header.toString)
    log.info(s"jextract: ${args.mkString(" ")}")
    try proc.runChecked(args, cwd = root)
    catch
      case e: CargoError =>
        log.error(s"jextract failed; args: ${args.mkString(" ")}")
        log.error(s"stdout: ${e.stdout}")
        log.error(s"stderr: ${e.stderr}")
        throw e

  /** Convenience: run jextract on a header with sensible defaults. */
  def extract(
      header: os.Path,
      outputDir: os.Path,
      targetPackage: String,
      libraryName: Option[String] = None,
      headerClassName: Option[String] = None,
      useSystemLoadLibrary: Boolean = false,
  ): os.CommandResult =
    val lib = libraryName.getOrElse(header.last.replaceAll("\\.h$", ""))
    run(
      header,
      Options(
        outputDir = outputDir,
        targetPackage = targetPackage,
        libraryName = Some(lib),
        headerClassName = headerClassName,
        includeDirs = Seq(header / os.up),
        useSystemLoadLibrary = useSystemLoadLibrary,
      ),
    )

object Jextract:
  def apply(proc: Proc, root: os.Path): Jextract =
    new Jextract(proc, root)

  def apply(proc: Proc, root: os.Path, exe: os.Path): Jextract =
    new Jextract(proc, root, Some(exe))
