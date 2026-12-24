package sportsnews.normalizer

import scala.annotation.tailrec

/** Counts the attributes of formatting tags, such as `<b class="x">`. jsoup copies up to 12 of them
  * into each new paragraph, and then we read every copy.
  *
  * The copies share the text of their attributes, and we look at each different text only once. So
  * only the number of attributes matters, and not how long they are.
  *
  * It looks at the raw HTML, because after jsoup has read it, the memory is already used. When it
  * is not clear what is a tag, it counts too much and never too little.
  */
private[normalizer] object FormattingTags:

  /** The elements that jsoup opens again in the next paragraph (`Formatters`, `a` and `nobr`). */
  private val names = Vector("a", "b", "big", "code", "em", "font", "i", "nobr", "s", "small") ++
    Vector("strike", "strong", "tt", "u")

  /** `MaxUsedFormattingElements` in jsoup. */
  private val maxCopied = 12

  /** Whether the largest link and the 12 largest other formatting tags together have at most this
    * many attributes. Only one link counts, because jsoup closes the open link when a new one
    * starts. A table cell can have its own link, but then jsoup copies only that one.
    *
    * Each `<` is looked at on its own, also inside a comment or a quoted value. So one strange tag
    * cannot hide the tags after it. The work stays small, because the first tags over the limit end
    * it.
    */
  def areWithin(limit: Int, html: String): Boolean =
    @tailrec
    def loop(from: Int, link: Int, others: Vector[Int]): Boolean =
      val tag = html.indexOf('<', from)
      if tag < 0 then true
      else
        nameAt(html, tag + 1) match
          case None       => loop(tag + 1, link, others)
          case Some(name) =>
            val count = attributes(html, tag + 1 + name.length, limit)
            val nextLink = if name == "a" then math.max(link, count) else link
            val nextOthers = if name == "a" then others else withNext(others, count)
            nextLink + nextOthers.sum <= limit && loop(tag + 1, nextLink, nextOthers)
    loop(0, 0, Vector.empty)

  private def withNext(largest: Vector[Int], next: Int): Vector[Int] =
    if largest.sizeIs < maxCopied then largest :+ next
    else
      val smallest = largest.min
      if next <= smallest then largest else largest.updated(largest.indexOf(smallest), next)

  /** The name, if a formatting tag starts here. */
  private def nameAt(html: String, from: Int): Option[String] =
    names.find { name =>
      val end = from + name.length
      // Also a control character, because jsoup may remove it from the end of a name.
      html.regionMatches(true, from, name, 0, name.length) &&
      end < html.length && (html(end) <= ' ' || html(end) == '/' || html(end) == '>')
    }

  /** Finds the attributes as the HTML standard does. So a `>` in a quoted value does not end the
    * tag, and a quote sign has a meaning only at the start of a value. Stops above the limit.
    */
  private def attributes(html: String, start: Int, limit: Int): Int =
    @tailrec
    def loop(at: Int, count: Int): Int =
      val nameStart = find(html, at)(char => !isSpace(char) && char != '/')
      if nameStart == html.length || html(nameStart) == '>' || count > limit then count
      else
        // The first character is always part of the name, also `=`.
        val nameEnd = find(html, nameStart + 1)(char =>
          isSpace(char) || char == '/' || char == '=' || char == '>'
        )
        val next = find(html, nameEnd)(!isSpace(_))
        val hasValue = next < html.length && html(next) == '='
        loop(if hasValue then valueEnd(html, next + 1) else nameEnd, count + 1)
    loop(start, 0)

  private def valueEnd(html: String, from: Int): Int =
    val start = find(html, from)(!isSpace(_))
    if start < html.length && (html(start) == '"' || html(start) == '\'') then
      val quote = html.indexOf(html(start).toInt, start + 1)
      if quote < 0 then html.length else quote + 1
    else find(html, start)(char => isSpace(char) || char == '>')

  private def isSpace(char: Char): Boolean =
    char == ' ' || char == '\n' || char == '\t' || char == '\r' || char == '\f'

  /** The first place with such a character, or the end of the text. */
  @tailrec
  private def find(html: String, from: Int)(isWanted: Char => Boolean): Int =
    if from >= html.length || isWanted(html(from)) then from else find(html, from + 1)(isWanted)
