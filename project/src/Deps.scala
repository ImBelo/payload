// project/src/Deps.scala
package rustapi

/**
 * Dependency mutation. The only place that runs `cargo add` / `cargo remove`.
 *
 * Constructor takes `projectName` because the "Adding … for <name>" log line
 * needs the crate name, and this class deliberately has no `RustProject`
 * reference (only path-level state).
 *
 * Invariants preserved from the old facade:
 *  - `addWith` checks `dependencyPresent` first and is a no-op if present.
 *  - The `Adding` log line is emitted only on write (inside the present-check).
 *  - Every mutation invalidates the metadata cache.
 */
final class Deps(
    val proc: Proc,
    val metadata: Metadata,
    val manifest: Manifest,
    val root: os.Path,
    val projectName: String,
):

  // ── presence check ──────────────────────────────────────────────────

  def dependencyPresent(d: Dep, kindFlag: Option[String]): Boolean =
    import toml.Toml
    val section = kindFlag match
      case Some("--dev")   => "dev-dependencies"
      case Some("--build") => "build-dependencies"
      case _               => "dependencies"
    if !os.exists(manifest.manifestPath) then false
    else
      try Toml.keysIn(manifest.readManifest(), section).contains(d.name)
      catch case _: Throwable => false

  // ── addWith (the one write path for Dep) ────────────────────────────

  private def addWith(d: Dep, kindFlag: Option[String], kindLabel: String): Unit =
    if !dependencyPresent(d, kindFlag) then
      val args = d.addArgs ++ kindFlag.toList
      val r = proc.runChecked(args, cwd = root, env = Map.empty)
      if r.exitCode != 0 then
        throw new RuntimeException(s"cargo add failed for ${d.name} (exit ${r.exitCode})")
      proc.ctx.log.info(
        Render.verb("Adding", s"${d.display} to $kindLabel for $projectName")
      )
      proc.ctx.log.trace(s"  → wrote ${manifest.manifestPath}")
      metadata.invalidate()

  def addDependency(d: Dep): Unit      = addWith(d, None, "dependencies")
  def addDevDependency(d: Dep): Unit   = addWith(d, Some("--dev"), "dev-dependencies")
  def addBuildDependency(d: Dep): Unit = addWith(d, Some("--build"), "build-dependencies")

  // ── spec / name+version based adds ──────────────────────────────────

  def addDependency(spec: String): Unit =
    proc.ctx.log.info(s"addDependency $spec")
    proc.runChecked(Seq("cargo", "add", spec))
    proc.ctx.log.info(s"  → wrote ${manifest.manifestPath}")
    metadata.invalidate()

  def addDevDependency(spec: String): Unit =
    proc.runChecked(Seq("cargo", "add", "--dev", spec))
    metadata.invalidate()

  def addBuildDependency(spec: String): Unit =
    proc.runChecked(Seq("cargo", "add", "--build", spec))
    metadata.invalidate()

  def addDependency(
      name: String,
      version: String,
      features: Seq[String] = Nil,
      optional: Boolean = false,
      defaultFeatures: Boolean = true,
      path: Option[os.Path] = None,
      git: Option[String] = None,
      branch: Option[String] = None,
      rev: Option[String] = None,
      tag: Option[String] = None,
  ): Unit =
    val spec = if path.isDefined || git.isDefined then name else s"$name@$version"
    val args = Seq("cargo", "add", spec) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil) ++
      (if optional then Seq("--optional") else Nil) ++
      (if !defaultFeatures then Seq("--no-default-features") else Nil) ++
      path.map(p => Seq("--path", p.toString)).getOrElse(Nil) ++
      git.map(g => Seq("--git", g)).getOrElse(Nil) ++
      branch.map(b => Seq("--branch", b)).getOrElse(Nil) ++
      rev.map(r => Seq("--rev", r)).getOrElse(Nil) ++
      tag.map(t => Seq("--tag", t)).getOrElse(Nil)
    proc.ctx.log.info(
      s"addDependency $spec" +
        (if features.nonEmpty then s" features=${features.mkString(",")}" else "") +
        (if optional then " optional" else "")
    )
    proc.runChecked(args)
    proc.ctx.log.debug(s"  → wrote ${manifest.manifestPath}")
    metadata.invalidate()

  def addDevDependency(name: String, version: String, features: Seq[String] = Nil): Unit =
    proc.ctx.log.info(s"addDevDependency $name@$version")
    val args = Seq("cargo", "add", "--dev", s"$name@$version") ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil)
    proc.runChecked(args)
    metadata.invalidate()

  def addBuildDependency(name: String, version: String, features: Seq[String] = Nil): Unit =
    proc.ctx.log.info(s"addBuildDependency $name@$version")
    val args = Seq("cargo", "add", "--build", s"$name@$version") ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil)
    proc.runChecked(args)
    metadata.invalidate()

  /** Target-scoped dependency, e.g. target = "cfg(unix)". */
  def addTargetDependency(
      target: String, name: String, version: String, kind: String = "normal",
  ): Unit =
    proc.ctx.log.info(s"addTargetDependency $name@$version target=$target kind=$kind")
    val kindFlag = kind match
      case "dev"   => Seq("--dev")
      case "build" => Seq("--build")
      case _       => Nil
    proc.runChecked(Seq("cargo", "add", s"$name@$version", "--target", target) ++ kindFlag)
    metadata.invalidate()

  // ── removals (idempotent) ───────────────────────────────────────────

  def removeDependency(name: String): Unit =
    if metadata.hasDep(name, "normal") then
      proc.ctx.log.info(s"removeDependency $name")
      proc.runChecked(Seq("cargo", "remove", name))
      metadata.invalidate()
    else
      proc.ctx.log.info(s"removeDependency $name: not present (no-op)")

  def removeDevDependency(name: String): Unit =
    if metadata.hasDep(name, "dev") then
      proc.runChecked(Seq("cargo", "remove", "--dev", name))
      metadata.invalidate()

  def removeBuildDependency(name: String): Unit =
    if metadata.hasDep(name, "build") then
      proc.runChecked(Seq("cargo", "remove", "--build", name))
      metadata.invalidate()

  // ── misc mutation ──────────────────────────────────────────────────

  def update(): Unit =
    proc.runChecked(Seq("cargo", "update"))
    metadata.invalidate()

  // ── internal helper kept for parity (not currently reachable) ───────
  private def withKind(d: Dep, kindFlag: String): Seq[String] =
    d match
      case Dep.Crate(n, v, fs, opt, df) =>
        Seq("cargo", "add", kindFlag, s"$n@$v") ++
          (if fs.nonEmpty then Seq("--features", fs.mkString(",")) else Nil) ++
          (if opt then Seq("--optional") else Nil) ++
          (if !df then Seq("--no-default-features") else Nil)
      case Dep.Local(n, p, fs, opt, df) =>
        Seq("cargo", "add", kindFlag, "--path", p.toString, n) ++
          (if fs.nonEmpty then Seq("--features", fs.mkString(",")) else Nil) ++
          (if opt then Seq("--optional") else Nil) ++
          (if !df then Seq("--no-default-features") else Nil)
      case Dep.Git(n, u, br, rv, tg, fs, opt, df) =>
        Seq("cargo", "add", kindFlag, "--git", u) ++
          br.map(b => Seq("--branch", b)).getOrElse(Nil) ++
          rv.map(r => Seq("--rev", r)).getOrElse(Nil) ++
          tg.map(t => Seq("--tag", t)).getOrElse(Nil) ++
          Seq(n) ++
          (if fs.nonEmpty then Seq("--features", fs.mkString(",")) else Nil) ++
          (if opt then Seq("--optional") else Nil) ++
          (if !df then Seq("--no-default-features") else Nil)
