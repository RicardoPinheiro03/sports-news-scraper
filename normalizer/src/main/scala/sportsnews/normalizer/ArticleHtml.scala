package sportsnews.normalizer

import org.jsoup.nodes.{DataNode, Document, Element, Node, TextNode}
import org.jsoup.parser.Parser

import scala.jdk.CollectionConverters.*

/** A piece of text from the page.
  *
  * @param linked
  *   it is inside a link
  * @param inAdBox
  *   it is inside an inline element that looks like an ad
  */
private[normalizer] final case class Span(text: String, linked: Boolean, inAdBox: Boolean):
  def isBlank: Boolean = Spaces.isBlank(text)

private[normalizer] enum LineKind:
  case Paragraph, Subheading, Quote

/** A part of the article before its text is cleaned. It still knows which words are links. */
private[normalizer] enum Draft:
  case Line(kind: LineKind, spans: Vector[Span])
  case Items(items: Vector[Vector[Span]], ordered: Boolean)

private[normalizer] object Spaces:
  private val spaces = "[\\s\\p{Z}]+".r

  def collapse(text: String): String = spaces.replaceAllIn(text, " ").trim
  def isBlank(text: String): Boolean =
    text.forall(c => Character.isWhitespace(c) || Character.isSpaceChar(c))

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

  private final case class Context(kind: LineKind, linked: Boolean, inAdBox: Boolean)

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
    val start = Context(LineKind.Paragraph, linked = false, inAdBox = false)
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
      case text: TextNode => !Spaces.isBlank(text.getWholeText)
      case _              => false
    }
    Option.when(elements.sizeIs == 1 && !hasLooseText)(elements.head)

  private final class Reader(rules: AdRules, root: Option[Element]):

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
      val isAdBox = !isRoot && hasBoxWord(element)
      val removed =
        rules.elements(name) || (!isRoot && isHidden(element)) || (isBlock && isAdBox)

      if removed then if isBlock then out :+ BlockEdge else out
      else
        name match
          case "br"        => out :+ LineBreak
          case "li"        => children(element, context, out :+ ItemEdge) :+ ItemEdge
          case "ul" | "ol" =>
            val found = items(children(element, context, Vector.empty))
            out :+ Part(Draft.Items(found, ordered = name == "ol"))
          case "tr"                => row(element, context, out)
          case "blockquote"        => block(element, context.copy(kind = LineKind.Quote), out)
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

    private def hasBoxWord(element: Element): Boolean =
      AdRules.marksBox(element.className, rules.boxWords) ||
        AdRules.marksBox(element.id, rules.boxWords)

  private val displayNone = "(?i)(^|;)\\s*display\\s*:\\s*none\\s*(!|;|$)".r.unanchored

  private def isHidden(element: Element): Boolean =
    element.hasAttr("hidden") ||
      element.attr("aria-hidden").trim.equalsIgnoreCase("true") ||
      displayNone.matches(element.attr("style"))

  private val space = Span(" ", linked = false, inAdBox = false)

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
        case (state, LineBreak) => state.copy(open = state.open :+ space, breaks = state.breaks + 1)
        case (state, BlockEdge | ItemEdge) => state.close
        case (state, Part(draft))          =>
          val closed = state.close
          closed.copy(done = closed.done :+ draft)
      }
      .close
      .done
