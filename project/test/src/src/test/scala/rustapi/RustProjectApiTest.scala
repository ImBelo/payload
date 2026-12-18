// src/test/scala/rustapi/RustProjectApiTest.scala
package rustapi

import utest.*

object RustProjectApiTest extends TestSuite:

  // ── helpers ────────────────────────────────────────────────────────

  private def assertMsg(cond: Boolean, msg: => String): Unit =
    if !cond then throw new java.lang.AssertionError(msg)

  /** Fresh temp dir per test, always cleaned up. */
  private def withTempProject[A](f: RustProjectApi => A): A =
    val base = os.temp.dir(prefix = "rustapi-test-")
    try
      val api0 = RustProjectApi(RustProject(base)).withLog(Log.Quiet)
      val proj = api0.newLibrary("demo", base)
      f(proj)
    finally os.remove.all(base)

  // ── tests ──────────────────────────────────────────────────────────

  val tests = Tests {

    // ── 1. pure model tests ─────────────────────────────────────────

    test("Diagnostic.render uses rendered when present") {
      val d = Diagnostic(
        DiagnosticLevel.Error, "type mismatch", Some("E0308"),
        List(Span("src/lib.rs", 1, 1, 10, 15)),
        rendered = Some("error[E0308]: type mismatch\n --> src/lib.rs:1:10")
      )
      assert(d.render.startsWith("error[E0308]"))
      assert(d.render.contains("type mismatch"))
    }

    test("Diagnostic.render falls back to compact form") {
      val d = Diagnostic(DiagnosticLevel.Warning, "unused variable",
        Some("W0001"), Nil, rendered = None)
      assert(d.render == "[Warning] unused variable (W0001)")
    }

    test("Artifact.isBuildScript distinguishes custom-build") {
      val bs  = Artifact(List("custom-build"), List("bin"), "build-script-build",
                         "registry#foo@1.0.0", Nil)
      val lib = Artifact(List("lib"), List("lib"), "demo", "path#demo@0.1.0", Nil)
      assert(bs.isBuildScript)
      assert(!lib.isBuildScript)
    }

    test("Format helpers") {
      val ds = List(
        Diagnostic(DiagnosticLevel.Error,   "e1", None, Nil, Some("E1")),
        Diagnostic(DiagnosticLevel.Warning, "w1", None, Nil, Some("W1"))
      )
      val out = Format.diagnostics(ds)
      assert(out.contains("E1"))
      assert(out.contains("W1"))
      assert(Format.summary(ds).linesIterator.size == 2)
    }

    // ── 2. toolchain discovery ──────────────────────────────────────

    test("cargoVersion / rustcVersion / rustupVersion are non-empty") {
      withTempProject { api =>
        assert(api.cargoVersion().nonEmpty)
        assert(api.rustcVersion().nonEmpty)
        assert(api.rustupVersion().nonEmpty)
      }
    }

    test("activeToolchain returns a toolchain name") {
      withTempProject { api =>
        val chain = api.activeToolchain()
        assertMsg(chain.nonEmpty, s"toolchain was empty: ${api.activeToolchain()}")
      }
    }

    test("installedToolchains is non-empty") {
      withTempProject { api => assert(api.installedToolchains().nonEmpty) }
    }

    test("availableTargets contains the host target") {
      withTempProject { api =>
        val targets = api.availableTargets()
        val host    = api.hostTriple()
        assert(targets.nonEmpty)
        assertMsg(targets.contains(host),
          s"host=$host not in availableTargets (${targets.size} entries)")
      }
    }

    // ── 3. scaffolding ──────────────────────────────────────────────

    test("newLibrary creates and is idempotent") {
      val base = os.temp.dir(prefix = "rustapi-scaffold-")
      try
        val api0 = RustProjectApi(RustProject(base))
        val p1 = api0.newLibrary("demo", base)
        assert(os.exists(p1.manifest))
        assert(os.exists(p1.root / "src" / "lib.rs"))
        val p2 = api0.newLibrary("demo", base)
        assert(p1.root == p2.root)
      finally os.remove.all(base)
    }

    test("newBinary creates a bin project") {
      val base = os.temp.dir(prefix = "rustapi-bin-")
      try
        val api0 = RustProjectApi(RustProject(base))
        val p = api0.newBinary("tool", base)
        assert(os.exists(p.root / "src" / "main.rs"))
      finally os.remove.all(base)
    }

    test("newLibrary refuses non-empty non-cargo dir") {
      val base = os.temp.dir(prefix = "rustapi-bad-")
      try
        os.makeDir(base / "demo")
        os.write(base / "demo" / "README.md", "# not a cargo project\n")
        val api0 = RustProjectApi(RustProject(base))
        val ex = assertThrows[CargoError] { api0.newLibrary("demo", base) }
        assert(ex.message.contains("exists and is not a cargo project"))
      finally os.remove.all(base)
    }

    // ── 4. dependencies ─────────────────────────────────────────────

    test("addDependency and removeDependency") {
      withTempProject { api =>
        api.addDependency("serde@1")
        assert(api.metadata().toString.contains("serde"))
        api.removeDependency("serde")
        assert(!api.dependencyNames().contains("serde"))
      }
    }

    test("removeDependency on absent dep is a no-op") {
      withTempProject { api =>
        val before = api.readManifest()
        api.removeDependency("serde")
        assert(api.readManifest() == before)
      }
    }

    // ── 5. check / diagnostics ──────────────────────────────────────

    test("check succeeds on clean project") {
      withTempProject { api =>
        val r = api.check()
        assert(r.success)
        assert(r.exitCode == 0)
        assert(r.diagnostics.forall(_.level != DiagnosticLevel.Error))
      }
    }

    test("check reports a type error with a span") {
      withTempProject { api =>
        val lib = api.project.root / "src" / "lib.rs"
        os.write.over(lib, """pub fn broken() -> u32 { "not a number" }""")

        // Force rustc to type-check the body via a test call so --all-targets works too.
        val r = api.check()

        assertMsg(!r.success,
          s"check unexpectedly succeeded; stdout=${r.stdout.take(500)}")
        val errors = r.diagnostics.filter(_.level == DiagnosticLevel.Error)
        assertMsg(errors.nonEmpty,
          s"no errors parsed — stdout head: ${r.stdout.take(500)}, " +
          s"stderr head: ${r.stderr.take(500)}")
        assertMsg(errors.exists(_.spans.nonEmpty),
          s"no spans on any error: $errors")
      }
    }

    // ── 6. build ────────────────────────────────────────────────────

    test("build produces artifacts for the current package only") {
      withTempProject { api =>
        val b = api.build()
        assert(b.success)
        assert(b.artifacts.nonEmpty)
        assert(b.artifacts.forall(_.name == "demo"))
        assert(b.artifacts.forall(!_.isBuildScript))
        assert(b.artifacts.exists(a => a.files.exists(_.toString.endsWith(".rlib"))))
      }
    }

    test("build --release produces rlib in release/") {
      withTempProject { api =>
        val b = api.build(release = true)
        assert(b.success)
        val releaseDir = api.project.targetDir / "release"
        val sep = java.io.File.separatorChar
        assertMsg(b.artifacts.flatMap(_.files).exists { f =>
          f.toString.replace('\\', sep).startsWith(releaseDir.toString.replace('\\', sep))
        }, s"no artifact under $releaseDir")
      }
    }

    // ── 7. test runner ──────────────────────────────────────────────

    test("test succeeds on default scaffold") {
      withTempProject { api =>
        val r = api.test()
        assert(r.success)
        assertMsg(r.stdout.contains("test result: ok"),
          s"unexpected stdout: ${r.stdout.take(400)}")
      }
    }

    // ── 8. fmt / clean ──────────────────────────────────────────────

    test("fmt checkOnly reports ok on clean project") {
      withTempProject { api => assert(api.fmt(checkOnly = true).success) }
    }

    test("clean removes target dir") {
      withTempProject { api =>
        assert(api.build().success)
        assert(os.exists(api.project.targetDir))
        api.clean()
        assert(!os.exists(api.project.targetDir))
      }
    }

    // ── 9. metadata / package resolution ────────────────────────────

    test("packageName resolves the current crate") {
      withTempProject { api => assert(api.packageName().contains("demo")) }
    }

    test("refreshMetadata sees external Cargo.toml mutations") {
      withTempProject { api =>
        // 1. warm the cache — key precondition
        val _ = api.metadata()
        assert(!api.metadata().toString.contains("serde"))

        // 2. mutate Cargo.toml externally (bypass writeManifest/invalidate)
        val text = api.readManifest()
        val newText =
          if text.contains("[dependencies]") then
            text.replace("[dependencies]", "[dependencies]\nserde = \"1\"")
          else text + "\n[dependencies]\nserde = \"1\"\n"
        os.write.over(api.project.manifest, newText)

        // 3. stale cache — old value, no serde
        assert(!api.metadata().toString.contains("serde"))

        // 4. refresh — new value has serde
        api.refreshMetadata()
        assert(api.metadata().toString.contains("serde"))
      }
    }

    // ── 10. error surface ───────────────────────────────────────────

    test("CargoError carries command and cwd") {
      withTempProject { api =>
        val ex = assertThrows[CargoError] {
          api.addDependency("this-crate-does-not-exist-xyz-123")
        }
        assert(ex.command.nonEmpty)
        assert(ex.exitCode != 0)
        assert(ex.cwd.contains(api.project.root))
      }
    }

    test("safe wraps CargoError into Left") {
      val result = RustProjectApi.safe { throw CargoError("boom", 1, "", "") }
      assert(result.isLeft)
      result match
        case Left(e)  => assert(e.message == "boom")
        case Right(_) => assert(false)
    }

    test("safe returns Right on success") {
      assert(RustProjectApi.safe(1 + 1) == Right(2))
    }

    // ── 11. features ────────────────────────────────────────────────

    test("addFeature adds and removes without destroying the manifest") {
      withTempProject { api =>
        val original = os.read(api.project.manifest)
        api.addFeature("extra")
        val added = os.read(api.project.manifest)
        assert(added.contains("[features]"))
        assert(added.contains("extra = []"))
        assert(added.contains("[package]"))

        api.addFeature("extra", enable = false)
        val removed = os.read(api.project.manifest)
        assert(!removed.contains("extra = []"))
        assert(removed.contains("[package]"))
        assert(removed.contains("[package]") && original.contains("[package]"))
      }
    }

    test("addFeature is idempotent") {
      withTempProject { api =>
        api.addFeature("extra")
        val first = os.read(api.project.manifest)
        api.addFeature("extra")
        val second = os.read(api.project.manifest)
        assert(first == second)
      }
    }
  }
