// project/src/Build.scala
package rustapi

import Parser.*

/**
 * build / check / clippy / clean / fix / checkManifest / spawn* .
 *
 * Holds only Proc, Metadata, root — no project identity, no manifest, no deps.
 * The streaming `build` loop is preserved verbatim: compile-line-by-compile-line
 * Render.verb("Compiling", …) on fresh non-build-script artifacts, diagnostics
 * printed to System.err as they arrive, and Render.verb("Finished", …) on exit 0.
 */
final class Build(
    val proc: Proc,
    val metadata: Metadata,
    val root: os.Path,
):

  // ── build (streaming) ──────────────────────────────────────────────

  def build(
      release: Boolean = false,
      target: Option[String] = None,
      features: Seq[String] = Nil,
      allFeatures: Boolean = false,
      locked: Boolean = false,
      offline: Boolean = false,
      verbose: Boolean = false,
  ): BuildResult =
    val log = proc.ctx.log
    val cwd = proc.ctx.cwd

    val args = Seq("cargo", "build", "--message-format=json-diagnostic-rendered-ansi") ++
      (if release then Seq("--release") else Nil) ++
      target.map(t => Seq("--target", t)).getOrElse(Nil) ++
      (if allFeatures then Seq("--all-features") else Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil) ++
      (if locked then Seq("--locked") else Nil) ++
      (if offline then Seq("--offline") else Nil)

    if verbose then
      log.debug(s"build: release=$release target=$target features=$features " +
                s"allFeatures=$allFeatures locked=$locked offline=$offline")

    val started = System.nanoTime()
    val child = proc.spawn(args, cwd = cwd, env = proc.ctx.env0)

    // Drain stderr on a thread so cargo can't block on a full pipe.
    val errBuf = new StringBuilder
    val errThread = new Thread(() => {
      val r = new java.io.BufferedReader(
        new java.io.InputStreamReader(child.stderr, java.nio.charset.StandardCharsets.UTF_8))
      try
        var l: String = null
        while { l = r.readLine(); l != null } do
          errBuf.synchronized(errBuf.append(l).append('\n'))
      finally r.close()
    })
    errThread.start()

    // Stream stdout: emit Compiling/Diagnostic as each JSON record arrives.
    val all   = scala.collection.mutable.ListBuffer.empty[Artifact]
    val outSb = new StringBuilder
    val reader = new java.io.BufferedReader(
      new java.io.InputStreamReader(child.stdout, java.nio.charset.StandardCharsets.UTF_8))
    try
      var line: String = null
      while { line = reader.readLine(); line != null } do
        outSb.append(line).append('\n')
        if line.contains("\"reason\":\"compiler-artifact\"") then
          parseArtifacts(line).foreach { a =>
            all += a
            if !a.fresh && !a.isBuildScript then
              val display = a.displaySource match
                case Some(path) => s"${a.name} v${a.version} ($path)"
                case None       => s"${a.name} v${a.version}"
              log.info(Render.verb("Compiling", display))
          }
        else if line.contains("\"reason\":\"compiler-message\"") then
          parseDiagnostics(line).foreach(d => System.err.print(d.rendered))
    finally reader.close()

    errThread.join()
    child.waitFor()
    val exitCode = child.exitCode()
    val out      = outSb.toString
    val err      = errBuf.synchronized(errBuf.toString)

    val diags   = parseDiagnostics(out)
    val members = metadata.workspaceMemberIds()
    val primary = all.filter(a => members.contains(a.packageId) && !a.isBuildScript).toList

    if exitCode == 0 then
      val elapsed = (System.nanoTime() - started) / 1e9
      val profile = if release then "release" else "dev"
      val flags   = if release then "[optimized]" else "[unoptimized + debuginfo]"
      log.info(Render.verb("Finished", s"$profile $flags target(s) in ${f"$elapsed%.2f"}s"))

    BuildResult(
      success      = exitCode == 0,
      exitCode     = exitCode,
      artifacts    = primary,
      diagnostics  = diags,
      rawStdout    = out,
      rawStderr    = err,
      allArtifacts = all.toList,
    )

  /** Same as `build` but does not filter artifacts to workspace members. */
  def buildFull(
      release: Boolean = false,
      target: Option[String] = None,
      features: Seq[String] = Nil,
      allFeatures: Boolean = false,
      locked: Boolean = false,
      offline: Boolean = false,
  ): BuildResult =
    val r = build(
      release = release, target = target, features = features,
      allFeatures = allFeatures, locked = locked, offline = offline,
    )
    r.copy(artifacts = r.allArtifacts)

  // ── check / clippy / fix ───────────────────────────────────────────

  def check(
      allTargets: Boolean = false,
      allFeatures: Boolean = false,
      features: Seq[String] = Nil,
  ): CheckResult =
    val log = proc.ctx.log
    val args = Seq("cargo", "check", "--message-format=json") ++
      (if allTargets then Seq("--all-targets") else Nil) ++
      (if allFeatures then Seq("--all-features") else Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil)
    log.info(s"check: allTargets=$allTargets allFeatures=$allFeatures features=${features.mkString(",")}")
    val r = proc.exec(args)
    val diags  = parseBoth(r)
    val stderr = r.err.text()
    log.info(s"check: exit=${r.exitCode} diagnostics=${diags.size}")
    CheckResult(r.exitCode == 0, r.exitCode, diags, stderr)

  def clippy(
      allTargets: Boolean = false,
      denyWarnings: Boolean = false,
      fix: Boolean = false,
  ): CheckResult =
    val log = proc.ctx.log
    val base = Seq("cargo", "clippy", "--message-format=json") ++
      (if allTargets then Seq("--all-targets") else Nil) ++
      (if fix then Seq("--fix", "--allow-dirty") else Nil)
    log.debug(s"clippy: allTargets=$allTargets denyWarnings=$denyWarnings fix=$fix")
    val r = proc.exec(base ++ (if denyWarnings then Seq("--", "-D", "warnings") else Nil))
    val diags = parseDiagnostics(r.out.text())
    log.debug(s"clippy: exit=${r.exitCode} diagnostics=${diags.size}")
    CheckResult(r.exitCode == 0, r.exitCode, diags, r.err.text())

  def clippyWorkspace(
      allTargets: Boolean = false,
      denyWarnings: Boolean = false,
  ): CheckResult =
    val args = Seq("cargo", "clippy", "--workspace",
                   "--message-format=json") ++
      (if allTargets then Seq("--all-targets") else Nil) ++
      (if denyWarnings then Seq("--", "-D", "warnings") else Nil)
    val r = proc.exec(args)
    CheckResult(r.exitCode == 0, r.exitCode, parseDiagnostics(r.out.text()), r.err.text())

  def fix(allowDirty: Boolean = false): CommandOutput =
    proc.ctx.log.warn(s"fix: applying suggestions (allowDirty=$allowDirty)")
    proc.out(Seq("cargo", "fix") ++ (if allowDirty then Seq("--allow-dirty") else Nil))

  // ── clean ──────────────────────────────────────────────────────────

  def clean(): CommandOutput =
    proc.ctx.log.debug(s"clean: $root")
    proc.runRaw(Seq("cargo", "clean"), cwd = root)

  def clean(
      packageName: Option[String] = None,
      release: Boolean = false,
      profile: Option[String] = None,
      target: Option[String] = None,
  ): CommandOutput =
    val args = Seq("cargo", "clean") ++
      packageName.map(p => Seq("--package", p)).getOrElse(Nil) ++
      (if release then Seq("--release") else Nil) ++
      profile.map(p => Seq("--profile", p)).getOrElse(Nil) ++
      target.map(t => Seq("--target", t)).getOrElse(Nil)
    proc.ctx.log.debug(s"clean: ${args.mkString(" ")} @ $root")
    proc.runRaw(args, cwd = root)

  def cleanPackage(name: String): CommandOutput =
    proc.runRaw(Seq("cargo", "clean", "--package", name), cwd = root)

  // ── manifest sanity ────────────────────────────────────────────────

  def checkManifest(): CheckResult =
    val log = proc.ctx.log
    log.info("checkManifest")
    val r = proc.exec(Seq("cargo", "metadata", "--format-version", "1", "--no-deps"))
    if r.exitCode == 0 then
      log.info("checkManifest: ok")
      CheckResult(true, 0, Nil, "")
    else
      log.error(s"checkManifest: failed (exit ${r.exitCode})")
      val msg = r.err.text().trim
      val diag = Diagnostic(
        DiagnosticLevel.Error,
        if msg.nonEmpty then msg else "manifest check failed",
        None, Nil, None,
      )
      CheckResult(false, r.exitCode, List(diag), msg)

  // ── spawns ─────────────────────────────────────────────────────────

  def spawnBuild(release: Boolean = false, features: Seq[String] = Nil): os.SubProcess =
    val args = Seq("cargo", "build", "--message-format=json") ++
      (if release then Seq("--release") else Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil)
    proc.spawn(args, cwd = proc.ctx.cwd)

  def spawnCheck(
      allTargets: Boolean = false,
      allFeatures: Boolean = false,
      features: Seq[String] = Nil,
  ): os.SubProcess =
    val args = Seq("cargo", "check", "--message-format=json") ++
      (if allTargets then Seq("--all-targets") else Nil) ++
      (if allFeatures then Seq("--all-features") else Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil)
    proc.spawn(args, cwd = proc.ctx.cwd)

  def spawnClippy(allTargets: Boolean = false, denyWarnings: Boolean = false): os.SubProcess =
    val args = Seq("cargo", "clippy", "--message-format=json") ++
      (if allTargets then Seq("--all-targets") else Nil) ++
      (if denyWarnings then Seq("--", "-D", "warnings") else Nil)
    proc.spawn(args, cwd = proc.ctx.cwd)
