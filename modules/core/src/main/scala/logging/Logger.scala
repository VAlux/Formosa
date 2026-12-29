package logging

/** Centralized logger with configurable minimum level and ANSI-colored output.
  *
  * Level ordering (highest priority → most detail): ERROR → WARN → INFO → DEBUG. Call `Logger.setLevel` once at startup; the
  * level is global for the process.
  *
  * Output format: `[tag] message` with the bracketed tag colored by level.
  */
object Logger:

  @volatile private var minLevel: Level = Level.Info

  def setLevel(level: Level): Unit = minLevel = level

  def error(tag: String, msg: String): Unit = emit(Level.Error, tag, msg)

  def warn(tag: String, msg: String): Unit = emit(Level.Warn, tag, msg)

  def info(tag: String, msg: String): Unit = emit(Level.Info, tag, msg)

  def debug(tag: String, msg: String): Unit = emit(Level.Debug, tag, msg)

  private def emit(level: Level, tag: String, msg: String): Unit =
    if level.ordinal <= minLevel.ordinal then
      println(s"${level.color.escapeSequence}[$tag]${LogColor.Reset.escapeSequence} $msg")

  enum Level(val name: String, val color: LogColor):
    case Error extends Level("ERROR", LogColor.Red)
    case Warn extends Level("WARN", LogColor.Yellow)
    case Info extends Level("INFO", LogColor.Cyan)
    case Debug extends Level("DEBUG", LogColor.Gray)

  enum LogColor(val escapeSequence: String):
    case Red extends LogColor("\u001b[31m")
    case Yellow extends LogColor("\u001b[33m")
    case Cyan extends LogColor("\u001b[36m")
    case Gray extends LogColor("\u001b[90m")
    case Reset extends LogColor("\u001b[0m")

  object Level:
    private val levelNameMapping: Map[String, Level] = values.map(value => value.name -> value).toMap

    def parse(value: String): Level =
      levelNameMapping.getOrElse(value.trim.toUpperCase, sys.error(s"Unknown log level: $value"))
