package rustapi
import fansi.{Color, Bold, Attr}

object Render:
  private val color =
    sys.env.get("NO_COLOR").isEmpty && System.console() != null

  private def style(s: String, f: String => String): String =
    if color then f(s) else s

  def ok(s: String): String   = style(s, Color.Green(_).render)
  def fail(s: String): String = style(s, Color.Red(_).render)
  def warn(s: String): String = style(s, Color.Yellow(_).render)
  def info(s: String): String = style(s, Color.Cyan(_).render)
  def bold(s: String): String = style(s, Bold.On(_).render)
  def dim(s: String): String  = style(s, Color.DarkGray(_).render)

  /** NEW: color an arbitrary word/string with any fansi attr. */
  def withColor(s: String, attr: Attr): String =
    style(s, attr(_).render)

  // Convenience shorthands for the fansi palette you're likely to want.
  def green(s: String): String  = withColor(s, Color.Green)
  def red(s: String): String    = withColor(s, Color.Red)
  def yellow(s: String): String = withColor(s, Color.Yellow)
  def cyan(s: String): String   = withColor(s, Color.Cyan)
  def blue(s: String): String   = withColor(s, Color.Blue)
  def magenta(s: String): String = withColor(s, Color.Magenta)
  def gray(s: String): String   = withColor(s, Color.DarkGray)
  def boldGreen(s: String): String = style(s, s => Bold.On(Color.Green(s)).render)
  def boldRed(s: String): String   = style(s, s => Bold.On(Color.Red(s)).render)
  def verb(name: String, rest: String): String =
    val padded = name.reverse.padTo(12, ' ').reverse   // right-align, plain
    s"${green(padded)} $rest"
end Render
