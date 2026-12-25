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

  checkRemoved("a box with an ad class", "<div class='box ad-slot'><p>lixo</p></div>")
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

  List(
    "<h2 id='comentarios-de-amorim'>Texto</h2>",
    "<h2 id='projeto-social-do-benfica'>Texto</h2>",
    "<h2 id='newsletter'>Texto</h2>",
    "<h3 class='publicidade'>Texto</h3>"
  ).foreach(html => checkKept(s"the heading $html", html)(Subheading("Texto")))

  List(
    "post tag-responsabilidade-social",
    "article-body has-social-share",
    "article-body js-ad-target",
    "article-body banner-top-margin",
    "pub-date",
    "social-media-post",
    "ad article-body",
    "publicidade article-text",
    "related texto"
  ).foreach: name =>
    checkKept(s"a box with the class '$name'", s"<div class='$name'><p>Texto</p></div>")(
      Paragraph("Texto")
    )

  private val longText = "Não é lixo. ".repeat(20).trim

  checkKept(
    "a box with much text outside links",
    s"<div class='related'><p>$longText</p></div><div id='social'>$longText</div>"
  )(Paragraph(longText), Paragraph(longText))
  checkRemoved(
    "a box with much text in links",
    s"<div class='related'><b>Mais</b> <a>$longText</a><a><b>$longText</b></a></div>"
  )
  checkRemoved(
    "a box with much text that is never shown",
    s"<div class='newsletter'>Assine<form>$longText</form><p hidden>$longText</p></div>"
  )
  // The form of the real pages of 2026-12-25, with other words.
  private val card =
    "<div><a class='group/article relative' href='/x'><div class='flex flex-col'>" +
      "<div class='flex flex-row'>Liga</div>Outra notícia</div></a></div>"
  checkRemoved("a card with another article of A Bola", card)
  test("keeps such a card on another website, where it is not known"):
    assertEquals(
      ContentCleaner.clean("record", s"<div><p>Antes.</p>$card</div>").blocks,
      Vector(Paragraph("Antes."), Paragraph("Liga"), Paragraph("Outra notícia"))
    )
  checkRemoved("two such cards", card + card)
  check("removes such a card inside a paragraph", s"<p>Antes.$card</p><p>Depois.</p>")(
    Paragraph("Antes."),
    Paragraph("Depois.")
  )
  check(
    "keeps a link with the name of a card in a sentence",
    "<p>O <a class='group/article' href='/x'>Benfica</a> ganhou.</p>"
  )(Paragraph("O Benfica ganhou."))
  checkKept(
    "a card with much text, for example when its link is never closed",
    s"<a class='group/article'><div>$longText</div></a>"
  )(Paragraph(longText))
  check(
    "removes only the link of an Instagram post",
    "<blockquote class='instagram-media'><a href='/x'><div><div>Ver esta publicação no Instagram" +
      "</div></div></a><p>Foi uma honra.</p><p><a href='/x'>Uma publicação de alguém</a></p>" +
      "</blockquote>"
  )(Quote("Foi uma honra."), Quote("Uma publicação de alguém"))
  checkKept(
    "the words of a post on X",
    "<div class='embed'><blockquote class='twitter-tweet'><p>Que jogo!</p>Alguém (@x)</blockquote></div>"
  )(Quote("Que jogo!"), Quote("Alguém (@x)"))
  checkRemoved("an advert with much text", s"<div class='publicidade'><p>$longText</p></div>")
  checkRemoved("a heading in an ad box", "<div id='div-gpt-ad-123-0'><h2>lixo</h2></div>")

  checkRemoved("an advert with a general name", "<div class='ad-container content'>lixo</div>")
  checkRemoved("an advert with a general id", "<div class='ad-top' id='body'>lixo</div>")
  checkKept("a box with a general name", "<div class='related content'>Um golo.</div>")(
    Paragraph("Um golo.")
  )
  checkKept("an article name with an advert name", "<div class='ad-slot article-body'>Um.</div>")(
    Paragraph("Um.")
  )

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

  checkKept(
    "a list with sentences or results after a label",
    "<h3>Saiba mais</h3><ul><li>O <a>Benfica</a> venceu por 2-0 em casa.</li></ul>" +
      "<h3>Saiba mais</h3><ul><li><a>Benfica</a> 2-0 <a>Porto</a></li></ul>" +
      "<h3>Saiba mais</h3><ul><li><a>Um</a></li><li>Dois</li></ul>"
  )(
    ItemList(Vector("O Benfica venceu por 2-0 em casa."), false),
    ItemList(Vector("Benfica 2-0 Porto"), false),
    ItemList(Vector("Um", "Dois"), false)
  )
  checkRemoved(
    "links with a time or a date after a label",
    "<p>Saiba mais</p><ul><li>12h30 | <a>Um</a></li><li><a>Dois</a> – 24/12/2026, 9:05</li></ul>" +
      "<p>24/12 <a>Três</a></p>"
  )
  checkRemoved(
    "subheadings that are only links after a label",
    "<h2>Leia também</h2><h3><a>Um</a></h3><p><a>Dois</a></p><h3><a>Três</a></h3>"
  )
  checkKept(
    "a linked subheading after a label in a paragraph",
    "<p>Leia também:</p><p><a>Outra notícia</a></p><h2><a href=\"#onze\">O onze do Benfica</a></h2>" +
      "<p><a>Fim.</a></p>"
  )(Subheading("O onze do Benfica"), Paragraph("Fim."))
  checkKept("a normal subheading after a label", "<h2>Leia também</h2><h3>O <a>jogo</a></h3>")(
    Subheading("O jogo")
  )
  checkRemoved(
    "links after a label and an empty part with a hidden character",
    "<p>Leia também</p><p>&#8203;</p><p>Â&nbsp;</p><p><a>Um</a></p>"
  )

  // Lines between line breaks

  private def checkLines(name: String, lines: String)(expected: String*)(using
      munit.Location
  ): Unit = check(s"lines: $name", s"<p>$lines</p>")(expected.map(Paragraph(_))*)

  checkLines("an ad line", "Um golo.<br>PUB<br>Dois.")("Um golo. Dois.")
  checkLines("an ad line without full stops", "Um golo<br><b>PUB</b><br>Dois")("Um golo Dois")
  checkLines("a label with a link", "Um golo.<br>Leia também: <a>Outra</a><br>Dois.")(
    "Um golo. Dois."
  )
  checkLines(
    "a label with links under it",
    "Um.<br>Leia também<br><a>A</a><br>- <a>B</a><br>Dois."
  )(
    "Um. Dois."
  )
  checkLines("an ad line at the start and at the end", "PUB<br>Um.<br>Publicidade")("Um.")
  checkLines("only ad lines", "PUB<br>Publicidade")()
  checkLines("a label at the end, with links in the next part", "Um.<br>Saiba mais</p><p><a>A</a>")(
    "Um."
  )
  checkLines("ad words in the middle of a sentence", "O dinheiro da<br>publicidade<br>subiu.")(
    "O dinheiro da publicidade subiu."
  )
  checkLines("the last word of a sentence", "O clube vive de<br>publicidade.")(
    "O clube vive de publicidade."
  )
  checkLines("the first word of a sentence", "É assim.<br>Publicidade<br>nas camisolas rende.")(
    "É assim. Publicidade nas camisolas rende."
  )
  checkLines(
    "a label that starts a sentence",
    "É assim.<br>Leia mais<br><a>aqui</a><br>sobre isto."
  )(
    "É assim. Leia mais aqui sobre isto."
  )
  checkLines("a link on its own line", "Um.<br><a>Dois</a><br>Três.")("Um. Dois Três.")

  // Captions

  checkKept(
    "the speaker under a quote",
    "<figure><blockquote><p>Vamos ganhar</p></blockquote><figcaption>— Rui <b>Costa</b></figcaption>" +
      "</figure>"
  )(Quote("Vamos ganhar"), Paragraph("— Rui Costa"))
  List("<img src='x'>", "<picture></picture>", "<video></video>").foreach: media =>
    checkKept(
      s"a quote but not the caption of $media",
      s"<figure>$media<blockquote>Olá</blockquote><figcaption>Foto</figcaption></figure>"
    )(Quote("Olá"))
  checkRemoved(
    "a caption without a quote",
    "<figure><figcaption>Foto</figcaption></figure><figure><blockquote></blockquote><figure>" +
      "<figcaption>Foto</figcaption></figure></figure>"
  )

  // Broken letters

  check(
    "a broken à keeps its space until it is repaired",
    "<p>\n Ã\u00a0 noite, Ã\u00a0s 20h,\n SÃ³Â\u00a0um golo \n</p><p>Ã&nbsp;noite</p>" +
      "<h2>Dali Ã&nbsp;</h2><ul><li>Ã&nbsp;\n tarde</li><li>Ã&nbsp;</li></ul>" +
      "<table><tr><td>Ã&nbsp;</td><td>Â&nbsp;</td><td>Ã&nbsp;s 20h</td></tr></table>"
  )(
    Paragraph("à noite, às 20h, Só um golo"),
    Paragraph("à noite"),
    Subheading("Dali à"),
    ItemList(Vector("à tarde", "à"), false),
    Paragraph("à | às 20h")
  )
  checkRemoved(
    "a broken label",
    "<p>Leia tambÃ©m:Â&nbsp;<a>Um</a></p><p>Ver tambÃ©m</p><p>â€“ <a>Dois</a></p>"
  )
  check("line ends in the source are spaces", "<p>Um\r\ndois\ftrês<a>\nquatro</a>\n</p>")(
    Paragraph("Um dois três quatro")
  )

  test("a byte order mark before the root element is not text"):
    assertEquals(blocks("\ufeff<div class='ad'>Olá</div>"), Vector(Paragraph("Olá")))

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
    "nested lists" -> ("<ul>".repeat(250) + "<li>x".repeat(195000)),
    "nested list items" -> ("<ul><li>".repeat(125) + "<li>x".repeat(195000)),
    "nested tables" -> ("<table><tr><td>".repeat(80) + "<p>x".repeat(240000)),
    "nested rows" -> ("<table><tr><td>a<td>".repeat(80) + "<p>x".repeat(240000)),
    "nested figures" -> ("<figure>".repeat(250) + "<p>x".repeat(240000)),
    "captions" -> ("<figure>" + "<figcaption>x".repeat(75000) + "<blockquote>x"),
    "nested boxes" -> ("<div class=related>".repeat(250) + "<a>x</a>".repeat(120000) + longText),
    "lines" -> "PUB<br>x.<br>".repeat(75000),
    "one row" -> ("<table><tr>" + "<td>é".repeat(200000)),
    "open brackets" -> "<".repeat(1000000),
    "one long class" -> s"<p>a<p class='${"ad-x ".repeat(200000)}'>b",
    "labels" -> "<p>Leia mais<p><a>x</a>".repeat(43000)
  ).foreach: (name, html) =>
    test(s"a million characters: $name"):
      val start = System.nanoTime()
      val _ = blocks(html)
      val seconds = (System.nanoTime() - start) / 1e9
      assert(seconds < 3, s"took $seconds seconds")

  test("a small stack is enough for the deepest page"):
    @volatile var found = Vector.empty[String]
    val html = "<ul><li><b>".repeat(deep) + "fim"
    val thread = Thread(null, () => found = words(html), "small-stack", 512 * 1024)
    thread.start()
    thread.join()
    assertEquals(found, Vector("fim"))
