package sportsnews.normalizer

import sportsnews.normalizer.Block.{ItemList, Paragraph, Quote, Subheading}

class ContentCleanerTest extends munit.FunSuite:

  private def blocks(html: String): Vector[Block] = ContentCleaner.clean("abola", html).blocks

  /** The HTML is put inside an article element, as the scraper sends it. */
  private def check(name: String, inner: String)(expected: Block*)(using munit.Location): Unit =
    test(name):
      assertEquals(blocks(s"""<section id="article_body">$inner</section>"""), expected.toVector)

  /** For parts that must disappear: the text on both sides stays. */
  private def checkRemoved(name: String, part: String)(using munit.Location): Unit =
    check(s"removes $name", s"<p>Antes.</p>$part<p>Depois.</p>")(
      Paragraph("Antes."),
      Paragraph("Depois.")
    )

  private def checkKept(name: String, part: String)(expected: Block*)(using munit.Location): Unit =
    check(s"keeps $name", s"<p>Antes.</p>$part<p>Depois.</p>")(
      (Paragraph("Antes.") +: expected :+ Paragraph("Depois."))*
    )

  // Structure

  List("abola", "record", "outro").foreach: website =>
    test(s"reads a normal article of $website"):
      val html = """<section id="article_body"><h2>Noite de emoção</h2>
        |<p>A equipa começou bem.</p><blockquote>Não foi fácil.</blockquote></section>""".stripMargin
      assertEquals(
        ContentCleaner.clean(website, html),
        CleanContent(
          Vector(
            Subheading("Noite de emoção"),
            Paragraph("A equipa começou bem."),
            Quote("Não foi fácil.")
          ),
          Set.empty
        )
      )

  check("all heading levels are subheadings", (1 to 6).map(n => s"<h$n>Nível $n</h$n>").mkString)(
    (1 to 6).map(n => Subheading(s"Nível $n"))*
  )
  check(
    "one quote for each paragraph in a blockquote",
    "<blockquote><p>É bom.</p><p>À noite, <b>não</b>.</p>Fim</blockquote>"
  )(Quote("É bom."), Quote("À noite, não."), Quote("Fim"))
  check("a heading in a quote is still a quote", "<blockquote><h3>Olá</h3></blockquote>")(
    Quote("Olá")
  )
  check("lists", "<ul><li>Pão</li><li><p>Maçã</p><p>Pêra</p></li></ul><ol><li>Um</li></ol>")(
    ItemList(Vector("Pão", "Maçã Pêra"), false),
    ItemList(Vector("Um"), true)
  )
  check(
    "a nested list is flattened in order",
    "<ol><li>A<ul><li>B<ol><li>C</li></ol></li><li>D</li></ul>E</li><li>F</li></ol>"
  )(ItemList(Vector("A", "B", "C", "D", "E", "F"), true))
  check("text in a list but outside an item", "<ul>Zero<li>Um</li>Dois<div>Três</div></ul>")(
    ItemList(Vector("Zero", "Um", "Dois Três"), false)
  )
  check(
    "a list with a table and a quote",
    "<ul><li>A<blockquote>B</blockquote>" +
      "<table><tr><td>C</td><td>D</td></tr></table></li></ul>"
  )(
    ItemList(Vector("A B C | D"), false)
  )
  check("a list in a quote is a list", "<blockquote>A<ul><li>B</li></ul>C</blockquote>")(
    Quote("A"),
    ItemList(Vector("B"), false),
    Quote("C")
  )
  check("an item without a list", "<li>Um</li><li>Dois</li>")(Paragraph("Um"), Paragraph("Dois"))

  // Inline text

  check(
    "inline tags add no spaces and lose none",
    "<p><b>Ben</b>fica <i>e</i><u> o</u> H<sub>2</sub>O" +
      "<sup>2</sup> <small>ã</small><x-novo>õ</x-novo></p>"
  )(Paragraph("Benfica e o H2O2 ãõ"))
  check(
    "a link keeps its words",
    """<p>O <a href="https://example.test/x">Vitória</a>, sim.</p>"""
  )(
    Paragraph("O Vitória, sim.")
  )
  check("whitespace and line ends are one space", "<p>\n  Um\n\t dois&nbsp; três </p>")(
    Paragraph("Um dois três")
  )
  check("one br is a space", "<p>Um<br>dois <br/> três</p>")(Paragraph("Um dois três"))
  check("two br start a new paragraph", "<p>Um<br><br>dois<br> &nbsp;<br/><br>três<br><br></p>")(
    Paragraph("Um"),
    Paragraph("dois"),
    Paragraph("três")
  )
  check("two br in inline tags also do", "<p><b>Um<br></b><br><i>dois</i></p>")(
    Paragraph("Um"),
    Paragraph("dois")
  )
  check("a bold paragraph stays a paragraph", "<p><strong>Só negrito</strong></p>")(
    Paragraph("Só negrito")
  )

  // Text in unusual places

  check(
    "text outside of paragraphs",
    "Solto <b>um</b><div>dois<p>três</p>quatro</div>cinco<article>seis</article><x-y>sete</x-y>"
  )(
    Paragraph("Solto um"),
    Paragraph("dois"),
    Paragraph("três"),
    Paragraph("quatro"),
    Paragraph("cinco"),
    Paragraph("seis"),
    Paragraph("sete")
  )
  check("blocks inside inline tags", "<a>A<div>B</div>C</a><p>D<h2>E</h2>F</p>")(
    Paragraph("A"),
    Paragraph("B"),
    Paragraph("C"),
    Paragraph("D"),
    Subheading("E"),
    Paragraph("F")
  )
  check(
    "a table is one paragraph for each row",
    "<table><caption>Golos</caption><thead><tr>" +
      "<th>Equipa</th><th>Golos</th></tr></thead><tbody><tr><td><p>São</p><p>João</p></td>" +
      "<td>3</td></tr><tr><td></td><td> </td></tr></tbody></table>"
  )(
    Paragraph("Golos"),
    Paragraph("Equipa | Golos"),
    Paragraph("São João | 3")
  )
  check(
    "a table for layout keeps its parts",
    "<table><tr><td><h2>A</h2><p>B</p><p>C</p></td>" +
      "<td></td></tr></table>"
  )(Subheading("A"), Paragraph("B"), Paragraph("C"))
  check(
    "a table in a table loses nothing",
    "<table><tr><td>A<table><tr><td>B</td><td>C</td></tr>" +
      "</table></td><td>D</td></tr></table>"
  )(Paragraph("A B | C | D"))
  check(
    "other elements keep their words",
    "<dl><dt>Árbitro</dt><dd>Ninguém</dd></dl><pre>a\n  b</pre>" +
      "<details><summary>Mais</summary>Texto</details><xmp>x <div>y</xmp>"
  )(
    Paragraph("Árbitro"),
    Paragraph("Ninguém"),
    Paragraph("a b"),
    Paragraph("Mais"),
    Paragraph("Texto"),
    Paragraph("x <div>y")
  )
  check(
    "a figure loses only its image and caption",
    "<figure><img alt='x'><blockquote>Olá" +
      "</blockquote><figcaption>Foto</figcaption></figure>"
  )(Quote("Olá"))
  check(
    "empty parts are dropped",
    "<p></p><p> &nbsp; </p><h2><b></b></h2><ul><li> </li></ul>" +
      "<blockquote><br></blockquote><p>Um</p><hr><ul><li></li><li>Dois</li></ul>"
  )(
    Paragraph("Um"),
    ItemList(Vector("Dois"), false)
  )

  // Elements that never hold article text

  List(
    "script",
    "style",
    "noscript",
    "template",
    "title",
    "iframe",
    "object",
    "form",
    "button",
    "textarea",
    "svg",
    "video",
    "audio",
    "canvas",
    "nav",
    "aside",
    "figcaption"
  ).foreach(tag => checkRemoved(tag, s"<$tag>lixo</$tag>"))
  checkRemoved("select", "<select><option>lixo</option></select>")
  checkRemoved("input, embed and images", "<input value='lixo'><embed src='lixo'><img alt='lixo'>")
  checkRemoved("comments", "<!-- lixo --><![CDATA[lixo]]>")
  checkRemoved("hidden elements", "<p hidden>lixo</p><div hidden=''>lixo</div>")
  checkRemoved("aria-hidden elements", "<p aria-hidden='true'>lixo</p>")
  checkRemoved(
    "display:none",
    "<p style='color:red; DISPLAY : none !important'>lixo</p>" +
      "<span style='display:none'>lixo</span>"
  )
  checkKept(
    "visible elements",
    "<p aria-hidden='false' style='x-display:none;display:block'>A</p>"
  )(
    Paragraph("A")
  )
  check("a script in a word does not split it", "<p>Ben<script>x</script><!-- y -->fica</p>")(
    Paragraph("Benfica")
  )
  check("a video between two texts splits them", "Um.<video></video>Dois.")(
    Paragraph("Um."),
    Paragraph("Dois.")
  )

  // Boxes with an ad class or id

  checkRemoved("a box with an ad class", "<div class='box ad-top'><p>lixo</p></div>")
  checkRemoved("a box with an ad id", "<div id='pub_1'>lixo</div>")
  checkRemoved("a list of tags", "<ul class='tags'><li>lixo</li></ul>")
  checkRemoved(
    "inline ads alone on a line",
    "<div><a class='share'>lixo</a> " +
      "<span class='ad'>lixo<div>lixo</div></span></div>"
  )
  checkKept(
    "a word in a sentence with an ad class",
    "<p>O <a class='related'>Vitória</a> ganhou</p>"
  )(
    Paragraph("O Vitória ganhou")
  )
  checkKept(
    "similar classes",
    "<header class='header'>A</header><p class='lead'>B</p><p class='read-more-text'>C</p>" +
      "<p class='shadow publico'>D</p><div class='no-ads'>E</div>"
  )(Paragraph("A"), Paragraph("B"), Paragraph("C"), Paragraph("D"), Paragraph("E"))

  test("the root element is never removed because of its attributes"):
    val html = "\n<div class='ad related' id='pub' style='display:none' hidden><p>Olá</p></div>\n"
    assertEquals(blocks(html), Vector(Paragraph("Olá")))

  test("without one root element, every element can be an ad"):
    assertEquals(blocks("<p>Olá</p><div class='ad'>lixo</div>"), Vector(Paragraph("Olá")))
    assertEquals(blocks("Olá<div class='ad'>lixo</div>"), Vector(Paragraph("Olá")))

  // "Read also" lines

  List(
    "Leia também",
    "LER TAMBÉM:",
    "Veja tambem",
    "Ver também :",
    "Leia mais",
    "Leia ainda",
    "Saiba mais",
    "Relacionadas",
    "Notícias relacionadas"
  ).foreach: label =>
    checkRemoved(s"the line '$label'", s"<p><b>$label</b></p>")
    checkRemoved(
      s"'$label' with a link",
      s"<p><b>$label</b> <a href='/x'>Outra <i>notícia</i></a>.</p>"
    )
    checkRemoved(
      s"'$label' with a list",
      s"<h3>$label</h3><ul><li><a>Um</a></li><li><a>Dois</a> 12:30</li></ul>"
    )

  checkRemoved(
    "a label with links under it",
    "<p>Leia também:</p><p><a>Um</a></p><p>- <a>Dois</a></p>"
  )
  checkRemoved(
    "a label with links after line breaks",
    "<p>Leia também:<br>- <a>Um</a><br>- <a>Dois</a></p>"
  )
  checkRemoved("a label and title in one link", "<p><a>Leia também: outra notícia</a></p>")
  checkKept(
    "a label word in a sentence",
    "<p>Veja também o que disse o treinador sobre o jogo.</p>"
  )(
    Paragraph("Veja também o que disse o treinador sobre o jogo.")
  )
  checkKept("a sentence with a link in the middle", "<p>Leia mais <a>aqui</a> sobre o jogo.</p>")(
    Paragraph("Leia mais aqui sobre o jogo.")
  )
  checkKept("a linked sentence without a colon", "<p><a>Veja também o que disse</a></p>")(
    Paragraph("Veja também o que disse")
  )
  checkKept(
    "normal parts after a label",
    "<p>Saiba mais:</p><ul><li>Um</li></ul><p><a>Dois</a></p>"
  )(
    ItemList(Vector("Um"), false),
    Paragraph("Dois")
  )
  checkKept("a normal paragraph after a label", "<p>Saiba mais</p><p>O <a>jogo</a> acabou.</p>")(
    Paragraph("O jogo acabou.")
  )
  checkKept("a paragraph that is only a link", "<p><a>Uma ligação</a></p>")(
    Paragraph("Uma ligação")
  )

  List(
    "Publicidade",
    "PUB",
    "[pub]",
    "Continua depois da publicidade",
    "Subscreva a newsletter"
  ).foreach(line => checkRemoved(s"the line '$line'", s"<p>$line</p>"))
  checkKept("a sentence about ads", "<p>Publicidade nas camisolas rende mais.</p>")(
    Paragraph("Publicidade nas camisolas rende mais.")
  )
  checkKept(
    "ad words as an item or a cell",
    "<ul><li>Publicidade</li></ul>" +
      "<table><tr><td>Publicidade</td><td>3</td></tr></table>"
  )(
    ItemList(Vector("Publicidade"), false),
    Paragraph("Publicidade | 3")
  )

  // Bad input

  check("escaped HTML is only text", "<p>&lt;script&gt;alert(1)&lt;/script&gt; ção</p>")(
    Paragraph("<script>alert(1)</script> ção")
  )
  check("tags that are not closed", "<p>Um<p>Dois <b>três<h2>Quatro")(
    Paragraph("Um"),
    Paragraph("Dois três"),
    Subheading("Quatro")
  )

  test("a page without article text gives no blocks"):
    List("", "   ", "<section></section>", "<div><script>x()</script><img src='x'></div>").foreach:
      html =>
        assertEquals(ContentCleaner.clean("record", html), CleanContent(Vector.empty, Set.empty))

  // The expected warnings come from TextCleaner, because it decides when a letter is lost.
  private val lost = "Posi\uFFFD\uFFFDo"

  test("the warnings of all kept parts are joined"):
    List(s"<p>Um</p><p>$lost</p>", s"<h2>$lost</h2>", s"<ul><li>Um</li><li>$lost</li></ul>")
      .foreach: html =>
        assertEquals(ContentCleaner.clean("abola", html).warnings, TextCleaner.clean(lost).warnings)

  test("a removed part gives no warning"):
    val html = s"<p>Um</p><p>Leia mais: <a>$lost</a></p><div class='ad'>$lost</div>"
    assertEquals(
      ContentCleaner.clean("abola", html),
      CleanContent(Vector(Paragraph("Um")), Set.empty)
    )

  private val deep = 100000

  /** All words of the result, to check that nothing is lost or doubled. */
  private def words(html: String): Vector[String] =
    blocks(html)
      .flatMap:
        case Paragraph(text)    => Vector(text)
        case Subheading(text)   => Vector(text)
        case Quote(text)        => Vector(text)
        case ItemList(items, _) => items
      .flatMap(_.split("[ |]+"))

  List("div", "b", "a", "span", "x-y", "p", "blockquote", "h2", "ul", "ul><li", "table><tr><td")
    .foreach: tag =>
      test(s"very deep nesting of <$tag> keeps the text"):
        val html = s"<p>início</p>${s"<$tag>".repeat(deep)}meio<p>fim</p>"
        // A table moves text that is not in a cell to the front, as a browser does.
        assertEquals(words(html).sorted, Vector("fim", "início", "meio"))

  test("text at every depth keeps its order"):
    val html =
      (1 to 2000).map(n => s"<div>a$n ").mkString + (1 to 2000).map(n => s"</div>b$n ").mkString
    assertEquals(words(html).toSet.size, 4000)
    assertEquals(
      words(html),
      ((1 to 2000).map(n => s"a$n") ++ (1 to 2000).map(n => s"b$n")).toVector
    )

  test("a script below the depth limit does not become text"):
    assertEquals(words("<div>".repeat(5000) + "<script>lixo()</script>fim"), Vector("fim"))

  test("nested tables with more cells keep all words"):
    val html = "<table><tr><td>x</td><td>".repeat(5000) + "fim"
    assertEquals(words(html), Vector.fill(5000)("x") :+ "fim")

  // Quadratic work on this input would take minutes, so the limit can be far from the normal time.
  List(
    "one text" -> "çã é ".repeat(200000),
    "only spaces" -> " ".repeat(1000000),
    "small paragraphs" -> "<p>é</p>".repeat(125000),
    "small bold words" -> "<b>é</b> ".repeat(110000),
    "line breaks" -> "<br>".repeat(250000),
    "text and line breaks" -> "é<br><br>".repeat(110000),
    "inline ads" -> "<a class=ad>x</a>".repeat(58000),
    "list items" -> "<li>é".repeat(200000),
    "one list" -> ("<ul>" + "<li>é".repeat(200000)),
    "one row" -> ("<table><tr>" + "<td>é".repeat(200000)),
    "open brackets" -> "<".repeat(1000000),
    "one long class" -> s"<p>a<p class='${"ad-x ".repeat(200000)}'>b",
    "labels" -> "<p>Leia mais<p><a>x</a>".repeat(43000)
  ).foreach: (name, html) =>
    test(s"a million characters: $name"):
      val start = System.nanoTime()
      val _ = blocks(html)
      val seconds = (System.nanoTime() - start) / 1e9
      assert(seconds < 15, s"took $seconds seconds")

  test("a small stack is enough for the deepest page"):
    @volatile var found = Vector.empty[String]
    val html = "<ul><li><b>".repeat(deep) + "fim"
    val thread = Thread(null, () => found = words(html), "small-stack", 512 * 1024)
    thread.start()
    thread.join()
    assertEquals(found, Vector("fim"))
