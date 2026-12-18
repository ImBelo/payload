// project/src/Toolchain.scala
package rustapi

import scala.util.Try

/**
 * rustup / rustc introspection and toolchain / target / component management.
 *
 * After this class lands, `RustProjectApi.scala` contains no `Seq("rustup", …)`
 * and no `Seq("rustc", "--print", …)`.
 *
 * `overrideToolchain` and `unsetOverride` write `rust-toolchain.toml`, not
 * `Cargo.toml`, so they do NOT invalidate the cargo metadata cache.
 */
final class Toolchain(
    val proc: Proc,
    val root: os.Path,
):

  private def log = proc.ctx.log

  // ── rustup version / active toolchain ──────────────────────────────

  def rustupVersion(): String =
    proc.exec(Seq("rustup", "--version")).out.text().trim

  def activeToolchain(): String =
    proc.exec(Seq("rustup", "show", "active-toolchain")).out.text().trim

  def installedToolchains(): List[String] =
    proc.exec(Seq("rustup", "toolchain", "list")).out.text()
      .linesIterator.map(_.trim).filter(_.nonEmpty).toList

  def installToolchain(toolchain: String): Unit =
    log.info(s"rustup: install toolchain $toolchain")
    proc.runChecked(Seq("rustup", "toolchain", "install", toolchain))

  /** Idempotent; matches by exact toolchain name (first token), not prefix. */
  def uninstallToolchain(toolchain: String): Unit =
    val installed = installedToolchains().exists { line =>
      line.split("\\s+").headOption.contains(toolchain)
    }
    if installed then
      log.info(s"rustup: uninstall toolchain $toolchain")
      proc.runChecked(Seq("rustup", "toolchain", "uninstall", toolchain))
    else
      log.info(s"rustup: toolchain $toolchain not installed (skip uninstall)")

  def setDefaultToolchain(toolchain: String): Unit =
    log.info(s"rustup: set default toolchain $toolchain")
    proc.runChecked(Seq("rustup", "default", toolchain))

  def overrideToolchain(toolchain: String, path: os.Path = root): Unit =
    requireToolchain(toolchain)
    os.makeDir.all(path)
    val file = path / "rust-toolchain.toml"
    val contents = s"""[toolchain]\nchannel = "$toolchain"\n"""
    if !os.exists(file) || os.read(file) != contents then
      log.info(s"overrideToolchain: writing $file → $toolchain")
      os.write.over(file, contents)
    else
      log.info(s"overrideToolchain: $file already pins $toolchain")

  def unsetOverride(path: os.Path = root): Unit =
    val file = path / "rust-toolchain.toml"
    if os.exists(file) then os.remove(file)

  // ── components / targets ──────────────────────────────────────────

  def installedComponents(toolchain: Option[String] = None): List[String] =
    val args = Seq("rustup", "component", "list") ++
      toolchain.map(t => Seq("--toolchain", t)).getOrElse(Nil)
    proc.exec(args).out.text().linesIterator.map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("info:")).toList

  def installComponent(toolchain: String, component: String): Unit =
    log.info(s"rustup: add component $component @ $toolchain")
    proc.runChecked(Seq("rustup", "component", "add", "--toolchain", toolchain, component))

  def removeComponent(toolchain: String, component: String): Unit =
    log.info(s"rustup: remove component $component @ $toolchain")
    proc.runChecked(Seq("rustup", "component", "remove", "--toolchain", toolchain, component))

  def availableTargets(toolchain: Option[String] = None): List[String] =
    val args = Seq("rustup", "target", "list") ++
      toolchain.map(t => Seq("--toolchain", t)).getOrElse(Nil)
    proc.exec(args).out.text().linesIterator.map(_.trim)
      .filter(_.nonEmpty)
      .map(_.split("\\s+").head)
      .toList

  def installedTargets(toolchain: Option[String] = None): List[String] =
    val args = Seq("rustup", "target", "list", "--installed") ++
      toolchain.map(t => Seq("--toolchain", t)).getOrElse(Nil)
    proc.exec(args).out.text().linesIterator.map(_.trim)
      .filter(_.nonEmpty)
      .map(_.split("\\s+").head)
      .toList

  def addTarget(target: String, toolchain: Option[String] = None): Unit =
    log.info(s"rustup: add target $target${toolchain.fold("")(t => s" @ $t")}")
    proc.runChecked(Seq("rustup", "target", "add", target) ++
      toolchain.map(t => Seq("--toolchain", t)).getOrElse(Nil))

  def removeTarget(target: String, toolchain: Option[String] = None): Unit =
    log.info(s"rustup: remove target $target${toolchain.fold("")(t => s" @ $t")}")
    proc.runChecked(Seq("rustup", "target", "remove", target) ++
      toolchain.map(t => Seq("--toolchain", t)).getOrElse(Nil))

  // ── rustup defaults / updates ─────────────────────────────────────

  def defaultToolchain(): String =
    proc.exec(Seq("rustup", "default")).out.text().trim

  def which(tool: String, toolchain: Option[String] = None): os.Path =
    val r = toolchain match
      case Some(tc) => proc.exec(Seq("rustup", "which", "--toolchain", tc, tool))
      case None     => proc.exec(Seq("rustup", "which", tool))
    os.Path(java.nio.file.Path.of(r.out.text().trim))

  def rustupUpdate(toolchain: Option[String] = None): CommandOutput =
    proc.out(Seq("rustup", "update") ++ toolchain.toSeq)

  def rustupCheck(): CommandOutput =
    proc.out(Seq("rustup", "check"))

  def rustupSelfUpdate(): CommandOutput =
    proc.out(Seq("rustup", "self", "update"))

  def rustupSelfUninstall(): CommandOutput =
    proc.out(Seq("rustup", "self", "uninstall"))

  def rustupDoc(topic: Option[String] = None, book: Boolean = false): CommandOutput =
    proc.out(Seq("rustup", "doc") ++
      (if book then Seq("--book") else Nil) ++ topic.toSeq)

  // ── run under a toolchain ─────────────────────────────────────────

  /** Run a one-off command under a specific toolchain, without writing
    * rust-toolchain.toml. */
  def runWithToolchain(
      toolchain: String,
      cmd: Seq[String],
      cwdOverride: Option[os.Path] = None,
      env: Map[String, String] = Map.empty,
  ): CommandOutput =
    log.info(s"runWithToolchain: $toolchain ${cmd.mkString(" ")}")
    val full = Seq("rustup", "run", toolchain) ++ cmd
    proc.out2(full, cwdOverride, env)

  // ── presence / validation ─────────────────────────────────────────

  def hasTool(tool: String, toolchain: Option[String] = None): Boolean =
    Try(which(tool, toolchain)).toOption.exists(os.exists)

  def validate(): Unit =
    val missing = Seq("cargo", "rustc", "rustup").filterNot(t => hasTool(t))
    if missing.nonEmpty then
      throw CargoError(
        s"missing required tools: ${missing.mkString(", ")}",
        127, "", "",
        command = missing, cwd = Some(root),
      )

  def requireToolchain(toolchain: String): Unit =
    val installed = installedToolchains().exists { line =>
      line.split("\\s+").headOption.contains(toolchain)
    }
    if !installed then
      log.warn(s"requireToolchain: $toolchain missing, installing")
      installToolchain(toolchain)

  def requireTarget(target: String, toolchain: Option[String] = None): Unit =
    if !installedTargets(toolchain).contains(target) then
      log.warn(s"requireTarget: $target missing, adding")
      addTarget(target, toolchain)

  def requireComponent(toolchain: String, component: String): Unit =
    if !installedComponents(Some(toolchain)).exists(_.startsWith(component)) then
      log.warn(s"requireComponent: $component missing @ $toolchain, installing")
      installComponent(toolchain, component)

  // ── rustc introspection (still rustup-mediated for sysroot/print) ─

  /** Sysroot path for the active (or given) toolchain. */
  def rustcSysroot(toolchain: Option[String] = None): os.Path =
    val r = toolchain match
      case Some(tc) => proc.exec(Seq("rustup", "run", tc, "rustc", "--print", "sysroot"))
      case None     => proc.exec(Seq("rustc", "--print", "sysroot"))
    os.Path(java.nio.file.Path.of(r.out.text().trim))

  /** Generic `rustc --print <what>`. */
  def rustcPrint(what: String, toolchain: Option[String] = None): String =
    val r = toolchain match
      case Some(tc) => proc.exec(Seq("rustup", "run", tc, "rustc", "--print", what))
      case None     => proc.exec(Seq("rustc", "--print", what))
    r.out.text().trim

  /** All targets `rustc` knows about (much larger than `rustup target list`). */
  def rustcTargetList(): List[String] =
    rustcPrint("target-list").linesIterator.map(_.trim).filter(_.nonEmpty).toList

  /** Host triple, e.g. "x86_64-unknown-linux-gnu". */
  def hostTriple(): String =
    Try(rustcPrint("host-tuple")).toOption
      .filter(_.nonEmpty)
      .getOrElse(rustcTargetList().headOption.getOrElse(""))
