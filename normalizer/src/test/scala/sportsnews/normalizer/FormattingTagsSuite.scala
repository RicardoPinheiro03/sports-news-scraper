package sportsnews.normalizer

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import scala.jdk.CollectionConverters.*
import scala.util.Random

class FormattingTagsSuite extends munit.FunSuite:
  private def hasPoints(html: String, points: Int): Unit =
    assert(FormattingTags.areWithin(points, html), s"more than $points: $html")
    assert(!FormattingTags.areWithin(points - 1, html), s"less than $points: $html")

  /** The characters are the attributes without the spaces between them. */
  private def hasAttributes(html: String, count: Int, characters: Int): Unit =
    hasPoints(html, count * 30 + characters)

  test("counts the attributes of a tag and their characters, however they are written"):
    for (html, count, characters) <- Seq(
        ("<b x>", 1, 1),
        ("<B X>", 1, 1),
        ("<b/x/y>", 2, 2),
        ("<b\nx\ty\fz\r>", 3, 3),
        ("<b x=1 y='2' z=\"3\">", 3, 13),
        ("<b x='1'y=\"2\"z>", 3, 11),
        ("<b x=a/b y>", 2, 6),
        ("<b title=\"\u00e3\">", 1, 9)
      )
    do hasAttributes(html, count, characters)

  test("each space in a value counts as a word, also a space that is written as a code"):
    hasPoints("<b class=\"a b c\">", 30 + 13 + 2 * 30)
    hasPoints("<b class='a&#32;b'>", 30 + 15 + 30)
    hasPoints("<b x = 1>", 30 + 5 + 2 * 30)

  test("the words of a style don't count, and an address counts as one empty attribute"):
    hasPoints("<b STYLE=\"color: red\">", 30 + 18)
    hasPoints(s"<a HREF='https://exemplo.pt/?a=1&b=${"x" * 5_000} y'>", 30)
    hasPoints("<a href2='x'>", 30 + 9)

  test("text from Word or from a browser, and tracked links, are far within the limit"):
    val style = "margin: 0cm 0cm 8pt; line-height: 107%; font-size: 12pt; color: rgb(51, 51, 51); " +
      "font-family: Calibri, sans-serif; font-style: normal; font-variant-ligatures: normal; " +
      "font-variant-caps: normal; font-weight: 700; letter-spacing: normal; orphans: 2; " +
      "text-align: start; text-indent: 0px; text-transform: none; widows: 2; word-spacing: 0px; " +
      "-webkit-text-stroke-width: 0px; white-space: normal; background-color: white;"
    val address = "https://exemplo.pt/direto?utm_source=jornal&utm_medium=artigo&id=" + "a1" * 1_000
    val html = s"<p><strong style=\"$style\">Golo!</strong></p>" +
      s"<a href=\"$address\" target=\"_blank\" rel=\"noopener noreferrer\" class=\"link ext\">Ver</a>"
    assert(FormattingTags.areWithin(Limits().formatting, html * 800))

  test("a `>` in a quoted value does not end the tag"):
    hasAttributes("<b x=\">\" y z>", 3, 7)
    hasAttributes("<b x='\">' y z> a b c d", 3, 8)

  test("a quote sign that does not start a value hides nothing"):
    hasAttributes("<b a\"b c=\">\" x x x>", 5, 11)
    hasAttributes("<b \" x y> \"", 3, 3)
    hasAttributes("<b x=a\" y z> \"", 3, 6)
    // The first `=` is a name, so there is no value.
    hasAttributes("<b =\"> \"><i x y z>", 4, 5)

  test("a tag in a comment or in a value counts too, so nothing can hide a tag"):
    hasAttributes("<!-- <b x y> -->", 2, 2)
    hasAttributes("<img alt=\"<b x y>\">", 2, 2)

  test("a tag without an end counts up to the end of the text"):
    hasAttributes("<b x y", 2, 2)
    hasAttributes("<b x y=\"", 2, 4)
    hasAttributes("<b x y=", 2, 3)

  test("only opening formatting tags count"):
    val html = "<p x y><img a b c><br x></b x y><bold x><body x>a < b x <3 <b"
    assert(FormattingTags.areWithin(0, html))

  test("every formatting tag counts"):
    val names = "a b big code em font i nobr s small strike strong tt u"
    for name <- names.split(' ') do hasAttributes(s"<$name x>", 1, 1)

  test("only the 12 largest tags count, wherever they are"):
    hasAttributes("<b x>" * 12, 12, 12)
    hasAttributes("<b x>" * 100, 12, 12)
    hasAttributes("<b x>" * 20 + "<i x y z>" + "<b x>" * 20, 14, 14)

  test("never counts less than jsoup reads"):
    val random = Random(7)
    val pieces = Vector("<b", "<a", "<font ", ">", "\"", "'", "=", " ", "/", "x", "y", "z", "\n") ++
      Vector("<!--", "-->", "\u0000", "\u0001", "</b>", "<p>", "&#32;", "<script>", "ã", "href")
    // The points of one tag, from the attributes that jsoup found.
    def read(tag: Element): Int = tag.attributes.asScala.map { attribute =>
      val words = attribute.getValue.count(_.isWhitespace)
      if attribute.getKey == "href" then 30
      else 30 + attribute.getKey.length + attribute.getValue.length + 30 * words
    }.sum
    val found = Vector.fill(50_000) {
      val html = Vector.fill(random.between(3, 25))(pieces(random.nextInt(pieces.size))).mkString
      val tags = Jsoup.parseBodyFragment(html).select("a, b, font").asScala
      val most = tags.map(read).maxOption.getOrElse(0)
      if most > 0 then assert(!FormattingTags.areWithin(most - 1, html), html)
      most
    }
    assert(found.max >= 150)

  test("strange articles of the largest size take little time"):
    val size = Limits().content
    val parts = Seq("<", "<b", "<b ", "<b x='", "<b x=\"<b x='", "<b>", "<b" + " " * 200) ++
      Seq("<a href='<a href=\"", "<a href=" + "x" * 200)
    for part <- parts do
      val html = part * (size / part.length)
      val start = System.nanoTime
      val _ = FormattingTags.areWithin(Limits().formatting, html)
      assert(System.nanoTime - start < 5_000_000_000L, part.take(20))
