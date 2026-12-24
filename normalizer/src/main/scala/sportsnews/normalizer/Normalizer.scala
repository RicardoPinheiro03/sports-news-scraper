package sportsnews.normalizer

/** The largest raw article that we accept. The sizes are in characters.
  *
  * Few characters can still need much memory and time: jsoup copies up to 12 open formatting tags,
  * with all their attributes, into each new paragraph. So the number of tags has a limit, and
  * `formatting` limits the attributes, see [[FormattingTags]]. An article with more than `manyTags`
  * tags is big, and the server cleans only a few of them at the same time. The numbers were
  * measured with 4 CPUs and the memory of a container of 512 MB.
  */
final case class Limits(
    title: Int = 1_000,
    content: Int = 1_000_000,
    tags: Int = 5_000,
    formatting: Int = 300,
    manyTags: Int = 500
)

/** The rules for one article: what must be there, and what may go out. */
final class Normalizer(
    cleanText: String => CleanText,
    cleanContent: (String, String) => CleanContent,
    limits: Limits = Limits()
):
  /** Whether the article can need much memory and time. Premium content is never read. */
  def isBig(raw: RawArticle): Boolean =
    !raw.isPremium.contains(true) && raw.content.exists(tagsOf(_) > limits.manyTags)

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
        if tagsOf(html) > limits.tags then Left(NormalizeError.TooManyTags(limits.tags))
        // Also with few tags: jsoup compares equal tags with each other, attribute by attribute.
        else if !FormattingTags.areWithin(limits.formatting, html) then
          Left(NormalizeError.TooManyAttributes)
        else
          val content = cleanContent(raw.website, html)
          Either.cond(content.blocks.nonEmpty, content, NormalizeError.NoContent)

  /** Each tag starts with this sign. A sign in the text counts too, and that is fine. */
  private def tagsOf(html: String): Int = html.count(_ == '<')

object Normalizer:
  private val titleOnly = CleanContent(Vector.empty, Set.empty)
