// project/src/Cargo.scala
package rustapi

/**
 * Miscellaneous cargo verbs: fetch/publish/install/vendor/tree/outdated/
 * login/etc., plus doc/bench/fmt/rustfmt and the raw spawn escape hatches.
 *
 * Holds only Proc, Metadata, root.
 */
final class Cargo(
    val proc: Proc,
    val metadata: Metadata,
    val root: os.Path,
):

  private def log = proc.ctx.log

  // ── fetch / lock / package / publish ──────────────────────────────

  def fetch(): CommandOutput =
    log.info("fetch: downloading dependencies")
    proc.out(Seq("cargo", "fetch"))

  def generateLockfile(): CommandOutput =
    log.info("generateLockfile")
    val r = proc.out(Seq("cargo", "generate-lockfile"))
    if r.success then metadata.invalidate()
    r

  def packageProject(allowDirty: Boolean = false, list: Boolean = false): CommandOutput =
    log.info("packageProject")
    proc.out(Seq("cargo", "package") ++
      (if allowDirty then Seq("--allow-dirty") else Nil) ++
      (if list then Seq("--list") else Nil))

  def publish(
      dryRun: Boolean = true,
      allowDirty: Boolean = false,
      token: Option[String] = None,
  ): CommandOutput =
    log.info(s"publish: $root (dryRun=$dryRun)")
    val args = Seq("cargo", "publish") ++
      (if dryRun then Seq("--dry-run") else Nil) ++
      (if allowDirty then Seq("--allow-dirty") else Nil) ++
      token.map(t => Seq("--token", t)).getOrElse(Nil)
    log.info(s"publish (dryRun=$dryRun)")
    proc.out(args)

  // ── install / uninstall ───────────────────────────────────────────

  def install(
      crateSpec: String,
      version: Option[String] = None,
      force: Boolean = false,
      rootDir: Option[os.Path] = None,
      locked: Boolean = false,
      bin: Option[String] = None,
  ): CommandOutput =
    val spec = version.fold(crateSpec)(v => s"$crateSpec@$v")
    log.info(s"install: $spec force=$force locked=$locked")
    proc.out(Seq("cargo", "install", spec) ++
      (if force then Seq("--force") else Nil) ++
      rootDir.map(r => Seq("--root", r.toString)).getOrElse(Nil) ++
      (if locked then Seq("--locked") else Nil) ++
      bin.map(b => Seq("--bin", b)).getOrElse(Nil))

  def uninstall(name: String, rootDir: Option[os.Path] = None): CommandOutput =
    log.info(s"uninstall: $name")
    proc.out(Seq("cargo", "uninstall", name) ++
      rootDir.map(r => Seq("--root", r.toString)).getOrElse(Nil))

  // ── registry ──────────────────────────────────────────────────────

  def search(query: String, limit: Int = 10): CommandOutput =
    proc.out(Seq("cargo", "search", query, "--limit", limit.toString))

  def login(tokenFile: Option[os.Path] = None): CommandOutput =
    proc.out(Seq("cargo", "login") ++
      tokenFile.map(f => Seq("--token", os.read(f).trim)).getOrElse(Nil))

  def logout(): CommandOutput =
    proc.out(Seq("cargo", "logout"))

  def yank(crate: String, version: String, undo: Boolean = false): CommandOutput =
    proc.out(Seq("cargo", "yank", s"$crate@$version") ++
      (if undo then Seq("--undo") else Nil))

  def ownerList(crate: String): CommandOutput =
    proc.out(Seq("cargo", "owner", "--list", crate))

  def ownerAdd(crate: String, login: String): CommandOutput =
    proc.out(Seq("cargo", "owner", "--add", login, crate))

  def ownerRemove(crate: String, login: String): CommandOutput =
    proc.out(Seq("cargo", "owner", "--remove", login, crate))

  // ── introspection ─────────────────────────────────────────────────

  def locateProject(workspace: Boolean = false): os.Path =
    val r = proc.exec(Seq("cargo", "locate-project", "--message-format", "plain") ++
      (if workspace then Seq("--workspace") else Nil))
    if r.exitCode == 0 then os.Path(java.nio.file.Path.of(r.out.text().trim))
    else root / "Cargo.toml"

  def pkgid(spec: Option[String] = None): String =
    proc.exec(Seq("cargo", "pkgid") ++ spec.toSeq).out.text().trim

  def vendor(dir: os.Path, noDelete: Boolean = false): CommandOutput =
    log.info(s"vendor: → $dir (noDelete=$noDelete)")
    proc.out(Seq("cargo", "vendor", dir.toString) ++
      (if noDelete then Seq("--no-delete") else Nil))

  def tree(offline: Boolean = false): String =
    proc.exec(Seq("cargo", "tree") ++
      (if offline then Seq("--offline") else Nil)).out.text()

  def outdated(): String =
    val r = proc.exec(Seq("cargo", "outdated", "--format", "json"))
    if r.exitCode == 0 then r.out.text() else r.err.text()

  // ── versions ──────────────────────────────────────────────────────

  def cargoVersion(): String = proc.exec(Seq("cargo", "--version")).out.text().trim
  def rustcVersion(): String = proc.exec(Seq("rustc", "--version")).out.text().trim

  // ── doc ───────────────────────────────────────────────────────────

  def doc(open: Boolean = false, noDeps: Boolean = true): CommandOutput =
    log.info(s"doc: open=$open noDeps=$noDeps")
    proc.out(Seq("cargo", "doc") ++
      (if open then Seq("--open") else Nil) ++
      (if noDeps then Seq("--no-deps") else Nil))

  def docWorkspace(open: Boolean = false): CommandOutput =
    proc.out(Seq("cargo", "doc", "--workspace") ++
      (if open then Seq("--open") else Nil))

  def docPrivate(open: Boolean = false): CommandOutput =
    proc.out(Seq("cargo", "doc", "--document-private-items") ++
      (if open then Seq("--open") else Nil))

  def docDeps(open: Boolean = false): CommandOutput =
    proc.out(Seq("cargo", "doc") ++
      (if open then Seq("--open") else Nil))

  // ── bench ─────────────────────────────────────────────────────────

  def bench(filter: Option[String] = None): CommandOutput =
    proc.out(Seq("cargo", "bench") ++ filter.toSeq)

  // ── fmt / rustfmt ─────────────────────────────────────────────────

  def fmt(checkOnly: Boolean = true): CommandOutput =
    val args = Seq("cargo", "fmt", "--all") ++
      (if checkOnly then Seq("--check") else Nil)
    log.debug(s"fmt: ${args.mkString(" ")} @ $root")
    val r = proc.runRaw(args, cwd = root)
    if checkOnly then log.debug(s"fmt: ${args.mkString(" ")} @ $root")
    else log.info(Render.verb("Formatting", root.toString))
    if !checkOnly && !r.success then
      throw CargoError(
        message  = s"cargo fmt failed in $root",
        exitCode = r.exitCode,
        stdout   = r.stdout,
        stderr   = r.stderr,
        command  = args,
        cwd      = Some(root),
      )
    r

  def fmtAll(): CommandOutput = proc.out(Seq("cargo", "fmt", "--all"))

  def fmtCheckAll(): CommandOutput = proc.out(Seq("cargo", "fmt", "--all", "--check"))

  def rustfmt(file: os.Path, check: Boolean = false, edition: String = "2021"): CommandOutput =
    proc.out(Seq("rustfmt", "--edition", edition) ++
      (if check then Seq("--check") else Nil) ++
      Seq(file.toString))

  // ── spawns ────────────────────────────────────────────────────────

  def spawnFmt(checkOnly: Boolean = false): os.SubProcess =
    val args = Seq("cargo", "fmt") ++ (if checkOnly then Seq("--check") else Nil)
    proc.spawn(args, cwd = proc.ctx.cwd)

  /** Escape hatch: stream any command. */
  def spawnRaw(
      args: Seq[String],
      cwdOverride: Option[os.Path] = None,
      env: Map[String, String] = Map.empty,
  ): os.SubProcess =
    proc.spawn(args, cwd = cwdOverride.getOrElse(proc.ctx.cwd), env = env)
