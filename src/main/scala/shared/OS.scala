package shared

object OS:
  enum HostOs(val name: String):
    case Linux extends HostOs("Linux")
    case MacOs extends HostOs("macOS")
    case Windows extends HostOs("Windows")
    case Other(rawName: String) extends HostOs(rawName)

  def detectHostOs(osName: String): HostOs =
    val normalized = Option(osName).map(_.trim.toLowerCase).getOrElse("")
    if normalized.contains("mac") || normalized.contains("darwin") then HostOs.MacOs
    else if normalized.contains("win") then HostOs.Windows
    else if normalized.contains("nix") || normalized.contains("nux") || normalized.contains("linux") then HostOs.Linux
    else HostOs.Other(Option(osName).filter(_.trim.nonEmpty).getOrElse("unknown"))
