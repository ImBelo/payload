// src/main/scala/rustapi/RustProjectApi.scala
package rustapi

import scala.util.{Try, Success, Failure}
import scala.concurrent.duration.Duration

import Parser.*

final class RustProjectApi private (
    val project: RustProject,
    val ctx: Context,
):
  
  val proc = Proc(ctx)

  /** Domain sub-APIs. Public so callers can bypass the facade delegates
    * (e.g. `api.deps.addDependency(...)`) without keeping the ~120 one-liners
    * on `RustProjectApi` forever. Delegates still exist for compatibility. */
  val meta: Metadata = Metadata(proc, project.root, project.manifest)
  val manifestOps: Manifest = Manifest(proc, meta, project.root)
  val deps:     Deps     = Deps(proc, meta, manifestOps, project.root, project.name)
  private val build_   = Build(proc, meta, project.root)
  private val test_    = Test(proc, () => meta.workspaceRoot())
  private val run_     = Run(proc, meta, project)
  private val tc_      = Toolchain(proc, project.root)
  private val rustc_   = Rustc(proc, project.root)
  private val cargo_   = Cargo(proc, meta, project.root)

  val ffi: SaferFfi = SaferFfi(
    proc, meta, manifestOps, deps, build_, cargo_, rustc_, project.root, project.name
  )

  val jextract: Jextract = Jextract(proc, project.root)

  // ── accessors ──────────────────────────────────────────────────────
  def cwd: os.Path                       = ctx.cwd
  def log: Log                           = ctx.log
  def root: os.Path                      = project.root
  def manifest: os.Path                  = project.manifest
  def environments(): Map[String, String] = ctx.env0

  // ── with-variants ──────────────────────────────────────────────────
  def withEnv(e: Map[String, String])    = new RustProjectApi(project, ctx.withEnv(e))
  def withTimeout(t: Duration)           = new RustProjectApi(project, ctx.withTimeout(t))
  def withCheck(c: Boolean)              = new RustProjectApi(project, ctx.withCheck(c))
  def withWorkingDir(d: os.Path)         = new RustProjectApi(project, ctx.withCwd(d))
  def withLog(l: Log)                    = new RustProjectApi(project, ctx.withLog(l))

  // ── metadata ───────────────────────────────────────────────────────
  def metadata(): ujson.Value                       = meta.apply()
  def refreshMetadata(): ujson.Value                = meta.refresh()
  def packageName(): Option[String]                 = meta.packageName()
  def packages(): List[ujson.Value]                 = meta.packages()
  def packageById(id: String): Option[ujson.Value]  = meta.packageById(id)
  def packageVersion(): Option[String]              = meta.packageVersion()
  def workspaceMemberIds(): Set[String]             = meta.workspaceMemberIds()
  def workspaceMembers(): List[os.Path]             = meta.workspaceMembers()
  def workspaceRoot(): os.Path                      = meta.workspaceRoot()
  def targetDirFromMetadata(): os.Path              = meta.targetDirFromMetadata()
  def dependencies(): Seq[DependencyInfo]           = meta.dependencies()
  def dependencyNames(): Set[String]                = meta.dependencyNames()
  def dependenciesWithFeatures(feature: String): Seq[String] =
    meta.dependenciesWithFeatures(feature)

  // ── manifest ───────────────────────────────────────────────────────
  def readManifest(): String                       = manifestOps.readManifest()
  def writeManifest(text: String): Unit            = manifestOps.writeManifest(text)
  def setEdition(edition: String): Unit            = manifestOps.setEdition(edition)
  def setPackageVersion(v: String): Unit           = manifestOps.setPackageVersion(v)
  def setDescription(desc: String): Unit           = manifestOps.setDescription(desc)
  def setLicense(license: String): Unit            = manifestOps.setLicense(license)
  def setRepository(url: String): Unit             = manifestOps.setRepository(url)
  def setAuthors(authors: Seq[String]): Unit       = manifestOps.setAuthors(authors)
  def addBin(name: String, path: String): Unit     = manifestOps.addBin(name, path)
  def addExample(name: String, path: String): Unit = manifestOps.addExample(name, path)
  def addTest(name: String, path: String): Unit    = manifestOps.addTest(name, path)
  def addBench(name: String, path: String): Unit   = manifestOps.addBench(name, path)
  def addFeature(feature: String, enable: Boolean = true): Unit = manifestOps.addFeature(feature, enable)
  def removeFeature(feature: String): Unit         = manifestOps.removeFeature(feature)
  def listFeatures(): List[(String, Seq[String])]  = manifestOps.listFeatures()
  def defaultFeatures(): Seq[String]               = manifestOps.defaultFeatures()
  def hasFeature(feature: String): Boolean         = manifestOps.hasFeature(feature)
  def setDefaultFeatures(fs: Seq[String]): Unit    = manifestOps.setDefaultFeatures(fs)
  def readConfig(): Option[String]                 = manifestOps.readConfig()
  def writeConfig(text: String): Unit              = manifestOps.writeConfig(text)
  def readLockfile(): Option[String]               = manifestOps.readLockfile()
  def hasLockfile: Boolean                         = manifestOps.hasLockfile

  // ── deps ───────────────────────────────────────────────────────────
  def addDependency(d: Dep): Unit                  = deps.addDependency(d)
  def addDevDependency(d: Dep): Unit               = deps.addDevDependency(d)
  def addBuildDependency(d: Dep): Unit             = deps.addBuildDependency(d)
  def addDependency(spec: String): Unit            = deps.addDependency(spec)
  def addDevDependency(spec: String): Unit         = deps.addDevDependency(spec)
  def addBuildDependency(spec: String): Unit       = deps.addBuildDependency(spec)
  def addDependency(name: String, version: String, features: Seq[String] = Nil,
                    optional: Boolean = false, defaultFeatures: Boolean = true,
                    path: Option[os.Path] = None, git: Option[String] = None,
                    branch: Option[String] = None, rev: Option[String] = None,
                    tag: Option[String] = None): Unit =
    deps.addDependency(name, version, features, optional, defaultFeatures,
                       path, git, branch, rev, tag)
  def addDevDependency(name: String, version: String, features: Seq[String] = Nil): Unit =
    deps.addDevDependency(name, version, features)
  def addBuildDependency(name: String, version: String, features: Seq[String] = Nil): Unit =
    deps.addBuildDependency(name, version, features)
  def addTargetDependency(target: String, name: String, version: String,
                          kind: String = "normal"): Unit =
    deps.addTargetDependency(target, name, version, kind)
  def removeDependency(name: String): Unit         = deps.removeDependency(name)
  def removeDevDependency(name: String): Unit      = deps.removeDevDependency(name)
  def removeBuildDependency(name: String): Unit    = deps.removeBuildDependency(name)
  def update(): Unit                               = deps.update()

  // ── build ──────────────────────────────────────────────────────────
  def build(release: Boolean = false, target: Option[String] = None,
            features: Seq[String] = Nil, allFeatures: Boolean = false,
            locked: Boolean = false, offline: Boolean = false,
            verbose: Boolean = false): BuildResult =
    build_.build(release, target, features, allFeatures, locked, offline, verbose)
  def buildFull(release: Boolean = false, target: Option[String] = None,
                features: Seq[String] = Nil, allFeatures: Boolean = false,
                locked: Boolean = false, offline: Boolean = false): BuildResult =
    build_.buildFull(release, target, features, allFeatures, locked, offline)
  def check(allTargets: Boolean = false, allFeatures: Boolean = false,
            features: Seq[String] = Nil): CheckResult =
    build_.check(allTargets, allFeatures, features)
  def clippy(allTargets: Boolean = false, denyWarnings: Boolean = false,
             fix: Boolean = false): CheckResult =
    build_.clippy(allTargets, denyWarnings, fix)
  def clippyWorkspace(allTargets: Boolean = false,
                      denyWarnings: Boolean = false): CheckResult =
    build_.clippyWorkspace(allTargets, denyWarnings)
  def fix(allowDirty: Boolean = false): CommandOutput = build_.fix(allowDirty)
  def clean(): CommandOutput                       = build_.clean()
  def clean(packageName: Option[String] = None, release: Boolean = false,
            profile: Option[String] = None, target: Option[String] = None): CommandOutput =
    build_.clean(packageName, release, profile, target)
  def cleanPackage(name: String): CommandOutput    = build_.cleanPackage(name)
  def checkManifest(): CheckResult                 = build_.checkManifest()
  def spawnBuild(release: Boolean = false, features: Seq[String] = Nil): os.SubProcess =
    build_.spawnBuild(release, features)
  def spawnCheck(allTargets: Boolean = false, allFeatures: Boolean = false,
                 features: Seq[String] = Nil): os.SubProcess =
    build_.spawnCheck(allTargets, allFeatures, features)
  def spawnClippy(allTargets: Boolean = false, denyWarnings: Boolean = false): os.SubProcess =
    build_.spawnClippy(allTargets, denyWarnings)

  // ── test ───────────────────────────────────────────────────────────
  def test(filter: Option[String] = None, noRun: Boolean = false,
           release: Boolean = false, threads: Option[Int] = None,
           verbose: Boolean = false): TestResult =
    test_.test(filter, noRun, release, threads, verbose)
  def testLib(release: Boolean = false, nocapture: Boolean = false): TestResult =
    test_.testLib(release, nocapture)
  def testBin(name: String, release: Boolean = false, nocapture: Boolean = false): TestResult =
    test_.testBin(name, release, nocapture)
  def testExample(name: String, nocapture: Boolean = false): TestResult =
    test_.testExample(name, nocapture)
  def testDoc(release: Boolean = false): TestResult = test_.testDoc(release)
  def testAll(nocapture: Boolean = false, release: Boolean = false): TestResult =
    test_.testAll(nocapture, release)
  def testNoDefaultFeatures(filter: Option[String] = None): TestResult =
    test_.testNoDefaultFeatures(filter)
  def testJson(filter: Option[String] = None, release: Boolean = false,
               nocapture: Boolean = false): (TestResult, List[TestEvent]) =
    test_.testJson(filter, release, nocapture)
  def nextest(filter: Option[String] = None): TestResult = test_.nextest(filter)
  def spawnTest(filter: Option[String] = None, noRun: Boolean = false,
                release: Boolean = false): os.SubProcess =
    test_.spawnTest(filter, noRun, release)

  // ── run ────────────────────────────────────────────────────────────
  def run(args: Seq[String] = Nil, release: Boolean = false,
          features: Seq[String] = Nil, allFeatures: Boolean = false,
          noDefaultFeatures: Boolean = false, bin: Option[String] = None,
          packageName: Option[String] = None,
          env: Map[String, String] = ctx.env0): CommandOutput =
    run_.run(args, release, features, allFeatures, noDefaultFeatures, bin, packageName, env)
  def runExample(name: String, args: Seq[String] = Nil,
                 release: Boolean = false): CommandOutput =
    run_.runExample(name, args, release)
  def runBinary(path: os.Path, args: Seq[String] = Nil,
                env: Map[String, String] = Map.empty,
                cwdOverride: Option[os.Path] = None): CommandOutput =
    run_.runBinary(path, args, env, cwdOverride)
  def runArtifact(name: String, args: Seq[String] = Nil, release: Boolean = false,
                  env: Map[String, String] = Map.empty): CommandOutput =
    run_.runArtifact(name, args, release, env)
  def spawnRun(args: Seq[String] = Nil, release: Boolean = false,
               features: Seq[String] = Nil, bin: Option[String] = None,
               env: Map[String, String] = Map.empty): os.SubProcess =
    run_.spawnRun(args, release, features, bin, env)
  def spawnBinary(path: os.Path, args: Seq[String] = Nil,
                  env: Map[String, String] = Map.empty): os.SubProcess =
    run_.spawnBinary(path, args, env)

  // ── toolchain ──────────────────────────────────────────────────────
  def rustupVersion(): String                      = tc_.rustupVersion()
  def activeToolchain(): String                    = tc_.activeToolchain()
  def installedToolchains(): List[String]          = tc_.installedToolchains()
  def installToolchain(toolchain: String): Unit    = tc_.installToolchain(toolchain)
  def uninstallToolchain(toolchain: String): Unit  = tc_.uninstallToolchain(toolchain)
  def setDefaultToolchain(toolchain: String): Unit = tc_.setDefaultToolchain(toolchain)
  def unsetOverride(path: os.Path = project.root): Unit = tc_.unsetOverride(path)
  def installedComponents(toolchain: Option[String] = None): List[String] =
    tc_.installedComponents(toolchain)
  def installComponent(toolchain: String, component: String): Unit =
    tc_.installComponent(toolchain, component)
  def removeComponent(toolchain: String, component: String): Unit =
    tc_.removeComponent(toolchain, component)
  def availableTargets(toolchain: Option[String] = None): List[String] =
    tc_.availableTargets(toolchain)
  def installedTargets(toolchain: Option[String] = None): List[String] =
    tc_.installedTargets(toolchain)
  def addTarget(target: String, toolchain: Option[String] = None): Unit =
    tc_.addTarget(target, toolchain)
  def removeTarget(target: String, toolchain: Option[String] = None): Unit =
    tc_.removeTarget(target, toolchain)
  def overrideToolchain(toolchain: String, path: os.Path = project.root): Unit =
    tc_.overrideToolchain(toolchain, path)
  def defaultToolchain(): String                   = tc_.defaultToolchain()
  def which(tool: String, toolchain: Option[String] = None): os.Path =
    tc_.which(tool, toolchain)
  def rustupUpdate(toolchain: Option[String] = None): CommandOutput =
    tc_.rustupUpdate(toolchain)
  def rustupCheck(): CommandOutput                 = tc_.rustupCheck()
  def rustupSelfUpdate(): CommandOutput            = tc_.rustupSelfUpdate()
  def rustupSelfUninstall(): CommandOutput         = tc_.rustupSelfUninstall()
  def rustupDoc(topic: Option[String] = None, book: Boolean = false): CommandOutput =
    tc_.rustupDoc(topic, book)
  def runWithToolchain(toolchain: String, cmd: Seq[String],
                       cwdOverride: Option[os.Path] = None,
                       env: Map[String, String] = Map.empty): CommandOutput =
    tc_.runWithToolchain(toolchain, cmd, cwdOverride, env)
  def hasTool(tool: String, toolchain: Option[String] = None): Boolean =
    tc_.hasTool(tool, toolchain)
  def validate(): Unit                             = tc_.validate()
  def requireToolchain(toolchain: String): Unit    = tc_.requireToolchain(toolchain)
  def requireTarget(target: String, toolchain: Option[String] = None): Unit =
    tc_.requireTarget(target, toolchain)
  def requireComponent(toolchain: String, component: String): Unit =
    tc_.requireComponent(toolchain, component)
  def rustcSysroot(toolchain: Option[String] = None): os.Path =
    tc_.rustcSysroot(toolchain)
  def rustcPrint(what: String, toolchain: Option[String] = None): String =
    tc_.rustcPrint(what, toolchain)
  def rustcTargetList(): List[String]              = tc_.rustcTargetList()
  def hostTriple(): String                         = tc_.hostTriple()

  // ── rustc ──────────────────────────────────────────────────────────
  def rustcCheck(file: os.Path): CheckResult       = rustc_.rustcCheck(file)
  def rustcCompile(file: os.Path, outDir: os.Path, edition: String = "2021",
                   crateType: String = "bin", optLevel: Option[String] = None,
                   extraArgs: Seq[String] = Nil): BuildResult =
    rustc_.rustcCompile(file, outDir, edition, crateType, optLevel, extraArgs)
  def rustcExplain(errorCode: String): String      = rustc_.rustcExplain(errorCode)
  def lints(rustcArgs: Seq[String] = Nil): String  = rustc_.lints(rustcArgs)
  def rustcEmit(file: os.Path, kinds: Seq[String] = Seq("metadata"),
                crateType: String = "lib", edition: String = "2021",
                outDir: Option[os.Path] = None,
                extraArgs: Seq[String] = Nil): CommandOutput =
    rustc_.rustcEmit(file, kinds, crateType, edition, outDir, extraArgs)
  def rustcTest(file: os.Path, outDir: Option[os.Path] = None,
                edition: String = "2021", run: Boolean = false,
                extraArgs: Seq[String] = Nil): CommandOutput =
    rustc_.rustcTest(file, outDir, edition, run, extraArgs)

  // ── cargo ──────────────────────────────────────────────────────────
  def fetch(): CommandOutput                       = cargo_.fetch()
  def generateLockfile(): CommandOutput            = cargo_.generateLockfile()
  def packageProject(allowDirty: Boolean = false, list: Boolean = false): CommandOutput =
    cargo_.packageProject(allowDirty, list)
  def publish(dryRun: Boolean = true, allowDirty: Boolean = false,
              token: Option[String] = None): CommandOutput =
    cargo_.publish(dryRun, allowDirty, token)
  def install(crateSpec: String, version: Option[String] = None, force: Boolean = false,
              root: Option[os.Path] = None, locked: Boolean = false,
              bin: Option[String] = None): CommandOutput =
    cargo_.install(crateSpec, version, force, root, locked, bin)
  def uninstall(name: String, root: Option[os.Path] = None): CommandOutput =
    cargo_.uninstall(name, root)
  def search(query: String, limit: Int = 10): CommandOutput = cargo_.search(query, limit)
  def login(tokenFile: Option[os.Path] = None): CommandOutput = cargo_.login(tokenFile)
  def logout(): CommandOutput                      = cargo_.logout()
  def yank(crate: String, version: String, undo: Boolean = false): CommandOutput =
    cargo_.yank(crate, version, undo)
  def ownerList(crate: String): CommandOutput      = cargo_.ownerList(crate)
  def ownerAdd(crate: String, login: String): CommandOutput = cargo_.ownerAdd(crate, login)
  def ownerRemove(crate: String, login: String): CommandOutput = cargo_.ownerRemove(crate, login)
  def locateProject(workspace: Boolean = false): os.Path = cargo_.locateProject(workspace)
  def pkgid(spec: Option[String] = None): String    = cargo_.pkgid(spec)
  def vendor(dir: os.Path, noDelete: Boolean = false): CommandOutput =
    cargo_.vendor(dir, noDelete)
  def tree(offline: Boolean = false): String       = cargo_.tree(offline)
  def outdated(): String                           = cargo_.outdated()
  def cargoVersion(): String                       = cargo_.cargoVersion()
  def rustcVersion(): String                       = cargo_.rustcVersion()
  def doc(open: Boolean = false, noDeps: Boolean = true): CommandOutput =
    cargo_.doc(open, noDeps)
  def docWorkspace(open: Boolean = false): CommandOutput = cargo_.docWorkspace(open)
  def docPrivate(open: Boolean = false): CommandOutput   = cargo_.docPrivate(open)
  def docDeps(open: Boolean = false): CommandOutput      = cargo_.docDeps(open)
  def bench(filter: Option[String] = None): CommandOutput = cargo_.bench(filter)
  def fmt(checkOnly: Boolean = true): CommandOutput = cargo_.fmt(checkOnly)
  def fmtAll(): CommandOutput                      = cargo_.fmtAll()
  def fmtCheckAll(): CommandOutput                 = cargo_.fmtCheckAll()
  def rustfmt(file: os.Path, check: Boolean = false, edition: String = "2021"): CommandOutput =
    cargo_.rustfmt(file, check, edition)
  def spawnFmt(checkOnly: Boolean = false): os.SubProcess = cargo_.spawnFmt(checkOnly)
  def spawnRaw(args: Seq[String], cwdOverride: Option[os.Path] = None,
               env: Map[String, String] = Map.empty): os.SubProcess =
    cargo_.spawnRaw(args, cwdOverride, env)

  // ── composition helpers (kept in the facade) ───────────────────────
  def setPackage(s: PackageSettings): Unit =
    s.edition.foreach(setEdition)
    s.version.foreach(setPackageVersion)
    s.description.foreach(setDescription)
    s.license.foreach(setLicense)
    s.repository.foreach(setRepository)
    s.authors.foreach(setAuthors)

  def configure(c: PackageConfig): Unit =
    log.debug(s"configure ${project.manifest}")
    setPackage(c.settings)
    c.deps match
      case seq : Seq[Dep] => seq.foreach(addDependency)
      case dep : Dep      => addDependency(dep)
    c.devDeps match
      case seq : Seq[Dep] => seq.foreach(addDevDependency)
      case dep : Dep      => addDevDependency(dep)
    c.buildDeps match
      case seq : Seq[Dep] => seq.foreach(addBuildDependency)
      case dep : Dep      => addBuildDependency(dep)
    log.debug("configure: done")

  // ── scaffolding ────────────────────────────────────────────────────
  private def scaffold(parent: os.Path, name: String, kind: String): RustProject =
    val dest = parent / name
    if os.exists(dest / "Cargo.toml") then
      log.debug(s"scaffold $kind $name: already exists at $dest")
      RustProject(dest)
    else if os.exists(dest) && os.list(dest).nonEmpty then
      log.debug(s"scaffold $kind $name: $dest exists and is not a cargo project")
      throw CargoError(s"$dest exists and is not a cargo project", 101, "", "",
        cwd = Some(dest))
    else
      log.debug(s"scaffold $kind $name at $dest")
      proc.runChecked(Seq("cargo", "new", kind, name), cwd = parent)
      log.debug(s"  → created ${dest / "Cargo.toml"}")
      RustProject(dest)

  def newLibrary(name: String, parent: os.Path = project.root): RustProjectApi =
    val crate = scaffold(parent, name, "--lib")
    ensureWorkspaceMember(parent, name)
    new RustProjectApi(crate, ctx.withCwd(crate.root))

  def newBinary(name: String, parent: os.Path = project.root): RustProjectApi =
    val crate = scaffold(parent, name, "--bin")
    ensureWorkspaceMember(parent, name)
    new RustProjectApi(crate, ctx.withCwd(crate.root))

  private def memberNamesFromToml(toml: String): Seq[String] =
    import rustapi.toml.Toml
    Toml.entriesIn(toml, "workspace")
      .get("members")
      .map(parseTomlArray)
      .getOrElse(Nil)

  private def rewriteMembers(toml: String, members: Seq[String]): String =
    val list = members.map(m => s""""$m"""").mkString(", ")
    toml.replaceFirst("""(?m)^(\s*members\s*=\s*)\[[^\]]*\]""", s"""$$1[$list]""")

  private def ensureWorkspaceMember(parent: os.Path, name: String): Unit =
    val wsManifest = parent / "Cargo.toml"
    if !os.exists(wsManifest) then
      os.write(wsManifest,
        s"""[workspace]
           |members = ["$name"]
           |resolver = "2"
           |""".stripMargin)
      log.debug(s"  → created $wsManifest with members = [\"$name\"]")
      meta.invalidate()
    else
      val toml = os.read(wsManifest)
      if toml.contains("[workspace]") then
        val existing = memberNamesFromToml(toml)
        if !existing.contains(name) then
          os.write.over(wsManifest, rewriteMembers(toml, existing :+ name))
          log.debug(s"  → added $name to $wsManifest members")
          meta.invalidate()

  def newWorkspace(name: String, parent: os.Path): RustProjectApi =
    val dest = parent / name
    if os.exists(dest / "Cargo.toml") then
      log.info(s"newWorkspace $name: already exists at $dest")
      new RustProjectApi(RustProject(dest), ctx.withCwd(dest))
    else
      log.info(s"newWorkspace $name at $dest")
      os.makeDir.all(dest)
      // 1. create the member crate
      proc.runChecked(Seq("cargo", "new", "--lib", "member"), cwd = dest)
      // 2. write the workspace root *without* touching member/Cargo.toml
      val wsManifest = dest / "Cargo.toml"
      if os.exists(wsManifest) then
        log.info(s"  → workspace root already present at $wsManifest")
      else
        os.write(wsManifest,
          s"""[workspace]
             |members = ["member"]
             |resolver = "2"
             |""".stripMargin)
        log.info(s"  → workspace root $wsManifest (members: member)")
        meta.invalidate()
      new RustProjectApi(RustProject(dest), ctx.withCwd(dest))

  def initLibrary(dir: os.Path): RustProject =
    if os.exists(dir / "Cargo.toml") then
      log.info(s"initLibrary $dir: already a cargo project")
      RustProject(dir)
    else
      log.info(s"initLibrary $dir")
      proc.runChecked(Seq("cargo", "init", "--lib"), cwd = dir)
      log.info(s"  → created ${dir / "Cargo.toml"}")
      RustProject(dir)

  def initBinary(dir: os.Path): RustProject =
    if os.exists(dir / "Cargo.toml") then
      log.info(s"initBinary $dir: already a cargo project")
      RustProject(dir)
    else
      log.info(s"initBinary $dir")
      proc.runChecked(Seq("cargo", "init", "--bin"), cwd = dir)
      log.info(s"  → created ${dir / "Cargo.toml"}")
      RustProject(dir)


object RustProjectApi:
  def apply(project: RustProject): RustProjectApi =
    new RustProjectApi(project, Context(project.root))

  /**
   * Run `f`, converting a `CargoError` into `Left`. Any other `Throwable`
   * propagates unchanged so programming bugs (NPE, ClassCastException,
   * StackOverflowError) are not masked as cargo failures.
   *
   * NOTE: this is a behavior change from the previous implementation, which
   * wrapped every `Throwable` in a synthetic `CargoError` with exit -1.
   */
  def safe[A](f: => A): Either[CargoError, A] =
    try Right(f)
    catch
      case e: CargoError => Left(e)
