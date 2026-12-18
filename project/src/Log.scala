// src/main/scala/rustapi/Log.scala
package rustapi

trait Log:
  def info(msg: String): Unit
  def warn(msg: String): Unit
  def error(msg: String): Unit
  def debug(msg: String): Unit = ()   // default no-op → existing instances keep compiling
  def trace(msg: String): Unit = ()
end Log

object Log:
  val Noop: Log = new Log:
    def info(msg: String): Unit  = ()
    def warn(msg: String): Unit  = ()
    def error(msg: String): Unit = ()

  /** Default: info/warn/error only. Debug/trace suppressed. */
  val Console: Log = new Log:
    def info(msg: String): Unit  = println(s"  ${Render.dim("[info]")} $msg")
    def warn(msg: String): Unit  = println(s"  ${Render.warn("[warn]")} $msg")
    def error(msg: String): Unit = println(s"  ${Render.fail("[err]")} $msg")

  /** Everything including debug; trace still off. */
  val Verbose: Log = new Log:
    def info(msg: String): Unit  = println(s"  ${Render.dim("[info]")} $msg")
    def warn(msg: String): Unit  = println(s"  ${Render.warn("[warn]")} $msg")
    def error(msg: String): Unit = println(s"  ${Render.fail("[err]")} $msg")
    override def debug(msg: String): Unit = println(s"  ${Render.dim("[dbg]")} $msg")

  /** Everything. */
  val Trace: Log = new Log:
    def info(msg: String): Unit  = println(s"  ${Render.dim("[info]")} $msg")
    def warn(msg: String): Unit  = println(s"  ${Render.warn("[warn]")} $msg")
    def error(msg: String): Unit = println(s"  ${Render.fail("[err]")} $msg")
    override def debug(msg: String): Unit = println(s"  ${Render.dim("[dbg]")} $msg")
    override def trace(msg: String): Unit = println(s"  ${Render.dim("[trc]")} $msg")

  val Quiet: Log = new Log:
    def info(msg: String): Unit  = ()
    def warn(msg: String): Unit  = println(s"[warn] $msg")
    def error(msg: String): Unit = println(s"[error] $msg")

  def file(path: os.Path): Log = new Log:
    private def append(prefix: String, msg: String): Unit =
      os.write.append(path, s"$prefix $msg\n", createFolders = true)
    def info(msg: String): Unit  = append("[info]", msg)
    def warn(msg: String): Unit  = append("[warn]", msg)
    def error(msg: String): Unit = append("[error]", msg)
    override def debug(msg: String): Unit = append("[debug]", msg)
    override def trace(msg: String): Unit = append("[trace]", msg)

  /** Custom sink. */
  def of(f: String => Unit): Log = new Log:
    def info(msg: String): Unit  = f(s"[info]  $msg")
    def warn(msg: String): Unit  = f(s"[warn]  $msg")
    def error(msg: String): Unit = f(s"[error] $msg")
    override def debug(msg: String): Unit = f(s"[debug] $msg")
    override def trace(msg: String): Unit = f(s"[trace] $msg")

  /** Pick a Log from the RUSTAPI_LOG env var (info|debug|trace|quiet|noop). */
  def fromEnv: Log =
    sys.env.get("RUSTAPI_LOG").map(_.toLowerCase) match
      case Some("debug")   => Verbose
      case Some("trace")   => Trace
      case Some("quiet")   => Quiet
      case Some("noop")    => Noop
      case _               => Console
end Log
