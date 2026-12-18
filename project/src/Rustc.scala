// project/src/Rustc.scala
package rustapi

import Parser.*

/**
 * Direct rustc invocations.
 *
 * Holds only Proc and root — no project identity.
 */
final class Rustc(
    val proc: Proc,
    val root: os.Path,
):

  private def log = proc.ctx.log

  def rustcCheck(file: os.Path): CheckResult =
    log.info(s"rustcCheck: $file")
    val r = proc.exec(
      Seq("rustc", "--edition=2021", "--error-format=json", "--emit=metadata", file.toString)
    )
    CheckResult(
      r.exitCode == 0, r.exitCode,
      parseDiagnostics(r.err.text()), r.err.text(),
    )

  def rustcCompile(
      file: os.Path,
      outDir: os.Path,
      edition: String = "2021",
      crateType: String = "bin",
      optLevel: Option[String] = None,
      extraArgs: Seq[String] = Nil,
  ): BuildResult =
    os.makeDir.all(outDir)
    log.info(s"rustcCompile: $file (edition=$edition crateType=$crateType)")
    val args = Seq("rustc", file.toString, "--edition", edition,
      "--crate-type", crateType, "--error-format=json",
      "-o", (outDir / file.baseName).toString) ++
      optLevel.map(o => Seq("-C", s"opt-level=$o")).getOrElse(Nil) ++ extraArgs
    val r = proc.exec(args)
    BuildResult(r.exitCode == 0, r.exitCode, Nil,
      parseDiagnostics(r.err.text()), r.out.text(), r.err.text())

  def rustcExplain(errorCode: String): String =
    proc.exec(Seq("rustc", "--explain", errorCode)).out.text()

  def lints(rustcArgs: Seq[String] = Nil): String =
    proc.exec(Seq("rustc", "-W", "help") ++ rustcArgs).out.text()

  def rustcEmit(
      file: os.Path,
      kinds: Seq[String] = Seq("metadata"),
      crateType: String = "lib",
      edition: String = "2021",
      outDir: Option[os.Path] = None,
      extraArgs: Seq[String] = Nil,
  ): CommandOutput =
    val base = file.baseName
    val out  = outDir.getOrElse(file / os.up)
    os.makeDir.all(out)
    val outFlag = kinds.map(k => s"$k=$out/$base.$k").mkString(",")
    val args = Seq("rustc", file.toString,
      "--edition", edition,
      "--crate-type", crateType,
      s"--emit=$outFlag",
      "--error-format=json") ++ extraArgs
    proc.out2Command(proc.exec(args))

  def rustcTest(
      file: os.Path,
      outDir: Option[os.Path] = None,
      edition: String = "2021",
      run: Boolean = false,
      extraArgs: Seq[String] = Nil,
  ): CommandOutput =
    log.info(s"rustcTest: $file run=$run")
    val out = outDir.getOrElse(file / os.up)
    os.makeDir.all(out)
    val bin = out / (file.baseName + "_test")
    val args = Seq("rustc", "--test", file.toString,
      "--edition", edition,
      "--error-format=json",
      "-o", bin.toString) ++ extraArgs
    val r = proc.exec(args)
    val compiled = proc.out2Command(r)
    if run && compiled.success then
      val rr = proc.exec(bin.toString +: Nil)
      CommandOutput(rr.exitCode == 0, rr.exitCode, rr.out.text(), rr.err.text())
    else compiled
