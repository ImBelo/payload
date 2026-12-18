// project/src/Proc.scala
package rustapi
import java.nio.file.attribute.PosixFilePermission

/**
 * The only class that spawns subprocesses.
 *
 * Every other domain class takes a `Proc` as a constructor argument and calls
 * `exec` / `runChecked` / `out` / `runRaw` / `spawn` / `execInteractive`
 * on it. Nothing outside this file may call `os.proc(...)`.
 */
final class Proc(val ctx: Context):

  /** Run and return the raw result. Does not throw on non-zero exit. */
  def exec(
      cmd: Seq[String],
      cwd: os.Path = ctx.cwd,
      env: Map[String, String] = Map.empty,
      check: Boolean = ctx.check,
  ): os.CommandResult =
    ctx.log.trace(
      s"exec: ${cmd.mkString(" ")} (cwd=$cwd" +
        (if env.nonEmpty then s", env+${env.keys.mkString(",")}" else "") + ")"
    )
    val resolved = resolveExecutable(cmd.head) +: cmd.tail
    os.proc(resolved).call(
      cwd     = cwd,
      env     = ctx.env0 ++ env,
      check   = check,
      stdout  = os.Pipe,
      stderr  = os.Pipe,
      timeout = ctx.timeout.map(_.toMillis).getOrElse(-1),
    )


  /** Run; throw `CargoError` on non-zero exit. */
  def runChecked(
      cmd: Seq[String],
      cwd: os.Path = ctx.cwd,
      env: Map[String, String] = Map.empty,
  ): os.CommandResult =
    val r = exec(cmd, cwd = cwd, env = env, check = false)
    if r.exitCode != 0 then
      ctx.log.error(s"runChecked failed: ${cmd.mkString(" ")} (exit ${r.exitCode})")
      throw CargoError(
        s"`${cmd.mkString(" ")}` failed",
        r.exitCode, r.out.text(), r.err.text(),
        command = cmd, cwd = Some(cwd),
      )
    r

  /** Run and wrap as CommandOutput. */
  def out(cmd: Seq[String], cwd: os.Path = ctx.cwd): CommandOutput =
    val r = exec(cmd, cwd = cwd, check = false)
    CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  /** Run with debug logging and wrap as CommandOutput. */
  def runRaw(
      args: Seq[String],
      cwd: os.Path = ctx.cwd,
      env: Map[String, String] = Map.empty,
      check: Boolean = false,
  ): CommandOutput =
    ctx.log.debug(s"runRaw: ${args.mkString(" ")} @ $cwd")
    val r = exec(args, cwd = cwd, env = env, check = check)
    val o = CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())
    ctx.log.debug(
      s"  → exit=${o.exitCode}" +
        (if o.stderr.nonEmpty then s" stderr=${o.stderr.take(500)}" else "")
    )
    o

  /** Convert a CommandResult into a CommandOutput. */
  def toOutput(r: os.CommandResult): CommandOutput =
    CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  /** Same as `out` but with explicit cwd/env overrides (was `out2` in the facade). */
  def out2(
      cmd: Seq[String],
      cwdOverride: Option[os.Path] = None,
      env: Map[String, String] = Map.empty,
  ): CommandOutput =
    val r = exec(cmd, cwd = cwdOverride.getOrElse(ctx.cwd), env = env)
    CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  /** Wrap a CommandResult (was `out2Command` in the facade). */
  def out2Command(r: os.CommandResult): CommandOutput =
    CommandOutput(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  /** Non-blocking spawn with piped stdout/stderr. */
  def spawn(
        args: Seq[String],
        cwd: os.Path = ctx.cwd,
        env: Map[String, String] = Map.empty,
        stdin: os.ProcessInput = os.Pipe,
    ): os.SubProcess =
      val resolved = resolveExecutable(args.head) +: args.tail
      os.proc(resolved).spawn(
        cwd    = cwd,
        env    = ctx.env0 ++ env,
        stdin  = stdin,
        stdout = os.Pipe,
        stderr = os.Pipe,
      )

  private def isExecutable(p: os.Path): Boolean =
    try
      val perms = os.perms(p)
      perms.contains(PosixFilePermission.OWNER_EXECUTE) ||
      perms.contains(PosixFilePermission.GROUP_EXECUTE) ||
      perms.contains(PosixFilePermission.OTHERS_EXECUTE)
    catch
      case _: UnsupportedOperationException => os.isFile(p)

  def resolveExecutable(prog: String): String =
    if prog.contains(java.io.File.separator) then prog
    else
      // use the child's PATH (ctx.env0) so the resolution matches what the child will see
      ctx.env0.get("PATH").toSeq
        .flatMap(_.split(java.io.File.pathSeparator))
        .map(dir => os.Path(dir) / prog)
        .find(p => os.exists(p) && os.isFile(p) && isExecutable(p))
        .map(_.toString)
        .getOrElse(prog)   // fallback: let ProcessBuilder try

  /**
   * Blocking call that inherits the parent's stdin/stdout/stderr
   * (TTY preserved). Used by `Run.run` / `Run.runExample` for
   * interactive programs.
   */
  def execInteractive(
      cmd: Seq[String],
      cwd: os.Path = ctx.cwd,
      env: Map[String, String] = Map.empty,
  ): os.CommandResult =
    ctx.log.trace(s"execInteractive: ${cmd.mkString(" ")} (cwd=$cwd)")
    val resolved = resolveExecutable(cmd.head) +: cmd.tail
    os.proc(resolved).call(
      cwd    = cwd,
      env    = ctx.env0 ++ env,
      stdin  = os.Inherit,
      stdout = os.Inherit,
      stderr = os.Inherit,
      check  = false,
    )
