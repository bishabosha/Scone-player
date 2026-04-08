package metalsmediaplayer.shell

import scala.scalajs.js

object ElectronShellHttpSupport:
  import ElectronShellSupport.{decodeUrlPathSegment, encodeUrlPathSegment, pathModule}

  def encodeLocalMediaPath(value: String): String =
    pathModule
      .resolve(value)
      .asInstanceOf[String]
      .replace("\\", "/")
      .split("/", -1)
      .toList
      .map(encodeUrlPathSegment)
      .mkString("/")

  def decodeLocalMediaPath(pathname: String, localMediaToken: String): Option[String] =
    val prefix = s"/local/$localMediaToken"
    if !pathname.startsWith(prefix) then None
    else
      val decoded = pathname
        .stripPrefix(prefix)
        .split("/", -1)
        .toList
        .map(decodeUrlPathSegment)
        .mkString("/")

      Option.when(decoded.nonEmpty) {
        if decoded.matches("/[A-Za-z]:/.*") then decoded.drop(1)
        else decoded
      }

  def decodeCompatibilityRequest(
      pathname: String,
      compatibilitySessions: Map[String, CompatibilitySession]
  ): Option[Either[String, (CompatibilitySession, String)]] =
    val segments = pathname.split("/").toList.filter(_.nonEmpty)
    segments match
      case "compat" :: sessionId :: fileSegments if fileSegments.nonEmpty =>
        compatibilitySessions.get(sessionId).flatMap { session =>
          val relativePath = fileSegments.map(decodeUrlPathSegment).mkString("/")
          sanitizeRelativePath(relativePath).map(path => Right((session, path)))
        }
      case _ => None

  def sanitizeRelativePath(value: String): Option[String] =
    val segments = value.split("/").toList
    Option.when(segments.nonEmpty && segments.forall(segment => segment.nonEmpty && segment != "." && segment != ".."))(value)

  def writeCorsHeaders(response: js.Dynamic): Unit =
    response.setHeader("Access-Control-Allow-Origin", "*")
    response.setHeader("Access-Control-Allow-Headers", "*")

  def parseRangeHeader(header: Option[String], totalLength: Long): (Long, Long, Boolean) =
    header match
      case Some(value) if value.startsWith("bytes=") =>
        value.stripPrefix("bytes=").split("-", 2).toList match
          case startRaw :: endRaw :: Nil =>
            val start = if startRaw.nonEmpty then startRaw.toLongOption.getOrElse(0L) else 0L
            val end = if endRaw.nonEmpty then math.min(endRaw.toLongOption.getOrElse(totalLength - 1), totalLength - 1) else totalLength - 1
            (start, end, true)
          case _ => (0L, totalLength - 1, false)
      case _ => (0L, totalLength - 1, false)
