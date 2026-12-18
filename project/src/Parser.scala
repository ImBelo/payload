package rustapi

import scala.util.Try

/**
 * Parsers for Cargo's machine-readable output.
 *
 * Cargo (and `cargo build` / `cargo test` / `cargo clippy` when run with
 * `--message-format=json`) emits **newline-delimited JSON**: one JSON object
 * per line, each tagged with a `"reason"` field. These helpers turn that
 * stream into the domain types used by the rest of `rustapi`
 * ([[Diagnostic]], [[Artifact]], [[TestEvent]], and supporting types).
 *
 * All methods are pure and tolerant: malformed lines are silently skipped
 * (`Try(...).toOption`), so a single bad line never aborts parsing of the
 * whole stream.
 */
object Parser:

  /**
   * Parse a stream of compiler diagnostics from Cargo JSON output.
   *
   * Accepts both stdout and stderr variants; callers usually pass the
   * concatenation via [[parseBoth]].
   *
   * Each non-empty line is parsed as JSON; only lines with
   * `"reason": "compiler-message"` contribute a [[Diagnostic]].
   *
   * @param text raw newline-delimited JSON emitted by Cargo
   * @return diagnostics in the order they appeared; malformed lines are skipped
   */
  def parseDiagnostics(text: String): List[Diagnostic] =
    text.linesIterator.flatMap { line =>
      line.trim match
        case "" => None
        case s =>
          Try(ujson.read(s)).toOption.flatMap: j =>
            j.obj.get("reason").flatMap(_.strOpt) match
              case Some("compiler-message") => j.obj.get("message").map(parseMessage)
              case _                        => None
    }.toList

  /**
   * Extract human-readable summary lines from `cargo test` JSON output.
   *
   * Cargo emits suite-level events shaped like:
   * {{{
   * {"type":"test","event":"suite","test_count":N,"passed":N,"failed":N,...}
   * }}}
   * This method renders each one as a line resembling Cargo's own summary:
   * {{{
   * test result: ok. 3 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out
   * }}}
   *
   * @param text raw newline-delimited JSON emitted by `cargo test`
   * @return one summary string per suite event; empty if none found
   */
  def parseTestResults(text: String): List[String] =
    text.linesIterator.flatMap { line =>
      Try(ujson.read(line)).toOption.flatMap { j =>
        val typ   = j.obj.get("type").flatMap(_.strOpt)
        val event = j.obj.get("event").flatMap(_.strOpt)
        // cargo test emits {"type":"test","event":"suite","test_count":N,"passed":N,...}
        if typ.contains("test") && event.contains("suite") then
          val passed   = j.obj.get("passed").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val failed   = j.obj.get("failed").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val ignored  = j.obj.get("ignored").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val measured = j.obj.get("measured").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val filtered = j.obj.get("filtered_out").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val status   = if failed == 0 then "ok" else "FAILED"
          Some(f"test result: $status. $passed passed; $failed failed; $ignored ignored; $measured measured; $filtered filtered out")
        else None
      }
    }.toList

  /**
   * Convert a single Cargo `"message"` JSON object into a [[Diagnostic]].
   *
   * Handles the `"level"` to [[DiagnosticLevel]] mapping, optional error
   * `"code"`, the spans list, and the optional `"rendered"`
   * pretty-printed block.
   *
   * @param m the `message` field of a `compiler-message` event
   */
  def parseMessage(m: ujson.Value): Diagnostic =
    val levelStr = m.obj.get("level").flatMap(_.strOpt).getOrElse("error")
    val level = levelStr match
      case "error"        => DiagnosticLevel.Error
      case "warning"      => DiagnosticLevel.Warning
      case "note"         => DiagnosticLevel.Note
      case "help"         => DiagnosticLevel.Help
      case "ice"          => DiagnosticLevel.Ice
      case "failure-note" => DiagnosticLevel.FailureNote
      case _              => DiagnosticLevel.Unknown
    val code  = m.obj.get("code").flatMap(_.objOpt).flatMap(_.get("code")).flatMap(_.strOpt)
    val msg   = m.obj.get("message").flatMap(_.strOpt).getOrElse("")
    val spans = m.obj.get("spans").flatMap(_.arrOpt).map(_.toList).getOrElse(Nil).flatMap { s =>
      for
        file <- s.obj.get("file_name").flatMap(_.strOpt)
        ls   <- s.obj.get("line_start").flatMap(_.numOpt).map(_.toLong)
        le   <- s.obj.get("line_end").flatMap(_.numOpt).map(_.toLong)
        cs   <- s.obj.get("column_start").flatMap(_.numOpt).map(_.toLong)
        ce   <- s.obj.get("column_end").flatMap(_.numOpt).map(_.toLong)
      yield Span(file, ls, le, cs, ce)
    }
    Diagnostic(level, msg, code, spans, m.obj.get("rendered").flatMap(_.strOpt))

  /**
   * Extract built artifacts from Cargo JSON output.
   *
   * Only lines with `"reason": "compiler-artifact"` are considered. The
   * resulting [[Artifact]] captures the target kind(s), crate types, name,
   * package id, emitted filenames (converted to `java.nio.file.Path`),
   * whether Cargo considered it fresh, the manifest path, and the source
   * path.
   *
   * @param text raw newline-delimited JSON emitted by Cargo
   */
  def parseArtifacts(text: String): List[Artifact] =
    text.linesIterator.flatMap { line =>
      Try(ujson.read(line)).toOption.flatMap { j =>
        if j.obj.get("reason").flatMap(_.strOpt).contains("compiler-artifact") then
          val t   = j.obj.get("target").getOrElse(ujson.Null)
          val k   = t.obj.get("kind").flatMap(_.arrOpt).map(_.toList.flatMap(_.strOpt)).getOrElse(Nil)
          val ct  = t.obj.get("crate_types").flatMap(_.arrOpt).map(_.toList.flatMap(_.strOpt)).getOrElse(Nil)
          val nm  = t.obj.get("name").flatMap(_.strOpt).getOrElse("")
          val pid = j.obj.get("package_id").flatMap(_.strOpt).getOrElse("")
          val fs  = j.obj.get("filenames").flatMap(_.arrOpt)
            .map(_.toList.flatMap(_.strOpt).map(os.Path(_).toNIO)).getOrElse(Nil)
          // Freshness + manifest/source locations
          val fresh = j.obj.get("fresh").flatMap(_.boolOpt).getOrElse(false)
          val mp    = j.obj.get("manifest_path").flatMap(_.strOpt).getOrElse("")
          val sp    = t.obj.get("src_path").flatMap(_.strOpt).getOrElse("")
          Some(Artifact(k, ct, nm, pid, fs, fresh, mp, sp))
        else None
      }
    }.toList

  /**
   * Parse a TOML-style inline array (such as `["a", "b", "c"]`) into a sequence.
   *
   * Not a full TOML parser; it strips the surrounding brackets, splits on
   * commas, trims whitespace, and unquotes each element. Suitable for the
   * simple `features = [...]` lists Cargo exposes.
   *
   * @param raw the raw string value of the array
   * @return the parsed elements; empty if the array is empty
   */
  def parseTomlArray(raw: String): Seq[String] =
    val inner = raw.trim.stripPrefix("[").stripSuffix("]")
    if inner.trim.isEmpty then Nil
    else inner.split(",").map(_.trim.stripPrefix("\"").stripSuffix("\"")).filter(_.nonEmpty).toSeq

  /**
   * Parse diagnostics from both streams of a Cargo command result.
   *
   * Convenience wrapper around [[parseDiagnostics]] that concatenates
   * `r.out` and `r.err`, since Cargo may split messages across the two.
   *
   * @param r a finished `os.CommandResult` from a Cargo invocation
   */
  def parseBoth(r: os.CommandResult): List[Diagnostic] =
    parseDiagnostics(r.out.text()) ++ parseDiagnostics(r.err.text())

  /**
   * Parse individual `cargo test` test events (one per executed test).
   *
   * Each line with `"reason": "test"` and a `"name"` produces a
   * [[TestEvent]] carrying the test name, status event (such as `"ok"` or
   * `"failed"`), captured stdout, execution time, and the suite/target name.
   *
   * @param text raw newline-delimited JSON emitted by `cargo test`
   */
  def parseTestEvents(text: String): List[TestEvent] =
    text.linesIterator.flatMap { line =>
      Try(ujson.read(line)).toOption.flatMap { j =>
        j.obj.get("reason").flatMap(_.strOpt) match
          case Some("test") =>
            for name <- j.obj.get("name").flatMap(_.strOpt)
            yield TestEvent(
              name   = name,
              status = j.obj.get("event").flatMap(_.strOpt).getOrElse("unknown"),
              stdout = j.obj.get("stdout").flatMap(_.strOpt).getOrElse(""),
              timeMs = j.obj.get("exec_time").flatMap(_.numOpt).map(_.toLong),
              suite  = j.obj.get("target").flatMap(_.objOpt)
                         .flatMap(_.get("name")).flatMap(_.strOpt)
            )
          case _ => None
      }
    }.toList
