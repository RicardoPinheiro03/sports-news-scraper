package sportsnews.normalizer

import org.jsoup.nodes.{DataNode, Document, Element, Node, TextNode}
import org.jsoup.parser.Parser

import java.util.HashMap
import scala.jdk.CollectionConverters.*

/** A piece of text from the page.
  *
  * @param linked
  *   it is inside a link
  * @param inAdBox
  *   it is inside an inline element that looks like an ad
  * @param isBreak
  *   it stands for a `br`
  */
private[normalizer] final case class Span(
    text: String,
    linked: Boolean,
    inAdBox: Boolean,
    isBreak: Boolean = false
):
  /** The clean text, to look at. The result is always cleaned from the raw text of a whole line,
    * because spaces and broken letters can go over the edge of a span.
    */
  val cleaned: String = TextCleaner.clean(text).value

  def isBlank: Boolean = cleaned.isEmpty

private[normalizer] enum LineKind:
  case Paragraph, Subheading, Quote

/** A part of the article before its text is cleaned. It still knows which words are links. */
private[normalizer] enum Draft:
  case Line(kind: LineKind, spans: Vector[Span])
  case Items(items: Vector[Vector[Span]], ordered: Boolean)

/** Reads the HTML of an article into parts, in the order of the page.
  *
  * It first turns the tree into a flat row of tokens, and then cuts the row into parts. So text
  * cannot get lost between two blocks, however strange the nesting is.
  */
private[normalizer] object ArticleHtml:

  private enum Token:
    case Words(span: Span, kind: LineKind)
    case LineBreak
    case BlockEdge
    case ItemEdge
    case Part(draft: Draft)

  import Token.*

  /** @param inList
    *   an outer list makes the items
    * @param inQuoteFigure
    *   a caption here names the person who is quoted
    */
  private final case class Context(
      kind: LineKind,
      linked: Boolean = false,
      inAdBox: Boolean = false,
      inList: Boolean = false,
      inQuoteFigure: Boolean = false
  )

  private val headings = Set("h1", "h2", "h3", "h4", "h5", "h6")

  /** Elements that start a new line. All others, also unknown ones, are inline as in a browser. */
  private val blockElements = headings ++ Set(
    "address",
    "article",
    "aside",
    "audio",
    "blockquote",
    "body",
    "canvas",
    "caption",
    "center",
    "dd",
    "details",
    "dialog",
    "dir",
    "div",
    "dl",
    "dt",
    "embed",
    "fieldset",
    "figcaption",
    "figure",
    "footer",
    "form",
    "header",
    "hgroup",
    "hr",
    "iframe",
    "legend",
    "li",
    "main",
    "menu",
    "nav",
    "object",
    "ol",
    "p",
    "pre",
    "search",
    "section",
    "summary",
    "table",
    "tbody",
    "td",
    "tfoot",
    "th",
    "thead",
    "tr",
    "ul",
    "video",
    "xmp"
  )

  /** jsoup stops nesting at this depth and puts deeper text in the last open element. So the
    * recursion below is never deeper than this, and no text is lost.
    */
  private val maxDepth = 256

  def read(html: String, rules: AdRules): Vector[Draft] =
    val nodes = parse(html)
    val start = Context(LineKind.Paragraph)
    lines(Reader(rules, articleRoot(nodes)).readAll(nodes, start, Vector.empty))

  private def parse(html: String): Vector[Node] =
    val parser = Parser.htmlParser().setMaxDepth(maxDepth)
    parser.parseFragmentInput(html, Document.createShell("").body(), "").asScala.toVector

  /** The one element around everything. The scraper chose it, so its class or id cannot make it an
    * ad.
    */
  private def articleRoot(nodes: Vector[Node]): Option[Element] =
    val elements = nodes.collect { case element: Element => element }
    val hasLooseText = nodes.exists {
      case text: TextNode => TextCleaner.clean(text.getWholeText).value.nonEmpty
      case _              => false
    }
    Option.when(elements.sizeIs == 1 && !hasLooseText)(elements.head)

  private final class Reader(rules: AdRules, root: Option[Element]):
    // jsoup can copy one formatting tag into thousands of paragraphs. The copies share their text.
    private val kindOf = Remembered(rules.kindOf)
    private val hidesInStyle = Remembered(displayNone.matches)
    private val isTrue = Remembered(_.trim.equalsIgnoreCase("true"))

    def readAll(nodes: Iterable[Node], context: Context, out: Vector[Token]): Vector[Token] =
      nodes.foldLeft(out)((tokens, node) => read(node, context, tokens))

    private def children(parent: Element, context: Context, out: Vector[Token]): Vector[Token] =
      readAll(parent.childNodes.asScala, context, out)

    private def read(node: Node, context: Context, out: Vector[Token]): Vector[Token] =
      node match
        case text: TextNode =>
          val span = Span(text.getWholeText, context.linked, context.inAdBox)
          out :+ Words(span, context.kind)
        // A browser shows the code inside `xmp` as text. Other code, such as a script, is hidden.
        case data: DataNode if data.parentNode.normalName == "xmp" =>
          out :+ Words(Span(data.getWholeData, context.linked, context.inAdBox), context.kind)
        case element: Element => readElement(element, context, out)
        case _                => out

    private def readElement(
        element: Element,
        context: Context,
        out: Vector[Token]
    ): Vector[Token] =
      val name = element.normalName
      val isBlock = blockElements(name)
      val isRoot = root.exists(_ eq element)
      val isAdBox = !isRoot && !headings(name) && looksLikeAd(element)
      val isSpeaker = name == "figcaption" && context.inQuoteFigure
      val removed =
        (rules.elements(name) && !isSpeaker) || (!isRoot && isHidden(element)) ||
          (isBlock && isAdBox)

      if removed then if isBlock then out :+ BlockEdge else out
      else
        name match
          case "br" => out :+ LineBreak
          case "li" => children(element, context, out :+ ItemEdge) :+ ItemEdge
          // The items of an inner list are items of the outer one, so they are made only once.
          case "ul" | "ol" if context.inList =>
            children(element, context, out :+ ItemEdge) :+ ItemEdge
          case "ul" | "ol" =>
            val found = items(children(element, context.copy(inList = true), Vector.empty))
            out :+ Part(Draft.Items(found, ordered = name == "ol"))
          case "tr"         => row(element, context, out)
          case "blockquote" => block(element, context.copy(kind = LineKind.Quote), out)
          case "figure"     => block(element, context.copy(inQuoteFigure = isQuote(element)), out)
          case "figcaption" => block(element, context.copy(kind = LineKind.Paragraph), out)
          case _ if headings(name) => block(element, inHeading(context), out)
          case _ if isBlock        => block(element, context, out)
          case "a"                 => children(element, inInline(context, isAdBox, true), out)
          case _                   => children(element, inInline(context, isAdBox, false), out)

    private def block(element: Element, context: Context, out: Vector[Token]): Vector[Token] =
      children(element, context, out :+ BlockEdge) :+ BlockEdge

    /** Inside a quote, a heading is still something that a person said. */
    private def inHeading(context: Context): Context =
      if context.kind == LineKind.Quote then context
      else context.copy(kind = LineKind.Subheading)

    /** An inline element with an ad class can be a word in a sentence, such as a link to a tag. So
      * its text is only marked here. It is removed if nothing else is on the line.
      */
    private def inInline(context: Context, isAdBox: Boolean, isLink: Boolean): Context =
      context.copy(linked = context.linked || isLink, inAdBox = context.inAdBox || isAdBox)

    /** A row with one filled cell is often only layout, so it keeps its own paragraphs. */
    private def row(element: Element, context: Context, out: Vector[Token]): Vector[Token] =
      val cells = element.children.asScala.toVector
        .map(cell => readElement(cell, context, Vector.empty))
        .filter(hasText)
      if cells.sizeIs <= 1 then (out ++ cells.flatten) :+ BlockEdge
      else
        val separator = Span(" | ", linked = false, inAdBox = false)
        val spans = cells.map(flat).reduce((a, b) => (a :+ separator) ++ b)
        out :+ Part(Draft.Line(context.kind, spans))

    private def looksLikeAd(element: Element): Boolean =
      // Not className, because it makes a new text for each copy.
      val kinds = Vector(kindOf(element.attr("class")), kindOf(element.id))
      kinds.minBy(_.ordinal) match
        case NameKind.Advert => true
        case NameKind.Box    => !hasMuchText(element)
        case _               => false

    private def isHidden(element: Element): Boolean =
      element.hasAttr("hidden") || isTrue(element.attr("aria-hidden")) ||
        hidesInStyle(element.attr("style"))

    private def hasMuchText(box: Element): Boolean =
      def roomAfter(room: Int, node: Node): Int = node match
        case _ if room < 0    => room
        case text: TextNode   => room - text.text.trim.length
        case element: Element =>
          val name = element.normalName
          if name == "a" || rules.elements(name) || isHidden(element) then room
          else element.childNodes.asScala.foldLeft(room)(roomAfter)
        case _ => room
      // Not the box itself: when it is a link, its own text counts, but not the links inside it.
      box.childNodes.asScala.foldLeft(maxAdText)(roomAfter) < 0

  /** The most text outside of inner links that a box with ads, shares or related news can have. */
  private val maxAdText = 200

  /** With an image, the caption is about the image. */
  private def isQuote(figure: Element): Boolean =
    hasOwn(figure, Set("blockquote")) && !hasOwn(figure, Set("img", "picture", "video"))

  /** Does not look into a figure inside the figure, which has its own caption. */
  private def hasOwn(parent: Element, names: Set[String]): Boolean =
    parent.children.asScala.exists { child =>
      val name = child.normalName
      name != "figure" && (names(name) || hasOwn(child, names))
    }

  private val displayNone = "(?i)(^|;)\\s*display\\s*:\\s*none\\s*(!|;|$)".r.unanchored

  /** Does the work only once for each text. Java's map stays fast with texts that were chosen to
    * have the same hash.
    */
  private final class Remembered[A](find: String => A):
    private val known = HashMap[String, A]()
    def apply(text: String): A = known.computeIfAbsent(text, find(_))

  private val space = Span(" ", linked = false, inAdBox = false)
  private val lineBreak = space.copy(isBreak = true)

  /** All text of the tokens on one line. Every edge becomes a space. */
  private def flat(tokens: Vector[Token]): Vector[Span] = tokens.flatMap {
    case Words(span, _)                   => Vector(span)
    case LineBreak | BlockEdge | ItemEdge => Vector(space)
    case Part(Draft.Line(_, spans))       => (space +: spans) :+ space
    case Part(Draft.Items(items, _))      => items.flatMap(_ :+ space)
  }

  /** Text that is not blank and not from an ad. */
  private def isArticleText(span: Span): Boolean = !span.isBlank && !span.inAdBox

  private def hasText(tokens: Vector[Token]): Boolean = tokens.exists {
    case Words(span, _)                   => isArticleText(span)
    case LineBreak | BlockEdge | ItemEdge => false
    // These were checked when they were made, so they always have text.
    case Part(Draft.Line(_, spans))  => spans.nonEmpty
    case Part(Draft.Items(items, _)) => items.nonEmpty
  }

  /** Empty if the line has no text, or only text of ads. */
  private def withoutAds(spans: Vector[Span]): Vector[Span] =
    if spans.exists(isArticleText) then spans else Vector.empty

  /** One item for each `li`. The items of a list inside a list come after the text before it. */
  private def items(tokens: Vector[Token]): Vector[Vector[Span]] =
    val (done, open) =
      tokens.foldLeft((Vector.empty[Vector[Span]], Vector.empty[Token])) {
        case ((done, open), ItemEdge)                    => (done :+ flat(open), Vector.empty)
        case ((done, open), Part(Draft.Items(inner, _))) =>
          ((done :+ flat(open)) ++ inner, Vector.empty)
        case ((done, open), token) => (done, open :+ token)
      }
    (done :+ flat(open)).map(withoutAds).filter(_.nonEmpty)

  private final case class Lines(
      done: Vector[Draft],
      kind: LineKind,
      open: Vector[Span],
      breaks: Int
  ):
    def close: Lines =
      val spans = withoutAds(open)
      Lines(
        if spans.isEmpty then done else done :+ Draft.Line(kind, spans),
        LineKind.Paragraph,
        Vector.empty,
        0
      )

    def add(span: Span, spanKind: LineKind): Lines =
      if span.isBlank then copy(open = open :+ span)
      // Two line breaks in a row are how some editors write a new paragraph.
      else if breaks >= 2 then close.add(span, spanKind)
      else copy(kind = spanKind, open = open :+ span, breaks = 0)

  private def lines(tokens: Vector[Token]): Vector[Draft] =
    tokens
      .foldLeft(Lines(Vector.empty, LineKind.Paragraph, Vector.empty, 0)) {
        case (state, Words(span, kind)) => state.add(span, kind)
        case (state, LineBreak)         =>
          state.copy(open = state.open :+ lineBreak, breaks = state.breaks + 1)
        case (state, BlockEdge | ItemEdge) => state.close
        case (state, Part(draft))          =>
          val closed = state.close
          closed.copy(done = closed.done :+ draft)
      }
      .close
      .done
