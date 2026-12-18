package rustapi.toml

/** Minimal Cargo.toml reader: section-scoped key/value lookup.
  *
  * This is *not* a general TOML parser — it deliberately handles only the
  * subset Cargo emits: `[section]` / `[section.sub]` headers, bare keys,
  * single-line arrays, and trailing `#` comments outside quoted strings.
  * For anything richer, use a real TOML library.
  */
object Toml:

  // ── Public API ────────────────────────────────────────────────────────────

  /** Returns the set of keys in `[section]`, including each `[section.sub]`
    * header as `"sub"`. Strips comments and ignores blank lines. */
  def keysIn(toml: String, section: String): Set[String] =
    scan(toml) { (current, line) =>
      if current == section then
        val eq = line.indexOf('=')
        if eq > 0 then
          val key = line.substring(0, eq).trim
          // Cargo keys are bare identifiers; skip dotted sub-keys here.
          if key.nonEmpty && !key.contains('.') then Some(key) else None
        else None
      else if current.startsWith(section + ".") then
        // [dependencies.foo] → key is "foo"
        Some(current.substring(section.length + 1))
      else None
    }.toSet

  /** Returns a map of `key -> raw value string` for `[section]` only.
    * Nested `[section.sub]` headers are ignored here (use [[keysIn]] for
    * those); values are left unparsed (including any surrounding quotes). */
  def entriesIn(toml: String, section: String): Map[String, String] =
    scan(toml) { (current, line) =>
      if current != section then None
      else
        val eq = line.indexOf('=')
        if eq > 0 then
          Some(line.substring(0, eq).trim -> line.substring(eq + 1).trim)
        else None
    }.toMap

  /** Members of `[workspace].members`, parsed from the inline array. */
  def workspaceMembers(toml: String): Seq[String] =
    entriesIn(toml, "workspace")
      .get("members")
      .map(parseTomlArray)
      .getOrElse(Nil)

  /** Rewrite the `members = [...]` line of `[workspace]` in-place.
    * Assumes Cargo's one-line array format; returns `toml` unchanged if no
    * `members = [...]` line is found. */
  def rewriteMembers(toml: String, members: Seq[String]): String =
    val list = members.map(m => s""""$m"""").mkString(", ")
    toml.replaceFirst("""(?m)^(\s*members\s*=\s*)\[[^\]]*\]""", s"""$$1[$list]""")

  // ── Internals ─────────────────────────────────────────────────────────────

  /** Walk `toml` line by line, tracking the current section header, and
    * yield a result for every body line. Comments and blank lines are
    * skipped. The callback receives the *current* section name and the
    * trimmed line. */
  private def scan[A](toml: String)(f: (String, String) => Option[A]): List[A] =
    var current = ""
    val buf     = List.newBuilder[A]
    for raw <- toml.linesIterator do
      val line = stripComment(raw).trim
      if line.nonEmpty then
        if line.startsWith("[") && line.endsWith("]") then
          current = line.substring(1, line.length - 1).trim
        else
          f(current, line).foreach(buf += _)
    buf.result()

  /** Strip a trailing `#` comment, but not inside a double-quoted string. */
  private def stripComment(line: String): String =
    var inQuote = false
    var i       = 0
    var cut     = line.length
    while i < line.length && cut == line.length do
      line.charAt(i) match
        case '"'          => inQuote = !inQuote
        case '#' if !inQuote => cut = i
        case _            => ()
      i += 1
    line.substring(0, cut)

  /** Parse an inline TOML array of strings, e.g. `["a", "b", "c"]`. */
  private def parseTomlArray(raw: String): Seq[String] =
    val inner = raw.trim.stripPrefix("[").stripSuffix("]")
    if inner.trim.isEmpty then Nil
    else
      inner.split(",").map(_.trim.stripPrefix("\"").stripSuffix("\"")).filter(_.nonEmpty).toSeq
