// project/src/Run.scala
package rustapi

/**
 * cargo run / direct binary execution.
 *
 * TTY policy:
 *   - run / runExample / runArtifact : inherit stdin/stdout/stderr
 *     (interactive programs need the terminal; captured output is not the
 *     point of these).
 *   - runBinary / spawnRun / spawnBinary : capture (caller reads pipes).
 *
 * `runArtifact` resolves its binary via `metadata.targetDirFromMetadata()`
 * and emits a "try release = …" hint when the file is missing from the
 * expected profile directory but present in the other one.
 */
final class Run(
    val proc: Proc,
    val metadata: Metadata,
    val project: RustProject,
):

  // ── run (interactive) ──────────────────────────────────────────────

  /** `cargo run` — builds then runs, inheriting stdio. */
  def run(
      args: Seq[String] = Nil,
      release: Boolean = false,
      features: Seq[String] = Nil,
      allFeatures: Boolean = false,
      noDefaultFeatures: Boolean = false,
      bin: Option[String] = None,
      packageName: Option[String] = None,
      env: Map[String, String] = Map.empty,
  ): CommandOutput =
    val cargoArgs = Seq("cargo", "run") ++
      (if release then Seq("--release") else Nil) ++
      bin.map(b => Seq("--bin", b)).getOrElse(Nil) ++
      packageName.map(p => Seq("--package", p)).getOrElse(Nil) ++
      (if allFeatures then Seq("--all-features") else Nil) ++
      (if noDefaultFeatures then Seq("--no-default-features") else Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil) ++
      (if args.nonEmpty then Seq("--") ++ args else Nil)

    val r = proc.execInteractive(cargoArgs, cwd = proc.ctx.cwd, env = env)
    // stdout/stderr went to the terminal — report success/exitCode only.
    CommandOutput(r.exitCode == 0, r.exitCode, "", "")

  /** `cargo run --example NAME -- args…`, inheriting stdio. */
  def runExample(
      name: String,
      args: Seq[String] = Nil,
      release: Boolean = false,
  ): CommandOutput =
    val cargoArgs = Seq("cargo", "run", "--example", name) ++
      (if release then Seq("--release") else Nil) ++
      (if args.nonEmpty then Seq("--") ++ args else Nil)
    val r = proc.execInteractive(cargoArgs, cwd = proc.ctx.cwd)
    CommandOutput(r.exitCode == 0, r.exitCode, "", "")

  // ── run binary / artifact ─────────────────────────────────────────

  /** Run an already-built binary directly (no cargo). Path is relative to
    * `metadata.targetDirFromMetadata()` unless absolute. Captured stdio. */
  def runBinary(
      path: os.Path,
      args: Seq[String] = Nil,
      env: Map[String, String] = Map.empty,
      cwdOverride: Option[os.Path] = None,
  ): CommandOutput =
    val full = if path.toNIO.isAbsolute then path
               else metadata.targetDirFromMetadata() / path.toString
    val r = proc.exec(
      full.toString +: args,
      cwd = cwdOverride.getOrElse(proc.ctx.cwd),
      env = env,
    )
    CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  /** Run the conventional debug/release binary for `name`. Resolves via
    * `metadata.targetDirFromMetadata()`. Inherits stdio. */
  def runArtifact(
      name: String,
      args: Seq[String] = Nil,
      release: Boolean = false,
      env: Map[String, String] = Map.empty,
  ): CommandOutput =
    val targetDir = metadata.targetDirFromMetadata()
    val dir = if release then targetDir / "release" else targetDir / "debug"
    val bin = dir / name
    if !os.exists(bin) then
      val other =
        (if release then targetDir / "debug" else targetDir / "release") / name
      val hint =
        if os.exists(other) then s"; found $other (try release = ${!release})"
        else "; build first?"
      CommandOutput(false, 127, "", s"binary not found: $bin$hint")
    else
      val r = proc.execInteractive(bin.toString +: args, env = env)
      CommandOutput(r.exitCode == 0, r.exitCode, "", "")

  // ── spawns ────────────────────────────────────────────────────────

  /** Spawn `cargo run` without waiting; caller reads pipes. */
  def spawnRun(
      args: Seq[String] = Nil,
      release: Boolean = false,
      features: Seq[String] = Nil,
      bin: Option[String] = None,
      env: Map[String, String] = Map.empty,
  ): os.SubProcess =
    val cargoArgs = Seq("cargo", "run") ++
      (if release then Seq("--release") else Nil) ++
      bin.map(b => Seq("--bin", b)).getOrElse(Nil) ++
      (if features.nonEmpty then Seq("--features", features.mkString(",")) else Nil) ++
      (if args.nonEmpty then Seq("--") ++ args else Nil)
    proc.ctx.log.info(s"spawnRun: release=$release bin=$bin")
    println("THIS IS ENV INSIDE SPAWN RUN: " + env)
    val p = proc.spawn(cargoArgs, cwd = proc.ctx.cwd, env = env)
    proc.ctx.log.info(s"  → wrote ${project.manifest}")
    p

  /** Spawn an already-built binary directly; caller reads pipes. */
  def spawnBinary(
      path: os.Path,
      args: Seq[String] = Nil,
      env: Map[String, String] = Map.empty,
  ): os.SubProcess =
    val full = if path.toNIO.isAbsolute then path
               else metadata.targetDirFromMetadata() / path.toString
    proc.spawn(full.toString +: args, cwd = proc.ctx.cwd, env = env)
