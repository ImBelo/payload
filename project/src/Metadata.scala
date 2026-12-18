// project/src/Metadata.scala
package rustapi

/**
 * The only class that runs `cargo metadata` and the only class that caches
 * its result.
 *
 * Every write to Cargo.toml (see Manifest.write in step 4) must call
 * `invalidate()` so the next `apply()` re-fetches.
 */
final class Metadata(
    val proc: Proc,
    val root: os.Path,
    val manifest: os.Path,
):

  @volatile private var cache: Option[ujson.Value] = None

  private def fetch(): ujson.Value =
    proc.ctx.log.trace("metadata: fetching (cargo metadata)")
    ujson.read(
      proc.runChecked(
        Seq("cargo", "metadata", "--format-version", "1", "--no-deps"),
        cwd = root,
      ).out.text()
    )

  /** Get (cached) metadata. */
  def apply(): ujson.Value =
    cache.getOrElse {
      val j = fetch()
      cache = Some(j)
      j
    }

  /** Force re-read; use after any external Cargo.toml mutation. */
  def refresh(): ujson.Value =
    proc.ctx.log.trace("metadata: force refresh")
    val j = fetch()
    cache = Some(j)
    j

  /** Drop the cache. Called by Manifest.write and by mutating cargo verbs. */
  def invalidate(): Unit =
    proc.ctx.log.trace("metadata: cache invalidated")
    cache = None

  // ── current package resolution ──────────────────────────────────────

  def currentPackage(): Option[ujson.Value] =
    val target = manifest.toString
    packages().find(p =>
      p.obj.get("manifest_path").flatMap(_.strOpt).contains(target)
    )

  def packageName(): Option[String] =
    currentPackage().flatMap(_.obj.get("name")).flatMap(_.strOpt)

  def packages(): List[ujson.Value] =
    this().obj.get("packages").flatMap(_.arrOpt).map(_.toList).getOrElse(Nil)

  def packageById(id: String): Option[ujson.Value] =
    packages().find(_.obj.get("id").flatMap(_.strOpt).contains(id))

  def packageVersion(): Option[String] =
    currentPackage().flatMap(_.obj.get("version")).flatMap(_.strOpt)

  // ── workspace helpers ───────────────────────────────────────────────

  def workspaceMemberIds(): Set[String] =
    this().obj.get("workspace_members").flatMap(_.arrOpt)
      .map(_.toList.flatMap(_.strOpt).toSet).getOrElse(Set.empty)

  def workspaceMembers(): List[os.Path] =
    workspaceMemberIds().toList.map { id =>
      val p = id.stripPrefix("path+file://").takeWhile(_ != '#')
      os.Path(java.nio.file.Path.of(p))
    }

  def workspaceRoot(): os.Path =
    this().obj.get("workspace_root").flatMap(_.strOpt)
      .map(s => os.Path(java.nio.file.Path.of(s)))
      .getOrElse(root)

  def targetDirFromMetadata(): os.Path =
    this().obj.get("target_directory").flatMap(_.strOpt)
      .map(s => os.Path(java.nio.file.Path.of(s)))
      .getOrElse(root / "target")

  // ── dependency reads ────────────────────────────────────────────────

  /** Public, kind-tagged dependency list from metadata. */
  def dependencies(): Seq[DependencyInfo] =
    currentPackage()
      .flatMap(_.obj.get("dependencies"))
      .flatMap(_.arrOpt)
      .map(_.toList.flatMap { d =>
        for name <- d.obj.get("name").flatMap(_.strOpt)
        yield DependencyInfo(
          name            = name,
          req             = d.obj.get("req").flatMap(_.strOpt).getOrElse(""),
          kind            = d.obj.get("kind").flatMap(_.strOpt).getOrElse("normal"),
          optional        = d.obj.get("optional").flatMap(_.boolOpt).getOrElse(false),
          features        = d.obj.get("features").flatMap(_.arrOpt)
                              .map(_.toList.flatMap(_.strOpt)).getOrElse(Nil),
          defaultFeatures = d.obj.get("uses_default_features").flatMap(_.boolOpt).getOrElse(true),
          target          = d.obj.get("target").flatMap(_.strOpt),
          source          = d.obj.get("source").flatMap(_.strOpt),
        )
      })
      .getOrElse(Nil)

  /** Names only. */
  def dependencyNames(): Set[String] = dependencies().map(_.name).toSet

  /** Kind-tagged membership check (used by Deps.remove*). */
  def hasDep(name: String, kind: String): Boolean =
    dependencies().exists(d => d.name == name && d.kind == kind)

  /** Which dependencies get pulled in when `feature` is enabled. */
  def dependenciesWithFeatures(feature: String): Seq[String] =
    this()
      .obj.get("resolve").flatMap(_.objOpt)
      .flatMap(_.get("nodes")).flatMap(_.arrOpt)
      .map(_.toList)
      .getOrElse(Nil)
      .headOption
      .flatMap(_.obj.get("features")).flatMap(_.arrOpt)
      .map(_.toList.flatMap(_.strOpt))
      .map { all =>
        all.filter(e =>
          e == feature || e.startsWith(s"$feature/") || e.startsWith(s"$feature?"))
           .flatMap(_.split('/').drop(1))
           .distinct
      }
      .getOrElse(Nil)

  /** The kind-agnostic set used by the old private `depNames` (cargo-add pre-check). */
  def depNames(): Set[String] =
    currentPackage()
      .flatMap(_.obj.get("dependencies"))
      .flatMap(_.arrOpt)
      .map(_.toList.flatMap(_.obj.get("name")).flatMap(_.strOpt).toSet)
      .getOrElse(Set.empty)
