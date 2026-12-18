// project/src/Manifest.scala
package rustapi

/**
 * The only class that reads or writes Cargo.toml.
 *
 * Every write goes through `write(text)`, which calls `metadata.invalidate()`.
 * Nothing else in the codebase may `os.write.over` a Cargo.toml.
 *
 * `.cargo/config.toml` writes do NOT invalidate cargo metadata (config is not
 * part of cargo metadata's output), so `writeConfig` deliberately bypasses
 * `write`.
 */
final class Manifest(
    val proc: Proc,
    val metadata: Metadata,
    val root: os.Path,
):

  /** The Cargo.toml this Manifest owns. */
  def manifestPath: os.Path = root / "Cargo.toml"

  // ── core read / write ───────────────────────────────────────────────

  def readManifest(): String =
    if os.exists(manifestPath) then os.read(manifestPath) else ""

  /** The single write path. Invalidates the metadata cache. */
  def writeManifest(text: String): Unit =
    proc.ctx.log.debug(s"manifest: writing $manifestPath")
    os.write.over(manifestPath, text, createFolders = true)
    metadata.invalidate()

  // ── line-based key get / set ────────────────────────────────────────

  def setManifestKey(section: String, key: String, value: String): Unit =
    val text      = readManifest()
    val lines     = text.linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == s"[$section]")
    val newLine   = s"""$key = "$value""""

    def nextSection(from: Int): Int =
      lines.indexWhere(
        l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != s"[$section]",
        from,
      ) match { case -1 => lines.length; case i => i }

    if headerIdx == -1 then
      val sep      = if lines.nonEmpty && lines.last.nonEmpty then Vector("") else Vector.empty
      val appended = lines ++ sep ++ Vector(s"[$section]", newLine)
      writeManifest(appended.mkString("\n") + "\n")
    else
      val end    = nextSection(headerIdx + 1)
      val inside = lines.slice(headerIdx + 1, end)
      val keyRe  = s"""^\\s*$key\\s*=.*$$""".r
      val idx    = inside.indexWhere(l => keyRe.matches(l))
      val patched =
        if idx >= 0 then
          lines.updated(headerIdx + 1 + idx, newLine)
        else
          lines.patch(end, Seq(newLine), 0)
      val newText = patched.mkString("\n") + "\n"
      if newText == readManifest() then
        proc.ctx.log.debug(s"manifest: $section.$key unchanged (no-op)")
      // NOTE: preserve the original double-write behavior for byte-identical
      // output; see the PR description. Follow-up will drop the redundant write.
      writeManifest(patched.mkString("\n") + "\n")

  def getManifestKey(section: String, key: String): Option[String] =
    val lines     = readManifest().linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == s"[$section]")
    if headerIdx == -1 then None
    else
      val end = lines.indexWhere(
        l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != s"[$section]",
        headerIdx + 1,
      ) match { case -1 => lines.length; case i => i }
      val keyRe = s"""^\\s*$key\\s*=\\s*"(.*)"\\s*$$""".r
      lines.slice(headerIdx + 1, end).collectFirst { case keyRe(v) => v }

  // ── [package] setters ───────────────────────────────────────────────

  def setEdition(edition: String): Unit =
    proc.ctx.log.debug(s"manifest: set package.edition = $edition")
    setManifestKey("package", "edition", edition)

  def setPackageVersion(v: String): Unit =
    proc.ctx.log.debug(s"manifest: set package.version = $v")
    setManifestKey("package", "version", v)

  def setDescription(desc: String): Unit =
    proc.ctx.log.debug(s"manifest: set package.description")
    setManifestKey("package", "description", desc)

  def setLicense(license: String): Unit =
    proc.ctx.log.debug(s"manifest: set package.license = $license")
    setManifestKey("package", "license", license)

  def setRepository(url: String): Unit =
    proc.ctx.log.debug(s"manifest: set package.repository = $url")
    setManifestKey("package", "repository", url)

  def setAuthors(authors: Seq[String]): Unit =
    proc.ctx.log.debug(s"manifest: set package.authors (${authors.size})")
    val text      = readManifest()
    val lines     = text.linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == "[package]")
    val arr       = authors.map(a => s""""$a"""").mkString(", ")
    val newLine   = s"authors = [$arr]"

    def nextSection(from: Int): Int =
      lines.indexWhere(
        l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != "[package]",
        from,
      ) match { case -1 => lines.length; case i => i }

    if headerIdx == -1 then
      val sep = if lines.nonEmpty && lines.last.nonEmpty then Vector("") else Vector.empty
      writeManifest((lines ++ sep ++ Vector("[package]", newLine)).mkString("\n") + "\n")
    else
      val end = nextSection(headerIdx + 1)
      val idx = lines.slice(headerIdx + 1, end).indexWhere(_.trim.startsWith("authors"))
      val patched =
        if idx >= 0 then lines.updated(headerIdx + 1 + idx, newLine)
        else lines.patch(end, Seq(newLine), 0)
      writeManifest(patched.mkString("\n") + "\n")

  // ── [[bin]] / [[example]] / [[test]] / [[bench]] ────────────────────

  def addBin(name: String, path: String): Unit =
    proc.ctx.log.info(s"manifest: add [[bin]] $name → $path")
    appendTargetSection("bin", name, path)

  def addExample(name: String, path: String): Unit = appendTargetSection("example", name, path)
  def addTest(name: String, path: String): Unit    = appendTargetSection("test", name, path)
  def addBench(name: String, path: String): Unit   = appendTargetSection("bench", name, path)

  private def appendTargetSection(kind: String, name: String, path: String): Unit =
    val text   = readManifest()
    val marker = s"[[$kind]]"
    val block  = Vector(marker, s"""name = "$name"""", s"""path = "$path"""")
    val lines  = text.linesIterator.toVector
    val present = lines.sliding(3).exists { w =>
      w.headOption.contains(marker) && w.lift(1).exists(_.trim == s"""name = "$name"""")
    }
    if !present then
      val sep = if lines.nonEmpty && lines.last.nonEmpty then Vector("") else Vector.empty
      writeManifest((lines ++ sep ++ block).mkString("\n") + "\n")

  // ── [features] ──────────────────────────────────────────────────────

  private def isFeatureLine(line: String, feature: String): Boolean =
    val t = line.trim
    t.startsWith(s"$feature ") || t.startsWith(s"$feature=") || t == feature

  def addFeature(feature: String, enable: Boolean = true): Unit =
    proc.ctx.log.info(s"manifest: ${if enable then "add" else "remove"} feature $feature")
    val text      = readManifest()
    val lines     = text.linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == "[features]")

    def nextSection(from: Int): Int =
      lines.indexWhere(
        l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != "[features]",
        from,
      ) match { case -1 => lines.length; case i => i }

    val featureLine = s"$feature = []"

    if enable then
      if headerIdx == -1 then
        val sep      = if lines.nonEmpty && lines.last.nonEmpty then Vector("") else Vector.empty
        val appended = lines ++ sep ++ Vector("[features]", featureLine)
        writeManifest(appended.mkString("\n") + "\n")
      else
        val end    = nextSection(headerIdx + 1)
        val inside = lines.slice(headerIdx + 1, end)
        if !inside.exists(l => isFeatureLine(l, feature)) then
          val patched = lines.patch(end, Seq(featureLine), 0)
          writeManifest(patched.mkString("\n") + "\n")
    else
      if headerIdx != -1 then
        val end      = nextSection(headerIdx + 1)
        val filtered = lines.zipWithIndex.collect {
          case (l, i) if !(i > headerIdx && i < end && isFeatureLine(l, feature)) => l
        }
        writeManifest(filtered.mkString("\n") + "\n")

  def removeFeature(feature: String): Unit = addFeature(feature, enable = false)

  def listFeatures(): List[(String, Seq[String])] =
    val lines     = readManifest().linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == "[features]")
    if headerIdx == -1 then Nil
    else
      val end = lines.indexWhere(
        l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != "[features]",
        headerIdx + 1,
      ) match { case -1 => lines.length; case i => i }
      lines.slice(headerIdx + 1, end).flatMap { l =>
        val t = l.trim
        if t.isEmpty || t.startsWith("#") then None
        else
          val eq = t.indexOf('=')
          if eq == -1 then None
          else
            val name = t.substring(0, eq).trim
            val rhs  = t.substring(eq + 1).trim
            val deps =
              if rhs.startsWith("[") && rhs.endsWith("]") then
                rhs.stripPrefix("[").stripSuffix("]")
                  .split(',')
                  .map(_.trim.stripPrefix("\"").stripSuffix("\"").trim)
                  .filter(_.nonEmpty)
                  .toSeq
              else Seq.empty
            Some(name -> deps)
      }.toList

  def defaultFeatures(): Seq[String] =
    listFeatures().collectFirst { case ("default", ds) => ds }.getOrElse(Nil)

  def hasFeature(feature: String): Boolean =
    listFeatures().exists(_._1 == feature)

  def setDefaultFeatures(fs: Seq[String]): Unit =
    proc.ctx.log.info(s"manifest: set default features = [${fs.mkString(",")}]")
    val lines     = readManifest().linesIterator.toVector
    val headerIdx = lines.indexWhere(_.trim == "[features]")
    val newLine   = s"""default = [${fs.map(f => s""""$f"""").mkString(", ")}]"""
    val end0 = lines.indexWhere(
      l => l.trim.startsWith("[") && l.trim.endsWith("]") && l.trim != "[features]",
      headerIdx + 1,
    ) match { case -1 => lines.length; case i => i }

    if headerIdx == -1 then
      val sep = if lines.nonEmpty && lines.last.nonEmpty then Vector("") else Vector.empty
      writeManifest((lines ++ sep ++ Vector("[features]", newLine)).mkString("\n") + "\n")
    else
      val idx = lines.slice(headerIdx + 1, end0).indexWhere { l =>
        val t = l.trim
        t == "default" || t.startsWith("default ") || t.startsWith("default=")
      }
      val patched =
        if idx >= 0 then lines.updated(headerIdx + 1 + idx, newLine)
        else lines.patch(end0, Seq(newLine), 0)
      writeManifest(patched.mkString("\n") + "\n")

  // ── .cargo/config.toml (NOT invalidating) ───────────────────────────

  def readConfig(): Option[String] =
    val f = root / ".cargo" / "config.toml"
    if os.exists(f) then Some(os.read(f)) else None

  def writeConfig(text: String): Unit =
    proc.ctx.log.info(s"config: writing .cargo/config.toml (${text.length} bytes)")
    val f = root / ".cargo" / "config.toml"
    os.write.over(f, text, createFolders = true)

  // ── Cargo.lock ──────────────────────────────────────────────────────

  def readLockfile(): Option[String] =
    val f = root / "Cargo.lock"
    if os.exists(f) then Some(os.read(f)) else None

  def hasLockfile: Boolean = os.exists(root / "Cargo.lock")
