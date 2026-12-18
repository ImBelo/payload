package rustapi.toml

import munit.FunSuite

class TomlSuite extends FunSuite:
  test("keysIn: basic section") {
    val t = "[dependencies]\nrayon = \"1\"\n"
    assertEquals(Toml.keysIn(t, "dependencies"), Set("rayon"))
  }
  test("keysIn: empty section") {
    assertEquals(Toml.keysIn("[dependencies]\n", "dependencies"), Set.empty)
  }
  test("keysIn: missing section") {
    assertEquals(Toml.keysIn("[package]\nname = \"x\"\n", "dependencies"), Set.empty)
  }
  test("entriesIn: multi-section") {
    val t = "[workspace]\nmembers = [\"a\"]\nresolver = \"2\"\n"
    val e = Toml.entriesIn(t, "workspace")
    assertEquals(e("members"), "[\"a\"]")
    assertEquals(e("resolver"), "\"2\"")
  }
