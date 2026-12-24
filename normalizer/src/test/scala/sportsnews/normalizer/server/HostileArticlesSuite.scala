package sportsnews.normalizer.server

import io.grpc.Status.Code
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import java.lang.ProcessBuilder.Redirect
import java.net.ServerSocket
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Try
import scala.util.Using
import sportsnews.normalizer.*

/** The real app in its own Java, with the memory that it gets in a container of 512 MB. Without
  * this small memory, the test would not see an article that needs too much of it.
  */
class HostileArticlesSuite extends munit.FunSuite:
  private given ExecutionContext = ExecutionContext.global

  private val calls = 8

  private def withSmallServer(test: (Process, TestClient) => Unit): Unit =
    val port = Using.resource(ServerSocket(0))(_.getLocalPort)
    val builder = ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString,
      "-Xmx256m",
      // The collector that Java chooses in such a small container.
      "-XX:+UseSerialGC",
      // A container can see all CPUs of a large machine.
      "-XX:ActiveProcessorCount=16",
      "-XX:+ExitOnOutOfMemoryError",
      "-cp",
      System.getProperty("java.class.path"),
      "sportsnews.normalizer.server.Main"
    ).redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD)
    builder.environment.put("NORMALIZER_PORT", port.toString)
    val server = builder.start()
    val client = TestClient(port)
    try
      val deadline = 20.seconds.fromNow
      while Try(client.health("")).isFailure && deadline.hasTimeLeft() do Thread.sleep(50)
      test(server, client)
    finally
      client.close()
      server.destroyForcibly().waitFor(10, SECONDS)

  private def article(html: String) = RawArticle("jornal", "Título", Some(html), Some(false))

  /** The code of each answer. All calls are sent at the same time. */
  private def codes(client: TestClient, html: String): Vector[Code] =
    val answers = Vector.fill(calls)(Future(client.call(article(html))))
    Await
      .result(Future.sequence(answers), 60.seconds)
      .map(_.fold(_.getCode, _ => Code.OK))

  private val formatting =
    Vector("b", "i", "u", "s", "em", "big", "code", "font", "small", "strike", "strong", "tt")

  /** jsoup copies the last 12 open formatting tags, with all their attributes, into each new
    * paragraph.
    */
  private def copied(tags: Int, attributes: String): String =
    val open = formatting.map(name => s"<$name $attributes>").mkString
    s"<p>$open" + "<p>x" * (tags - formatting.size - 1)

  // Almost as many points as one of 12 tags can have. This is the slowest one that we know.
  private val longId = s"""id="${"-_a" * 263}""""

  /** jsoup compares each new tag with up to 512 open ones. Only the last attribute is different. */
  private def almostEqual(tags: Int, attributes: Int): String =
    val same = (1 until attributes).map(i => s"a$i").mkString(" ")
    "<p>x" + (2 to tags).map(i => s"<b $same z$i>").mkString

  /** Made up, but with the markup of a real live blog with text from Word and tracked links. */
  private def liveBlog(tags: Int): String =
    def entry(minute: Int) =
      s"""<div class="entry" id="e$minute"><p>""" +
        s"""<strong style="font-size: 12pt; font-family: Arial, sans-serif;">$minute'</strong> """ +
        "<em>Remate</em> de longe, à figura do guarda-redes. A bancada já assobia.</p>" +
        s"""<p>Leia a <a href="https://exemplo.pt/jogo/lance-$minute?utm_source=direto&""" +
        """utm_medium=artigo" target="_blank" rel="noopener noreferrer" class="link">ficha</a>""" +
        " do jogo.</p></div>"
    (1 to tags / entry(1).count(_ == '<')).map(entry).mkString

  test("parallel long live blogs and hostile articles get answers, and the server lives on"):
    withSmallServer: (server, client) =>
      val blog = liveBlog(5_000)
      assert(blog.count(_ == '<') > 4_900)
      val blogs = Vector.fill(calls)(Future(client.call(article(blog)).map(_.blocks.size)))
      assertEquals(
        Await.result(Future.sequence(blogs), 60.seconds),
        Vector.fill(calls)(Right(blog.sliding(3).count(_ == "<p>")))
      )

      val limits = Limits()
      val refused = Seq(
        "<b>x<p>" * 142_857,
        // Without the limit for formatting tags, these two keep the server busy for a long time.
        copied(limits.tags, s"""class="${"x " * 400}""""),
        almostEqual(500, 325)
      )
      for html <- refused do
        assert(html.length <= limits.content)
        assertEquals(codes(client, html), Vector.fill(calls)(Code.INVALID_ARGUMENT))

      val start = System.nanoTime
      val answers = Future(codes(client, copied(limits.tags, longId)))
      Thread.sleep(200)
      assertEquals(client.health(""), ServingStatus.SERVING)
      assertEquals(Await.result(answers, 60.seconds), Vector.fill(calls)(Code.OK))
      assert((System.nanoTime - start).nanos < 8.seconds)

      assertEquals(client.health(""), ServingStatus.SERVING)
      assertEquals(client.call(article("<p>Golo.</p>")).map(_.blocks.size), Right(1))
      assert(server.isAlive)
