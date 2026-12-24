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

  // Each of the 12 copies has a long name to look at.
  private val longId = s"""id="${"-_a" * 263}""""

  /** jsoup compares each new tag with the last ones. Only the last attribute is different. */
  private def almostEqual(tags: Int, attributes: Int): String =
    val same = (1 until attributes).map(i => s"a$i").mkString(" ")
    "<p>x" + (2 to tags).map(i => s"<b $same z$i>").mkString

  private def attributes(count: Int): String = (1 to count).map(i => s"a$i").mkString(" ")

  /** The slowest articles that we accept, each one slow for another reason. */
  private def slow(limits: Limits): Vector[(String, String)] =
    val most = limits.formatting / formatting.size
    // Leaves room for a class and a link.
    val rest = attributes(most - 3)
    val nested = s"<a $rest class='x y'><b $rest><i $rest><u $rest><div><div><div>x"
    val cells = s"<table><tr><td><a $rest class='x y'>" + "<p>x" * 6
    Vector(
      "a long id" -> copied(limits.tags, longId),
      "many attributes" -> copied(limits.tags, attributes(most)),
      "many words" -> copied(limits.tags, s"""class="${"x " * 400}" $rest"""),
      "a very long class" -> copied(limits.tags, s"class=' ${"ad-x " * 15_000}'"),
      "a very long style" -> copied(limits.tags, s"style='${"; display:" * 7_500}'"),
      "a very long hidden value" -> copied(limits.tags, s"aria-hidden=' ${"x" * 75_000}'"),
      "different tags" -> almostEqual(limits.tags, most),
      "wrong nesting" -> nested * (limits.tags / 7),
      "wrong ends" -> (nested + "</a></b></i></u></div></div></div>" + "<p>x" * 6) * (limits.tags / 20),
      "links in cells" -> (copied(100, rest) + cells * (limits.tags / 10 - 10)),
      "copies in boxes" -> ("<p>x</p>" + "<div class=share>" * 200 +
        copied(limits.tags - 220, rest) + "golo " * 100)
    )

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
        copied(limits.tags, attributes(limits.formatting / 12 + 1)),
        // Without the limit, this one keeps the server busy for a long time.
        almostEqual(500, 325)
      )
      for html <- refused do
        assert(html.length <= limits.content)
        assertEquals(codes(client, html), Vector.fill(calls)(Code.INVALID_ARGUMENT))

      for (name, html) <- slow(limits) do
        assert(html.length <= limits.content && html.count(_ == '<') <= limits.tags, name)
        val start = System.nanoTime
        val answers = Future(codes(client, html))
        Thread.sleep(200)
        assertEquals(client.health(""), ServingStatus.SERVING)
        assertEquals(Await.result(answers, 60.seconds), Vector.fill(calls)(Code.OK), name)
        val time = (System.nanoTime - start).nanos
        assert(time < 8.seconds, s"$name took $time")

      // The most memory: all threads for big and for small articles work at the same time.
      val big = copied(limits.tags, attributes(limits.formatting / 12))
      val small = copied(limits.manyTags, attributes(limits.formatting / 12)) + "Ł golo " * 140_000
      val both = Seq(big, small).map(html => Future(codes(client, html)))
      assertEquals(Await.result(Future.sequence(both), 60.seconds).flatten.toSet, Set(Code.OK))

      assertEquals(client.health(""), ServingStatus.SERVING)
      assertEquals(client.call(article("<p>Golo.</p>")).map(_.blocks.size), Right(1))
      assert(server.isAlive)
