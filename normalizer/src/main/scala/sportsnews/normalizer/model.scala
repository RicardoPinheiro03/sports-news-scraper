package sportsnews.normalizer

/** One part of a clean article. The text is always plain text, never HTML. */
enum Block:
  case Paragraph(text: String)
  case Subheading(text: String)
  case Quote(text: String)
  case ItemList(items: Vector[String], ordered: Boolean)

/** Something that the reader should know, but that does not stop the cleaning. */
enum Warning:
  /** A letter was already lost before the text came here. It was not guessed. */
  case LostCharacters

/** One line of clean text. */
final case class CleanText(value: String, warnings: Set[Warning])

/** The clean parts of an article, in the order of the page. */
final case class CleanContent(blocks: Vector[Block], warnings: Set[Warning])

/** One article, as the middleware sends it. */
final case class RawArticle(
    website: String,
    title: String,
    content: Option[String],
    isPremium: Option[Boolean]
)

final case class CleanArticle(title: String, blocks: Vector[Block], warnings: Set[Warning])

/** Why an article could not be cleaned. The message never holds text of the article. */
enum NormalizeError(val message: String):
  case EmptyTitle extends NormalizeError("the title is empty after cleaning")
  case TooLarge(field: String, limit: Int)
      extends NormalizeError(s"$field is longer than $limit characters")
  case TooManyTags(limit: Int) extends NormalizeError(s"content has more than $limit HTML tags")
  case TooManyAttributes
      extends NormalizeError(
        "the formatting tags of the content have too many or too long attributes"
      )
  case NoContent extends NormalizeError("a free article has no content after cleaning")
