// src/main/scala/rustapi/Format.scala
package rustapi

object Format:
  /** Render one diagnostic: cargo's own pretty output if present, else compact. */
  def diagnostic(d: Diagnostic): String = d.render

  /** Render all diagnostics, one per line-block. */
  def diagnostics(ds: List[Diagnostic]): String =
    ds.map(diagnostic).mkString("\n")

  /** Compact summary: one line per diagnostic. */
  def summary(ds: List[Diagnostic]): String =
    ds.map(d => s"[${d.level}] ${d.message}").mkString("\n")

  /** Artifact summary suitable for logging. */
  def artifacts(as: List[Artifact]): String =
    as.map(a => s"${a.name} -> ${a.files.mkString(", ")}").mkString("\n")
