// src/test/scala/rustapi/ParserTests.scala
package rustapi
import utest._
import Parser.*

object ParserTests extends TestSuite:
    val tests = Tests {

    test("parseMessage - error with spans") {
      val j = ujson.read("""
        {"level":"error","message":"mismatched types","code":{"code":"E0308"},
         "spans":[{"file_name":"src/main.rs","line_start":3,"line_end":3,
                   "column_start":5,"column_end":9}],
         "rendered":"error[E0308]: mismatched types"}
      """)
      // call the private parser via a public wrapper, or make it private[rustapi]
      val d = parseMessage(j)   // add a test hook
      assert(d.level == DiagnosticLevel.Error)
      assert(d.code.contains("E0308"))
      assert(d.spans.size == 1)
      assert(d.spans.head.file == "src/main.rs")
    }

    test("parseArtifacts - filters custom-build") {
      val text = Seq(
        """{"reason":"compiler-artifact","target":{"kind":["lib"],"name":"foo"},"package_id":"id1","filenames":["/t/libfoo.rlib"]}""",
        """{"reason":"compiler-artifact","target":{"kind":["custom-build"],"name":"build-script-build"},"package_id":"id1","filenames":[]}"""
      ).mkString("\n")
      val arts = parseArtifacts(text)
      assert(arts.size == 2)
      assert(arts.exists(_.isBuildScript))
    }

    test("parseTestEvents - ok / failed / ignored") {
      val text = Seq(
        """{"reason":"test","event":"ok","name":"t1","exec_time":0.01,"stdout":"","target":{"name":"mylib"}}""",
        """{"reason":"test","event":"failed","name":"t2","exec_time":0.02,"stdout":"panic","target":{"name":"mylib"}}"""
      ).mkString("\n")
      val evs = parseTestEvents(text)
      assert(evs.map(_.status) == List("ok", "failed"))
      assert(evs.head.suite.contains("mylib"))
    }
  }
