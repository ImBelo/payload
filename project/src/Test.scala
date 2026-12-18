// project/src/Test.scala
package rustapi

import Parser.*

/**
 * cargo test family.
 *
 * Invariants preserved from the old facade:
 *  - `test` runs one `cargo test` invocation at `workspaceRoot()`.
 *  - libtest args follow `--`.
 *  - On success, only non-empty `test result:` summaries and Cargo's
 *    Compiling/Finished/Running progress lines are logged. On failure,
 *    everything (except the empty-test noise) is logged, `error:` lines
 *    are rendered via `Render.fail`.
 *  - No `sys.exit` — callers inspect `TestResult.success` and decide.
 *  - The exit code from the child is *not* checked by Proc (check=false),
 *    so `TestResult.exitCode` reports it faithfully.
 */
final class Test(
    val proc: Proc,
    val workspaceRoot: () => os.Path,
):

  // ── main test ──────────────────────────────────────────────────────

  def test(
      filter: Option[String] = None,
      noRun: Boolean = false,
      release: Boolean = false,
      threads: Option[Int] = None,
      verbose: Boolean = false,
  ): TestResult =
    val log = proc.ctx.log
    val cargoArgs =
      Seq("cargo", "test") ++
        (if release then Seq("--release") else Nil) ++
        (if noRun   then Seq("--no-run") else Nil)

    val libtestArgs =
      Seq("--format", "terse") ++
        threads.map(t => s"--test-threads=$t").toSeq ++
        filter.toSeq

    val args = cargoArgs ++ Seq("--") ++ libtestArgs
    if verbose then log.debug(s"test: ${args.mkString(" ")} @ ${workspaceRoot()}")

    // One cargo test at the workspace root. check=false so we can inspect
    // exitCode; failure is *not* thrown.
    val r = proc.exec(args, cwd = workspaceRoot(), check = false)
    val out = r.out.text()
    val err = r.err.text()

    // libtest's human output is on stdout; cargo progress is on stderr.
    // On success: only non-empty suite summaries. On failure: everything.
    if r.exitCode == 0 then
      err.linesIterator
        .flatMap { l =>
          val trimmed = l.trim
          val verb = trimmed.takeWhile(!_.isWhitespace)
          val rest = trimmed.drop(verb.length).trim
          if Set("Compiling", "Finished", "Running").contains(verb) then
            Some(Render.verb(verb, rest))
          else None
        }
        .foreach(log.info)
      out.linesIterator
        .filter(l => l.startsWith("test result:") && !l.contains("0 passed; 0 failed"))
        .foreach(log.info)
    else
      err.linesIterator.filter(_.startsWith("error:")).foreach(l => log.info(Render.fail(l)))
      out.linesIterator
        .filterNot(l => l == "running 0 tests")
        .filterNot(l => l.startsWith("test result: ok. 0 passed; 0 failed"))
        .foreach(log.warn)

    TestResult(
      success  = r.exitCode == 0,
      exitCode = r.exitCode,
      stdout   = out,
      stderr   = err,
    )

  // ── variants ───────────────────────────────────────────────────────

  def testLib(release: Boolean = false, nocapture: Boolean = false): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--lib") ++
      (if release then Seq("--release") else Nil) ++
      (if nocapture then Seq("--", "--nocapture") else Nil))
    proc.ctx.log.info(s"testLib: release=$release nocapture=$nocapture")
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  def testBin(name: String, release: Boolean = false, nocapture: Boolean = false): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--bin", name) ++
      (if release then Seq("--release") else Nil) ++
      (if nocapture then Seq("--", "--nocapture") else Nil))
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  def testExample(name: String, nocapture: Boolean = false): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--example", name) ++
      (if nocapture then Seq("--", "--nocapture") else Nil))
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  def testDoc(release: Boolean = false): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--doc") ++
      (if release then Seq("--release") else Nil))
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  def testAll(nocapture: Boolean = false, release: Boolean = false): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--all-targets") ++
      (if release then Seq("--release") else Nil) ++
      (if nocapture then Seq("--", "--nocapture") else Nil))
    proc.ctx.log.info(s"testAll: nocapture=$nocapture release=$release")
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  def testNoDefaultFeatures(filter: Option[String] = None): TestResult =
    val r = proc.exec(Seq("cargo", "test", "--no-default-features") ++ filter.toSeq)
    TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  // ── structured test events ─────────────────────────────────────────

  def testJson(
      filter: Option[String] = None,
      release: Boolean = false,
      nocapture: Boolean = false,
  ): (TestResult, List[TestEvent]) =
    val args = Seq("cargo", "test", "--message-format=json") ++
      (if release then Seq("--release") else Nil) ++
      filter.toSeq ++
      (if nocapture then Seq("--", "--nocapture") else Nil)
    val r    = proc.exec(args)
    val text = r.out.text()
    val events = parseTestEvents(text)
    val tr = TestResult(r.exitCode == 0, r.exitCode, text, r.err.text())
    (tr, events)

  /** `cargo nextest run` if installed; otherwise error-out with a clear message. */
  def nextest(filter: Option[String] = None): TestResult =
    val probe = proc.exec(Seq("cargo", "nextest", "--version"))
    if probe.exitCode != 0 then
      TestResult(false, 127,
        "",
        "cargo-nextest not installed — `cargo install cargo-nextest` first")
    else
      val r = proc.exec(Seq("cargo", "nextest", "run") ++ filter.toSeq)
      TestResult(r.exitCode == 0, r.exitCode, r.out.text(), r.err.text())

  // ── spawns ─────────────────────────────────────────────────────────

  def spawnTest(
      filter: Option[String] = None,
      noRun: Boolean = false,
      release: Boolean = false,
  ): os.SubProcess =
    val args = Seq("cargo", "test") ++
      (if noRun then Seq("--no-run") else Nil) ++
      (if release then Seq("--release") else Nil) ++
      filter.toSeq
    proc.spawn(args, cwd = proc.ctx.cwd)
