package sportsnews.normalizer.server

import io.grpc.Status.Code
import scala.concurrent.duration.*
import sportsnews.normalizer.*
import sportsnews.normalizer.v1.normalizer as proto
import sportsnews.normalizer.v1.normalizer.Block.Kind

/** The real server with the real cleaners, called as the middleware does. The article is made up.
  */
class WholeAppSuite extends munit.FunSuite:

  private def withClient(test: TestClient => Unit): Unit =
    val normalizer = Normalizer(TextCleaner.clean, ContentCleaner.clean)
    val server = NormalizerServer.start(0, normalizer.normalize, normalizer.isBig, _ => ())
    val client = TestClient(server.port)
    try test(client)
    finally
      client.close()
      server.stop(5.seconds)

  test("a messy free article comes back clean, with the same words in the same order"):
    withClient: client =>
      val html =
        """<section id="article_body">
          |<h2>Noite de emo&ccedil;&atilde;o</h2>
          |<p>A equipa da <b>Invicta</b> come&ccedil;ou&nbsp;bem.</p>
          |<div class="publicidade">Compre já</div>
          |<p>Leia tamb&eacute;m: <a href="https://example.com/x">Outra not&iacute;cia</a></p>
          |<blockquote>N&atilde;o foi f&aacute;cil.</blockquote>
          |<ul><li>Avan&ccedil;ado</li><li>M&eacute;dio</li></ul>
          |<script>alert("x")</script>
          |<p>Mostra &lt;script&gt; como texto.</p>
          |</section>""".stripMargin
      val title = "  Vit&oacute;ria na \u201cestreia\u201d inventada "
      val answer = client.call(RawArticle("abola", title, Some(html), Some(false)))
      assertEquals(answer.map(_.title), Right("Vitória na \u201cestreia\u201d inventada"))
      assertEquals(
        answer.map(_.blocks.map(_.kind)),
        Right(
          Seq(
            Kind.Subheading(proto.Subheading("Noite de emoção")),
            Kind.Paragraph(proto.Paragraph("A equipa da Invicta começou bem.")),
            Kind.Quote(proto.Quote("Não foi fácil.")),
            Kind.List(proto.List(Seq("Avançado", "Médio"), ordered = false)),
            Kind.Paragraph(proto.Paragraph("Mostra <script> como texto."))
          )
        )
      )

  test("a premium article gives only its title"):
    withClient: client =>
      val answer = client.call(RawArticle("record", "Só título", Some("<p>Pago</p>"), Some(true)))
      assertEquals(answer.map(a => (a.title, a.blocks)), Right(("Só título", Seq.empty)))

  test("a free article with only ads is an error, because the layout has probably changed"):
    withClient: client =>
      val html = """<section><div class="publicidade">Compre já</div><p>PUB</p></section>"""
      val answer = client.call(RawArticle("record", "Título", Some(html), Some(false)))
      assertEquals(answer.left.map(_.getCode), Left(Code.FAILED_PRECONDITION))

  test("a lost letter gives a warning"):
    withClient: client =>
      val answer =
        client.call(RawArticle("abola", "Jo\ufffdo marca", Some("<p>Golo.</p>"), Some(false)))
      assertEquals(answer.map(_.title), Right("Jo\ufffdo marca"))
      assertEquals(answer.map(_.warnings), Right(Seq(proto.Warning.WARNING_LOST_CHARACTERS)))
