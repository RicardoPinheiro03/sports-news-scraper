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

  /** The "read also" label above a part. There can be links between them, which are part of it. */
  private enum Label:
    case Nothing, InText, InHeading

  private final case class Kept(drafts: Vector[Draft], label: Label)

  private def withoutPromotions(drafts: Vector[Draft], rules: AdRules): Vector[Draft] =
    drafts
      .foldLeft(Kept(Vector.empty, Label.Nothing)) { (state, draft) =>
        promotion(draft, state.label, rules) match
          case Some(label) => state.copy(label = label)
          case None        =>
            val (kept, label) = withoutPromotionLines(draft, rules)
            Kept(state.drafts ++ kept, label)
      }
      .drafts

  /** Nothing if the draft is article text. Otherwise, the label for the parts after it. */
  private def promotion(draft: Draft, label: Label, rules: AdRules): Option[Label] =
    draft match
      case Draft.Items(items, _) =>
        Option.when(label != Label.Nothing && items.forall(isOnlyLinks))(label)
      case Draft.Line(kind, spans) =>
        // A linked subheading under a label in a paragraph belongs to the article again.
        val canFollow = kind match
          case LineKind.Paragraph  => label != Label.Nothing
          case LineKind.Subheading => label == Label.InHeading
          case LineKind.Quote      => false
        val line = asLabel(joined(spans))
        if rules.readAlsoLabels(line) then
          Some(if kind == LineKind.Subheading then Label.InHeading else Label.InText)
        else if canFollow && isOnlyLinks(spans) then Some(label)
        else if rules.adLines(line) || isLabelWithLink(spans, rules.readAlsoLabels) then
          Some(Label.Nothing)
        else None

  /** Looks at each line between two `br`. The label is the same as in [[Kept]]. */
  private def withoutPromotionLines(draft: Draft, rules: AdRules): (Option[Draft], Label) =
    draft match
      case Draft.Line(kind, spans) if spans.exists(_.isBreak) =>
        val lines = splitAtBreaks(spans)
        val texts = lines.map(line => cleaned(joined(line)))
        val (kept, label) = lines.indices.foldLeft((Vector.empty[Int], Label.Nothing)) {
          case ((kept, label), i) =>
            val before = Option.when(kept.lastOption.contains(i - 1))(texts(i - 1))
            promotion(Draft.Line(kind, lines(i)), label, rules)
              .filter(_ => standsAlone(texts(i), before, texts.lift(i + 1))) match
              case Some(next) => (kept, next)
              case None       => (kept :+ i, Label.Nothing)
        }
        val left = kept.map(lines).reduceOption((above, below) => above ++ below)
        (left.map(Draft.Line(kind, _)), label)
      case _ => (Some(draft), Label.Nothing)

  /** Each line keeps the break before it, which becomes a space. Lines without text go away. */
  private def splitAtBreaks(spans: Vector[Span]): Vector[Vector[Span]] =
    spans
      .foldLeft(Vector(Vector.empty[Span])) { (lines, span) =>
        if span.isBreak then lines :+ Vector(span) else lines.init :+ (lines.last :+ span)
      }
      .filterNot(_.forall(_.isBlank))

  /** False if the line can be a piece of a sentence that goes over more lines. */
  private def standsAlone(line: String, before: Option[String], after: Option[String]): Boolean =
    val isClear = line.contains(':') || !line.exists(_.isLower)
    val startsAfterSentence = before.forall(sentenceEnd.findFirstIn(_).nonEmpty)
    val goesOn = after.flatMap(_.find(_.isLetter)).exists(_.isLower)
    (isClear || startsAfterSentence) && !goesOn

  private val sentenceEnd = """[.!?…]["'”’»)\]]*$""".r

  /** `Leia também: <a>...</a>`. Without a link, or with other words around it, it is a sentence of
    * the article. If the label is inside the link too, only a colon shows that it is a label.
    */
  private def isLabelWithLink(spans: Vector[Span], labels: Set[String]): Boolean =
    val (beforeLink, rest) = spans.span(span => !span.linked || !hasWords(span.cleaned))
    isOnlyLinks(rest) && {
      if beforeLink.exists(span => hasWords(span.cleaned)) then labels(asLabel(joined(beforeLink)))
      else
        val (start, afterColon) = cleaned(joined(rest)).span(_ != ':')
        afterColon.nonEmpty && labels(asLabel(start))
    }

  /** Links, and between them only signs, times and dates. A result such as `2-0` is article text.
    */
  private def isOnlyLinks(spans: Vector[Span]): Boolean =
    val (linked, other) = spans.partition(_.linked)
    linked.exists(span => hasWords(span.cleaned)) &&
    !hasWords(timeOrDate.replaceAllIn(other.map(_.cleaned).mkString(" "), ""))

  private val timeOrDate =
    """(?<![\p{L}\d])(?:\d{1,2}[:h]\d{2}|\d{1,2}/\d{1,2}(?:/\d{2,4})?|\d{1,2}[-.]\d{1,2}[-.]\d{4})(?![\p{L}\d])""".r

  private def hasWords(text: String): Boolean = text.exists(Character.isLetterOrDigit)

  /** Still raw: TextCleaner must see every space, because `Ã` and U+00A0 can be a broken `à`. */
  private def joined(spans: Vector[Span]): String = spans.map(_.text).mkString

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
      (Option.when(text.value.nonEmpty)(block), text.warnings)
    case Draft.Items(items, ordered) =>
      val texts = items.map(item => TextCleaner.clean(joined(item)))
      val values = texts.map(_.value).filter(_.nonEmpty)
      (
        Option.when(values.nonEmpty)(Block.ItemList(values, ordered)),
        texts.flatMap(_.warnings).toSet
      )
