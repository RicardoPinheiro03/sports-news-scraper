package sportsnews.normalizer

import org.jsoup.Jsoup
import scala.jdk.CollectionConverters.*
import scala.util.Random

class FormattingTagsSuite extends munit.FunSuite:
  private def hasAttributes(html: String, count: Int): Unit =
    assert(FormattingTags.areWithin(count, html), s"more than $count: $html")
    assert(!FormattingTags.areWithin(count - 1, html), s"less than $count: $html")

  test("counts the attributes of a tag, however they are written"):
    for (html, count) <- Seq(
        ("<b x>", 1),
        ("<B X>", 1),
        ("<b/x/y>", 2),
        ("<b\nx\ty\fz\r>", 3),
        ("<b x=1 y='2' z=\"3\">", 3),
        ("<b x='1'y=\"2\"z>", 3),
        ("<b x=a/b y>", 2),
        ("<b title=\"\u00e3\">", 1)
      )
    do hasAttributes(html, count)

  test("the length of an attribute doesn't matter"):
    hasAttributes(s"<b class='${"golo " * 1_000}' id=${"x" * 5_000} title=\"a&#32;b\">", 3)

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

  /** Like the links and words of a real website, with much more than they need. */
  private val richLink = """<a href="https://x.pt/n/1" class="card__link related__link js-track" """ +
    """title="Benfica vence o Porto por dois a zero na Luz e sobe ao primeiro lugar da Liga" """ +
    """aria-label="Ler: Benfica vence o Porto por dois a zero na Luz e sobe ao primeiro lugar" """ +
    """data-track-category="artigo relacionado" data-track-action="clique no título" """ +
    """data-track-label="Benfica vence o Porto" data-id="1" data-position="3" """ +
    """target="_blank" rel="noopener noreferrer">"""
  private val richStrong = """<strong style="font-size: 12pt; color: rgb(51, 51, 51)" """ +
    """class="c-article__strong js-highlight font bold" data-id="1" lang="pt">"""

  test("many links and bold words with many long attributes are within the limit"):
    val html = s"<p>Texto ${richLink}link</a> e ${richStrong}golo</strong>.</p>" * 40
    assert(FormattingTags.areWithin(Limits().formatting, html))
    assert(FormattingTags.areWithin(Limits().formatting, richLink * 40 + richStrong * 40))

  test("a `>` in a quoted value does not end the tag"):
    hasAttributes("<b x=\">\" y z>", 3)
    hasAttributes("<b x='\">' y z> a b c d", 3)

  test("a quote sign that does not start a value hides nothing"):
    hasAttributes("<b a\"b c=\">\" x x x>", 5)
    hasAttributes("<b \" x y> \"", 3)
    hasAttributes("<b x=a\" y z> \"", 3)
    // The first `=` is a name, so there is no value.
    hasAttributes("<b =\"> \"><i x y z>", 4)

  test("a tag in a comment or in a value counts too, so nothing can hide a tag"):
    hasAttributes("<!-- <b x y> -->", 2)
    hasAttributes("<img alt=\"<b x y>\">", 2)

  test("a tag without an end counts up to the end of the text"):
    hasAttributes("<b x y", 2)
    hasAttributes("<b x y=\"", 2)
    hasAttributes("<b x y=", 2)

  test("only opening formatting tags count"):
    val html = "<p x y><img a b c><br x></b x y><bold x><body x>a < b x <3 <b"
    assert(FormattingTags.areWithin(0, html))

  test("every formatting tag counts"):
    val names = "a b big code em font i nobr s small strike strong tt u"
    for name <- names.split(' ') do hasAttributes(s"<$name x>", 1)

  test("only the 12 largest tags count, wherever they are"):
    hasAttributes("<b x>" * 12, 12)
    hasAttributes("<b x>" * 100, 12)
    hasAttributes("<b x>" * 20 + "<i x y z>" + "<b x>" * 20, 14)

  test("the largest link counts once, together with the 12 largest other tags"):
    hasAttributes("<a x y><a x y z><a x>", 3)
    hasAttributes("<a x y>" * 20 + "<b x>" * 20, 14)

  test("jsoup never copies more than one link into a paragraph, also with cells and wrong nesting"):
    val random = Random(7)
    val pieces = Vector("<a>", "<a>", "</a>", "<b>", "</b>", "<p>", "<div>", "</div>", "<table>") ++
      Vector("</table>", "<tr>", "<td>", "</td>", "<object>", "</object>", "<button>", "<svg>") ++
      Vector("<caption>", "<template>", "</template>", "<nobr>", "<li>", "<h2>", "x")
    for _ <- 1 to 20_000 do
      val start = Vector.fill(random.between(3, 40))(pieces(random.nextInt(pieces.size))).mkString
      def links(html: String) = Jsoup.parseBodyFragment(html).select("a").size
      assert(links(start + "<p>x") <= links(start) + 1, start)

  test("never counts less than jsoup reads"):
    val random = Random(7)
    val pieces = Vector("<b", "<a", "<font ", ">", "\"", "'", "=", " ", "/", "x", "y", "z", "\n") ++
      Vector("<!--", "-->", "\u0000", "\u0001", "</b>", "<p>", "&#32;", "<script>", "ã", "href")
    val found = Vector.fill(50_000) {
      val html = Vector.fill(random.between(3, 25))(pieces(random.nextInt(pieces.size))).mkString
      val tags = Jsoup.parseBodyFragment(html).select("a, b, font").asScala
      val most = tags.map(_.attributes.size).maxOption.getOrElse(0)
      if most > 0 then assert(!FormattingTags.areWithin(most - 1, html), html)
      most
    }
    assert(found.max >= 5)

  test("strange articles of the largest size take little time"):
    val size = Limits().content
    val parts = Seq("<", "<b", "<b ", "<b x='", "<b x=\"<b x='", "<b>", "<b" + " " * 200) ++
      Seq("<a href='<a href=\"", "<a href=" + "x" * 200)
    for part <- parts do
      val html = part * (size / part.length)
      val start = System.nanoTime
      val _ = FormattingTags.areWithin(Limits().formatting, html)
      assert(System.nanoTime - start < 5_000_000_000L, part.take(20))
