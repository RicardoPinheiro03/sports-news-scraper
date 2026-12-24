package sportsnews.normalizer

/** The largest raw article that we accept, in characters. */
final case class Limits(title: Int = 1_000, content: Int = 1_000_000)

/** The rules for one article: what must be there, and what may go out. */
final class Normalizer(
    cleanText: String => CleanText,
    cleanContent: (String, String) => CleanContent,
    limits: Limits = Limits()
):

  def normalize(raw: RawArticle): Either[NormalizeError, CleanArticle] =
    for
      _ <- checkSize("title", raw.title, limits.title)
      _ <- checkSize("content", raw.content.getOrElse(""), limits.content)
      title <- cleanTitle(raw.title)
      content <- contentOf(raw)
    yield CleanArticle(title.value, content.blocks, title.warnings ++ content.warnings)

  private def checkSize(field: String, text: String, limit: Int): Either[NormalizeError, Unit] =
    Either.cond(text.length <= limit, (), NormalizeError.TooLarge(field, limit))

  private def cleanTitle(raw: String): Either[NormalizeError, CleanText] =
    val title = cleanText(raw)
    Either.cond(!title.value.isBlank, title, NormalizeError.EmptyTitle)

  private def contentOf(raw: RawArticle): Either[NormalizeError, CleanContent] =
    (raw.isPremium, raw.content) match
      // Premium text must never go out, so it is not even cleaned.
      case (Some(true), _)     => Right(Normalizer.titleOnly)
      case (None, None)        => Right(Normalizer.titleOnly)
      case (Some(false), None) => Left(NormalizeError.NoContent)
      case (_, Some(html))     =>
        val content = cleanContent(raw.website, html)
        Either.cond(content.blocks.nonEmpty, content, NormalizeError.NoContent)

object Normalizer:
  private val titleOnly = CleanContent(Vector.empty, Set.empty)
