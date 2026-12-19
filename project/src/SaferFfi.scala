// src/main/scala/rustapi/SaferFfi.scala
package rustapi

import scala.util.Try
import Parser.*

/** Sub-API for wiring a safer-ffi crate and emitting the artifacts a
  * downstream `jextract` (or any C-ABI consumer) needs:
  *
  *   - `<crate>.h`  via `generateHeaders()`  (the C header safer-ffi emits)
  *   - the static library via `build()`      (`target/{debug,release}/lib<crate>.a`)
  *   - the native link flags via `nativeStaticLibs()` / `nativeStaticLibsJson()`
  *
  * This sub-API deliberately does NOT compile or run any C code. The `cc`
  * link line and any C harness belong to the jextract side.
  *
  * See https://docs.rs/safer-ffi/latest/safer_ffi/
  */
final class SaferFfi private (
    proc: Proc,
    meta: Metadata,
    manifestOps: Manifest,
    deps: Deps,
    build: Build,
    cargo: Cargo,
    rustc: Rustc,
    root: os.Path,
    crateName: String,
):
  private val log = proc.ctx.log
  private def manifestPath: os.Path = root / "Cargo.toml"

  // ── Cargo.toml wiring ──────────────────────────────────────────────

  /** Add `staticlib` (and `lib`) to `[lib] crate-type`. Idempotent. */
  def ensureCrateType(extra: Seq[String] = Nil): Unit =
    val toml = os.read(manifestPath)
    val wanted = (Seq("staticlib", "lib") ++ extra).distinct
    val current = crateTypes(toml)
    val merged  = (current ++ wanted).distinct
    if merged != current then
      val list = merged.map(t => s""""$t"""").mkString(", ")
      val updated =
        if toml.contains("[lib]") then
          toml.replaceFirst(
            """(?m)^(\s*crate-type\s*=\s*)\[[^\]]*\]""",
            s"""$$1[$list]"""
          )
        else
          toml + s"\n[lib]\ncrate-type = [$list]\n"
      os.write.over(manifestPath, updated)
      log.debug(s"  → crate-type = [${merged.mkString(", ")}]")
      meta.invalidate()

  private def crateTypes(toml: String): Seq[String] =
    import rustapi.toml.Toml
    Toml.entriesIn(toml, "lib")
      .get("crate-type")
      .map(parseTomlArray)
      .getOrElse(Nil)

  /** Add the `headers` feature gated on `safer-ffi/headers`. */
  def ensureHeadersFeature(): Unit =
    manifestOps.addFeature("headers", enable = true)
    val toml = os.read(manifestPath)
    if !toml.contains("safer-ffi/headers") then
      val updated = toml.replaceFirst(
        """(?m)^(\s*headers\s*=\s*)\[[^\]]*\]""",
        """$1["safer-ffi/headers"]"""
      )
      if updated != toml then
        os.write.over(manifestPath, updated)
        log.debug("  → headers = [\"safer-ffi/headers\"]")
        meta.invalidate()

  /** Register the `generate-headers` binary with `required-features`. */
  def ensureHeaderBin(name: String = "generate-headers",
                      path: String = "src/bin/generate-headers.rs"): Unit =
    val toml = os.read(manifestPath)
    if !toml.contains(s"""name = "$name""") then
      val updated =
        toml + s"""
                  |
                  |[[bin]]
                  |name = "$name"
                  |required-features = ["headers"]
                  |""".stripMargin
      os.write.over(manifestPath, updated)
      log.debug(s"  → [[bin]] $name (required-features = [\"headers\"])")
      meta.invalidate()
    val binFile = root / os.RelPath(path)
    if !os.exists(binFile) then
      os.makeDir.all(binFile / os.up)
      os.write(binFile,
        s"""fn main() -> ::std::io::Result<()> {
           |    ::$crateName::generate_headers()
           |}
           |""".stripMargin)
      log.debug(s"  → wrote $binFile")

  /** Add the safer-ffi dependency by editing Cargo.toml directly.
    * Avoids `cargo add` (network, version resolution, manifest rewrites). */
  def ensureDependency(version: String = "0.2.0-rc1"): Unit =
    val toml = os.read(manifestPath)
    if !toml.contains("safer-ffi") then
      val depLine = s"""safer-ffi = { version = "$version", default-features = false }\n"""
      val updated =
        if toml.contains("[dependencies]") then
          toml.replaceFirst(
            """(?m)^(\[dependencies\]\s*\n)""",
            s"$$1$depLine"
          )
        else
          toml + s"\n[dependencies]\n$depLine"
      os.write.over(manifestPath, updated)
      log.debug(s"  → safer-ffi = \"$version\" (direct edit)")
      meta.invalidate()
    else
      log.debug("  → safer-ffi already present")

  /** Append the `generate_headers()` fn + `#[cfg(feature = "headers")]`
    * guard to `src/lib.rs`, if not already present. */
  def ensureHeaderFn(libPath: os.Path = root / "src" / "lib.rs"): Unit =
    val src = if os.exists(libPath) then os.read(libPath) else ""
    if !src.contains("generate_headers") then
      val addition =
        s"""
           |
           |#[cfg(feature = "headers")]
           |pub fn generate_headers() -> ::std::io::Result<()> {
           |    ::safer_ffi::headers::builder()
           |        .to_file("$crateName.h")?
           |        .generate()
           |}
           |""".stripMargin
      os.write.over(libPath, src + addition)
      log.debug(s"  → appended generate_headers() to $libPath")

  /** One-shot: wire Cargo.toml, bin, lib.rs and dependency. */
  def bootstrap(
      version: String = "0.2.0-rc1",
      cdylib: Boolean = false,
  ): Unit =
    log.info(s"safer-ffi bootstrap for $crateName")
    ensureCrateType(if cdylib then Seq("cdylib") else Nil)
    ensureDependency(version)
    ensureHeadersFeature()
    ensureHeaderBin()
    ensureHeaderFn()
    log.info("  → bootstrap complete")

  // ── build & header generation ──────────────────────────────────────

  /** `cargo build [--release]`. Returns the BuildResult. */
  def build(release: Boolean = false): BuildResult =
    build.build(release = release)

  /** `cargo run --features headers --bin generate-headers`.
    * Writes `<crate>.h` next to `Cargo.toml`. Returns the raw command
    * result; no C is compiled or run. */
  def generateHeaders(release: Boolean = false): os.CommandResult =
    proc.runChecked(
      Seq("cargo", "run", "--features", "headers",
          "--bin", "generate-headers") ++ (if release then Seq("--release") else Nil),
      cwd = root
    )

  /** Path to the generated header, e.g. `<root>/<crate>.h`. */
  def headerPath: os.Path = root / s"$crateName.h"

  /** Path to the built static library for the given profile. */
  def staticLibPath(release: Boolean = false): os.Path =
    root / "target" / (if release then "release" else "debug") / s"lib$crateName.a"

  // ── native static libs query ───────────────────────────────────────

  /** Query `cargo rustc -q -- --print=native-static-libs` and extract the
    * `native-static-libs:` line. Returns the raw flag string, e.g.
    * `-lSystem -lresolv -lc -lm -liconv`. */
  def nativeStaticLibs(release: Boolean = false): String =
    val args = Seq("cargo", "rustc", "-q") ++
      (if release then Seq("--release") else Nil) ++
      Seq("--", "--print=native-static-libs")
    val out = proc.runChecked(args, cwd = root)
    val text = out.err.text() + out.out.text()
    val line = text.linesIterator
      .collectFirst { case l if l.contains("native-static-libs:") =>
        l.substring(l.indexOf("native-static-libs:") + "native-static-libs:".length).trim
      }
      .getOrElse("")
    if line.isEmpty then
      log.warn("nativeStaticLibs: no native-static-libs line found")
    line

  /** JSON-message-format variant (more robust; avoids stderr scraping). */
  def nativeStaticLibsJson(release: Boolean = false): String =
    val args = Seq("cargo", "rustc", "--message-format=json") ++
      (if release then Seq("--release") else Nil) ++
      Seq("--", "--print=native-static-libs")
    val out = proc.runChecked(args, cwd = root)
    out.out.text().linesIterator
      .flatMap(line => Try(ujson.read(line)).toOption)
      .collect {
        case j if j("reason").strOpt.contains("compiler-message") =>
          j("message")("message").str
      }
      .collectFirst {
        case m if m.contains("native-static-libs:") =>
          m.substring(m.indexOf("native-static-libs:") + "native-static-libs:".length).trim
      }
      .getOrElse("")


object SaferFfi:
  def apply(
      proc: Proc,
      meta: Metadata,
      manifestOps: Manifest,
      deps: Deps,
      build: Build,
      cargo: Cargo,
      rustc: Rustc,
      root: os.Path,
      crateName: String,
  ): SaferFfi =
    new SaferFfi(proc, meta, manifestOps, deps, build, cargo, rustc, root, crateName)
