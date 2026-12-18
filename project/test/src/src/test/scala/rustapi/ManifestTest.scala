// src/test/scala/rustapi/ManifestTests.scala
package rustapi
import utest._

object ManifestTests extends TestSuite:
  val api = RustProjectApi(RustProject(os.temp.dir()))
  val tests = Tests {
    def withTempProject(f: RustProjectApi => Unit): Unit =
      val dir = os.temp.dir()
      try
        val proj = RustProjectApi(RustProject(dir))
        // minimal valid manifest, no cargo new (fast + offline)
        os.write(dir / "Cargo.toml",
          """[package]
            |name = "t"
            |version = "0.1.0"
            |edition = "2021"
            |""".stripMargin)
        f(proj)
      finally os.remove.all(dir)

    test("setEdition / setPackageVersion round-trip") {
      withTempProject { api =>
        api.setEdition("2024")
        api.setPackageVersion("1.2.3")
        val m = api.readManifest()
        assert(m.contains("""edition = "2024""""))
        assert(m.contains("""version = "1.2.3""""))
      }
    }

    test("setEdition - idempotent") {
      withTempProject { api =>
        api.setEdition("2024"); val a = api.readManifest()
        api.setEdition("2024"); val b = api.readManifest()
        assert(a == b)
      }
    }

    test("setAuthors - replaces inline array") {
      withTempProject { api =>
        api.setAuthors(Seq("A <a@x>", "B <b@x>"))
        assert(api.readManifest().contains("""authors = ["A <a@x>", "B <b@x>"]"""))
      }
    }

    test("features - add/remove/list/default") {
      withTempProject { api =>
        api.addFeature("serde")
        api.addFeature("cli")
        api.setDefaultFeatures(Seq("serde"))
        assert(api.hasFeature("serde"))
        assert(api.hasFeature("cli"))
        assert(api.defaultFeatures() == Seq("serde"))
        api.removeFeature("cli")
        assert(!api.hasFeature("cli"))
        assert(api.hasFeature("serde"))   // removal is targeted
      }
    }

    test("addBin - idempotent, dedupe by name") {
      withTempProject { api =>
        api.addBin("x", "src/main.rs")
        api.addBin("x", "src/main.rs")
        val count = api.readManifest().linesIterator.count(_.trim == "[[bin]]")
        assert(count == 1)
      }
    }
  }
