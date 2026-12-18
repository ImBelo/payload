// project/src/Context.scala
package rustapi

import scala.concurrent.duration.Duration

/**
 * The one and only source of cwd / env / timeout / check / log.
 *
 * `env0` is the single place that merges the forced defaults
 * (CARGO_TERM_COLOR=never, RUST_BACKTRACE=0) with user-supplied env.
 */
final case class Context(
    cwd: os.Path,
    env: Map[String, String] = Map.empty,
    timeout: Option[Duration] = None,
    check: Boolean = false,
    log: Log = Log.Quiet,
):
  def withEnv(e: Map[String, String]): Context = copy(env = e)
  def withTimeout(t: Duration): Context        = copy(timeout = Some(t))
  def withCheck(c: Boolean): Context           = copy(check = c)
  def withCwd(d: os.Path): Context             = copy(cwd = d)
  def withLog(l: Log): Context                 = copy(log = l)

  /** The one place env is merged with the forced defaults. */
  def env0: Map[String, String] =
    sys.env ++ env ++ Map(
      "CARGO_TERM_COLOR" -> "never",
      "RUST_BACKTRACE"   -> "0",
    )

object Context:
  def apply(root: os.Path): Context = Context(cwd = root)
