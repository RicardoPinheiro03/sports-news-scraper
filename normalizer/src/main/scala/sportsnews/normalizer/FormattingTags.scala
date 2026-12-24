package sportsnews.normalizer

import scala.annotation.tailrec

/** Estimates the work of the formatting tags, such as `<b class="x">`. jsoup copies up to 12 of
  * them, with all their attributes, into each new paragraph, and then we read every copy.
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

  /** One attribute, or one word of a class, is as much work as about this many characters. This was
    * measured.
    */
  private val pointsOfAttribute = 30
  private val pointsOfWord = 30

  /** Whether the 12 largest formatting tags together have at most this many points.
    *
    * Each `<` is looked at on its own, also inside a comment or a quoted value. So one strange tag
    * cannot hide the tags after it. The work stays small, because the first tags over the limit end
    * it.
    */
  def areWithin(limit: Int, html: String): Boolean =
    @tailrec
    def loop(from: Int, largest: Vector[Int]): Boolean =
      val tag = html.indexOf('<', from)
      if tag < 0 then true
      else
        attributesStart(html, tag + 1) match
          case None        => loop(tag + 1, largest)
          case Some(start) =>
            val next = withNext(largest, pointsOf(html, start, limit))
            next.sum <= limit && loop(tag + 1, next)
    loop(0, Vector.empty)

  private def withNext(largest: Vector[Int], next: Int): Vector[Int] =
    if largest.sizeIs < maxCopied then largest :+ next
    else
      val smallest = largest.min
      if next <= smallest then largest else largest.updated(largest.indexOf(smallest), next)

  /** The place after the name, if a formatting tag starts here. */
  private def attributesStart(html: String, from: Int): Option[Int] =
    names
      .find { name =>
        val end = from + name.length
        // Also a control character, because jsoup may remove it from the end of a name.
        html.regionMatches(true, from, name, 0, name.length) &&
        end < html.length && (html(end) <= ' ' || html(end) == '/' || html(end) == '>')
      }
      .map(from + _.length)

  /** Finds the attributes as the HTML standard does. So a `>` in a quoted value does not end the
    * tag, and a quote sign has a meaning only at the start of a value.
    */
  private def pointsOf(html: String, start: Int, limit: Int): Int =
    @tailrec
    def loop(at: Int, points: Int): Int =
      val nameStart = find(html, at)(char => !isSpace(char) && char != '/')
      if nameStart == html.length || html(nameStart) == '>' || points > limit then points
      else
        // The first character is always part of the name, also `=`.
        val nameEnd = find(html, nameStart + 1)(char =>
          isSpace(char) || char == '/' || char == '=' || char == '>'
        )
        val next = find(html, nameEnd)(!isSpace(_))
        val hasValue = next < html.length && html(next) == '='
        val end = if hasValue then valueEnd(html, next + 1) else nameEnd
        loop(end, points + pointsOf(html, nameStart, nameEnd, end))
    loop(start, 0)

  private def pointsOf(html: String, nameStart: Int, nameEnd: Int, end: Int): Int =
    def isNamed(name: String) =
      nameEnd - nameStart == name.length &&
        html.regionMatches(true, nameStart, name, 0, name.length)
    // We never read an address, and all copies share its text. Real ones can be very long.
    val characters = if isNamed("href") then 0 else end - nameStart
    // A style is not split into words. A code such as `&#32;` can be a space.
    val words =
      if characters == 0 || isNamed("style") then 0
      else (nameEnd until end).count(i => html(i) <= ' ' || html(i) == '&')
    pointsOfAttribute + characters + pointsOfWord * words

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
