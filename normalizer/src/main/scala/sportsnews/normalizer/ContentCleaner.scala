package sportsnews.normalizer

import java.text.Normalizer

/** Turns the raw HTML of an article into plain text parts, without ads and "read also" lines.
  *
  * It never fails. If the page has no article text, for example after a new layout, the result has
  * no blocks, and the caller must report that.
  */
object ContentCleaner:
  def clean(website: String, html: String): CleanContent =
    val rules = AdRules.forWebsite(website)
    val parts = withoutPromotions(ArticleHtml.read(html, rules), rules).map(toBlock)
    CleanContent(
      parts.flatMap((block, _) => block),
      parts.flatMap((_, warnings) => warnings).toSet
    )

  private def withoutPromotions(drafts: Vector[Draft], rules: AdRules): Vector[Draft] =
    val (kept, _) = drafts.foldLeft((Vector.empty[Draft], false)) {
      case ((kept, afterLabel), draft) =>
        if isLabelOnly(draft, rules.readAlsoLabels) then (kept, true)
        else if afterLabel && isLinks(draft) then (kept, true)
        else if isLabelOnly(draft, rules.adLines) || isLabelWithLink(draft, rules.readAlsoLabels)
        then (kept, false)
        else (kept :+ draft, false)
    }
    kept

  private def isLabelOnly(draft: Draft, labels: Set[String]): Boolean = draft match
    case Draft.Line(_, spans) => labels(asLabel(joined(spans)))
    case _: Draft.Items       => false

  /** `Leia também: <a>...</a>`. Without a link, or with other words around it, it is a sentence of
    * the article. If the label is inside the link too, only a colon shows that it is a label.
    */
  private def isLabelWithLink(draft: Draft, labels: Set[String]): Boolean = draft match
    case Draft.Line(_, spans) =>
      val (beforeLink, rest) = spans.span(span => !span.linked || !hasWords(span))
      if hasWords(beforeLink) then isOnlyLinks(rest) && labels(asLabel(joined(beforeLink)))
      else
        val (start, afterColon) = cleaned(joined(rest)).span(_ != ':')
        isOnlyLinks(rest) && afterColon.nonEmpty && labels(asLabel(start))
    case _: Draft.Items => false

  /** What can follow a "read also" label: links, but not a normal list or paragraph. */
  private def isLinks(draft: Draft): Boolean = draft match
    case Draft.Line(LineKind.Paragraph, spans) => isOnlyLinks(spans)
    case Draft.Line(_, _)                      => false
    case Draft.Items(items, _) => items.forall(_.exists(span => span.linked && hasWords(span)))

  private def isOnlyLinks(spans: Vector[Span]): Boolean =
    val (linked, other) = spans.partition(_.linked)
    hasWords(linked) && !hasWords(other)

  private def hasWords(span: Span): Boolean = span.text.exists(Character.isLetterOrDigit)
  private def hasWords(spans: Vector[Span]): Boolean = spans.exists(hasWords)

  private def joined(spans: Vector[Span]): String = Spaces.collapse(spans.map(_.text).mkString)

  private def cleaned(text: String): String = TextCleaner.clean(text).value

  private val accents = "\\p{M}+".r

  /** Small letters, no accents, and no punctuation at the ends. This is the form in AdRules. */
  private def asLabel(text: String): String =
    val plain = accents.replaceAllIn(Normalizer.normalize(cleaned(text), Normalizer.Form.NFD), "")
    val isEdge = (c: Char) => !Character.isLetterOrDigit(c)
    plain.toLowerCase.dropWhile(isEdge).reverse.dropWhile(isEdge).reverse

  private def toBlock(draft: Draft): (Option[Block], Set[Warning]) = draft match
    case Draft.Line(kind, spans) =>
      val text = TextCleaner.clean(joined(spans))
      val block = kind match
        case LineKind.Paragraph  => Block.Paragraph(text.value)
        case LineKind.Subheading => Block.Subheading(text.value)
        case LineKind.Quote      => Block.Quote(text.value)
      (Option.when(!Spaces.isBlank(text.value))(block), text.warnings)
    case Draft.Items(items, ordered) =>
      val texts = items.map(item => TextCleaner.clean(joined(item)))
      val values = texts.map(_.value).filterNot(Spaces.isBlank)
      (
        Option.when(values.nonEmpty)(Block.ItemList(values, ordered)),
        texts.flatMap(_.warnings).toSet
      )
