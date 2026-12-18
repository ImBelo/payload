package rustapi

import munit.FunSuite
import java.nio.file.Path
import toml.Toml
import Parser.*

class RustProjectApiSuite extends FunSuite:

  // ── helpers ─────────────────────────────────────────────────────────

  /** Sample `compiler-artifact` line from `cargo build --message-format=json`. */
  private val baseRoot: os.Path = os.temp.dir(prefix = "rustapi-parser-base")
  private val api: RustProjectApi =
    RustProjectApi(RustProject(baseRoot, ProjectKind.Library))

  override def afterAll(): Unit =
    try os.remove.all(baseRoot) finally super.afterAll()
  val artifactJson: String =
    """{"reason":"compiler-artifact","package_id":"path+file:///w/tcp#0.1.0","manifest_path":"/w/tcp/Cargo.toml","target":{"kind":["lib"],"crate_types":["lib"],"name":"tcp","src_path":"/w/tcp/src/lib.rs"},"profile":{"test":false},"filenames":["/w/target/debug/deps/libtcp-abc.rlib"],"fresh":false}"""

  val artifactFreshJson: String =
    """{"reason":"compiler-artifact","package_id":"registry+https://github.com/rust-lang/crates.io-index#rayon@1.12.0","manifest_path":"","target":{"kind":["lib"],"crate_types":["lib"],"name":"rayon","src_path":"/r/rayon/src/lib.rs"},"filenames":["/w/target/debug/deps/librayon.rlib"],"fresh":true}"""

  val buildScriptJson: String =
    """{"reason":"compiler-artifact","package_id":"path+file:///w/app#0.1.0","manifest_path":"/w/app/Cargo.toml","target":{"kind":["custom-build"],"crate_types":["bin"],"name":"build-script-build","src_path":"/w/app/build.rs"},"filenames":[],"fresh":false}"""

  val diagnosticJson: String =
    """{"reason":"compiler-message","message":{"level":"error","message":"mismatched types","code":{"code":"E0308"},"spans":[{"file_name":"src/main.rs","line_start":12,"line_end":12,"column_start":5,"column_end":9}],"rendered":"error[E0308]: mismatched types\n"}}"""

  val testSuiteJson: String =
    """{"type":"test","event":"suite","test_count":1,"passed":1,"failed":0,"ignored":0,"measured":0,"filtered_out":0}"""

  val testStartedJson: String =
    """{"reason":"test","name":"tests::sums","event":"started","stdout":"","exec_time":0,"target":{"name":"parallel"}}"""

  val testFailedJson: String =
    """{"reason":"test","name":"tests::sums","event":"failed","stdout":"assertion failed","exec_time":0,"target":{"name":"parallel"}}"""

  // ── Artifact parsing ────────────────────────────────────────────────

  test("parseArtifacts: path dep, not fresh, kind lib") {
    val a = parseArtifacts(artifactJson)
    assertEquals(a.size, 1)
    val x = a.head
    assertEquals(x.name, "tcp")
    assertEquals(x.kind, List("lib"))
    assertEquals(x.crateTypes, List("lib"))
    assertEquals(x.packageId, "path+file:///w/tcp#0.1.0")
    assertEquals(x.fresh, false)
    assertEquals(x.isBuildScript, false)
    assertEquals(x.manifestPath, "/w/tcp/Cargo.toml")
    assertEquals(x.srcPath, "/w/tcp/src/lib.rs")
    assertEquals(x.version, "0.1.0")
    assertEquals(x.displaySource, Some("/w/tcp"))
  }

  test("parseArtifacts: registry dep, fresh, version from '@'") {
    val x = parseArtifacts(artifactFreshJson).head
    assertEquals(x.name, "rayon")
    assertEquals(x.fresh, true)
    assertEquals(x.version, "1.12.0")
    assertEquals(x.displaySource, None)   // registry, not path
  }

  test("parseArtifacts: build-script target") {
    val x = parseArtifacts(buildScriptJson).head
    assert(x.isBuildScript)
    assertEquals(x.name, "build-script-build")
  }

  test("parseArtifacts: ignores non-artifact lines") {
    val text = Seq(
      """{"reason":"compiler-message","message":{"level":"warning","message":"x"}}""",
      """{"reason":"build-finished","success":true}""",
      "not json at all",
      "",
    ).mkString("\n")
    assertEquals(parseArtifacts(text), Nil)
  }

  // ── Diagnostic parsing ──────────────────────────────────────────────

  test("parseDiagnostics: error with code and span") {
    val d = parseDiagnostics(diagnosticJson).head
    assertEquals(d.level, DiagnosticLevel.Error)
    assertEquals(d.message, "mismatched types")
    assertEquals(d.code, Some("E0308"))
    assertEquals(d.spans.size, 1)
    val s = d.spans.head
    assertEquals((s.file, s.lineStart, s.columnStart), ("src/main.rs", 12L, 5L))
    assert(d.rendered.exists(_.startsWith("error[E0308]")))
  }

  test("parseMessage: warning without code") {
    val m = ujson.read(
      """{"level":"warning","message":"unused variable","spans":[]}""")
    val d = parseMessage(m)
    assertEquals(d.level, DiagnosticLevel.Warning)
    assertEquals(d.code, None)
    assertEquals(d.spans, Nil)
  }

  test("parseDiagnostics: ignores artifact and build-finished lines") {
    val text = Seq(artifactJson, """{"reason":"build-finished","success":true}""").mkString("\n")
    assertEquals(parseDiagnostics(text), Nil)
  }

  // ── test event parsing ──────────────────────────────────────────────

  test("parseTestEvents: started and failed") {
    val ev = parseTestEvents(testStartedJson + "\n" + testFailedJson)
    assertEquals(ev.size, 2)
    assertEquals(ev.head.name, "tests::sums")
    assertEquals(ev.head.status, "started")
    assertEquals(ev.head.suite, Some("parallel"))
    assertEquals(ev(1).status, "failed")
    assertEquals(ev(1).stdout, "assertion failed")
  }

  test("parseTestEvents: ignores suite summaries and artifacts") {
    val text = testSuiteJson + "\n" + artifactJson
    assertEquals(parseTestEvents(text), Nil)
  }

  test("parseTestResults: emits one summary line per suite") {
    val r = parseTestResults(testSuiteJson)
    assertEquals(r.size, 1)
    assert(r.head.startsWith("test result: ok."))
    assert(r.head.contains("1 passed; 0 failed"))
  }

  test("parseTestResults: FAILED when any failed") {
    val failed =
      """{"type":"test","event":"suite","passed":0,"failed":1,"ignored":0,"measured":0,"filtered_out":0}"""
    assert(parseTestResults(failed).head.startsWith("test result: FAILED."))
  }

  // ── Dep: display + addArgs ─────────────────────────────────────────

  test("Dep.Crate.display: name + green version") {
    val d = Dep.Crate("rayon", "1.10")
    // Render may or may not emit ANSI depending on TTY; just check the text
    assert(d.display.contains("rayon"))
    assert(d.display.contains("1.10"))
  }

  test("Dep.Local.display: name + path") {
    val d = Dep.Local("parallel", os.Path("/w/parallel"))
    assertEquals(d.display, "parallel (/w/parallel)")
  }

  test("Dep.Git.display: branch ref") {
    val d = Dep.Git("foo", "https://example.com/foo", branch = Some("main"))
    assertEquals(d.display, "foo (branch=main)")
  }

  test("Dep.addArgs: crate with features, no default") {
    val d = Dep.Crate("tokio", "1", features = Seq("rt", "macros"), defaultFeatures = false)
    val a = d.addArgs
    assertEquals(a.take(4), Seq("cargo", "add", "--quiet", "tokio@1"))
    assert(a.contains("--features"))
    assert(a.contains("rt,macros"))
    assert(a.contains("--no-default-features"))
  }

  test("Dep.addArgs: local uses --path") {
    val d = Dep.Local("tcp", os.Path("/w/tcp"))
    assert(d.addArgs.contains("--path"))
    assert(d.addArgs.contains("/w/tcp"))
    assert(d.addArgs.contains("tcp"))
  }

  test("Dep.addArgs: git with branch") {
    val d = Dep.Git("g", "https://example.com/g", branch = Some("dev"))
    val a = d.addArgs
    assert(a.containsSlice(Seq("--git", "https://example.com/g")))
    assert(a.containsSlice(Seq("--branch", "dev")))
  }

  // ── Toml scanner ────────────────────────────────────────────────────




  test("Toml.keysIn: section-scoped keys") {
    val toml =
      """[package]
        |name = "app"
        |
        |[dependencies]
        |rayon = "1.10"
        |tokio = { version = "1", features = ["rt"] }
        |""".stripMargin
    assertEquals(Toml.keysIn(toml, "dependencies"), Set("rayon", "tokio"))
    assertEquals(Toml.keysIn(toml, "package"), Set("name"))
    assertEquals(Toml.keysIn(toml, "dev-dependencies"), Set.empty[String])
  }

  test("Toml.keysIn: ignores comments and blank lines") {
    val toml =
      """[dependencies]
        |# rayon = "1.10"
        |anyhow = "1"
        |""".stripMargin
    assertEquals(Toml.keysIn(toml, "dependencies"), Set("anyhow"))
  }

  test("Toml.keysIn: handles [dependencies.foo] sub-tables") {
    val toml =
      """[dependencies.foo]
        |path = "../foo"
        |""".stripMargin
    assertEquals(Toml.keysIn(toml, "dependencies"), Set("foo"))
  }

  test("Toml.entriesIn: key -> raw value") {
    val toml =
      """[workspace]
        |members = ["a", "b"]
        |resolver = "2"
        |""".stripMargin
    val e = Toml.entriesIn(toml, "workspace")
    assertEquals(e.get("members"), Some("[\"a\", \"b\"]"), "members")
    assertEquals(e.get("resolver"), Some("\"2\""), "resolver")
  }

  // ── end-to-end (skipped if cargo missing) ──────────────────────────

  val cargoAvailable: Boolean =
    scala.util.Try(os.proc(Seq("cargo", "--version")).call(check = false))
      .toOption.exists(_.exitCode == 0)

  def withTempCrate(test: RustProjectApi => Unit): Unit =
    assume(cargoAvailable, "cargo not installed")
    val dir = os.temp.dir(prefix = "rustapi-test")
    try
      val api = RustProject.init(ProjectKind.Library,dir)
      val api2 = RustProjectApi(RustProject(dir))
      test(api2)
    finally os.remove.all(dir)

  test("e2e: fmt --check on formatted crate exits 0") {
    withTempCrate { api =>
      // cargo init writes rustfmt-clean source, so fmt --check should pass
      val r = api.fmt(checkOnly = true)
      assert(r.success, s"fmt --check failed: ${r.stderr}")
    }
  }

  test("e2e: build + test on a fresh lib") {
    withTempCrate { api =>
      val b = api.build()
      assert(b.success, s"build failed: ${b.rawStderr}")
      val t = api.test()
      assert(t.success, s"test failed: ${t.stderr}")
    }
  }

  test("e2e: addDependency is idempotent") {
    withTempCrate { api =>
      api.addDependency(Dep.Crate("anyhow", "1"))
      val afterFirst = os.read(api.manifest)
      api.addDependency(Dep.Crate("anyhow", "1"))
      val afterSecond = os.read(api.manifest)
      assertEquals(afterSecond, afterFirst, "second add should be a no-op")
    }
  }
