package sportsnews.normalizer.server

import io.grpc.Status
import sportsnews.normalizer.CleanArticle

/** Builds the log lines. They never hold a title, article text or the message of an exception. */
object CallLog:
  private val safeName = "[a-z0-9_-]{1,30}".r
  private val stackDepth = 15

  def line(
      website: String,
      code: Status.Code,
      article: Option[CleanArticle],
      milliseconds: Long
  ): String =
    val parts = article.fold(0)(_.blocks.size)
    val warnings = article.fold("")(_.warnings.map(_.toString).toVector.sorted.mkString(","))
    s"website=${safeWebsite(website)} code=$code parts=$parts warnings=$warnings ms=$milliseconds"

  /** The type and the positions in the code. The message is left out: it could hold article text.
    */
  def describe(error: Throwable): String =
    val positions = error.getStackTrace.take(stackDepth).map { frame =>
      s"${frame.getClassName}.${frame.getMethodName}:${frame.getLineNumber}"
    }
    s"error=${error.getClass.getName} at=${positions.mkString("<")}"

  // The website comes from outside. A strange value could add fake lines to the log.
  private def safeWebsite(website: String): String =
    if safeName.matches(website) then website else "unknown"
