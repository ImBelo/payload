// src/main/scala/rustapi/MultiDemo.scala
package rustapi
object Main:
  def main(args: Array[String]): Unit =
    val api: RustProjectApi = RustProject.init(ProjectKind.Library,os.pwd / "rust")
    api.ffi.bootstrap()
    api.ffi.build()
    api.ffi.generateHeaders()
    val proc = api.proc

    api.jextract.extract(
      header = api.ffi.headerPath,
      outputDir     = api.root / os.up / "jextract-out",
      targetPackage = "org.example.rust",
      libraryName   = Some("rust"),
      useSystemLoadLibrary = true,
    )
    import org.example.rust.rust_h
    val sum: Long = rust_h.add(2L, 3L)
    println(sum)
end Main

