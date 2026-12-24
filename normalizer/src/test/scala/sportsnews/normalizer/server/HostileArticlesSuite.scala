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

  /** jsoup copies the last 12 open formatting tags, with all their attributes, into each new
    * paragraph. It keeps 512 attributes for each tag. This is the most memory for each `<`.
    */
  private def worst(tags: Int): String =
    val names =
      Vector("b", "i", "u", "s", "em", "big", "code", "font", "small", "strike", "strong", "tt")
    val open = names.map(name => s"<$name ${(1 to 512).map(i => s"a$i").mkString(" ")}>").mkString
    val start = s"<p>$open"
    start + "<p>x" * (tags - start.count(_ == '<'))

  test("parallel hostile articles get clean answers, and the server lives on"):
    withSmallServer: (server, client) =>
      val tooManyTags = "<b>x<p>" * 142_857
      assertEquals(codes(client, tooManyTags), Vector.fill(calls)(Code.INVALID_ARGUMENT))

      // The most tags of all, and the most tags that need not wait for their turn.
      for tags <- Seq(Limits().tags, Limits().manyTags) do
        val answers = Future(codes(client, worst(tags)))
        Thread.sleep(200)
        assertEquals(client.health(""), ServingStatus.SERVING)
        assertEquals(Await.result(answers, 60.seconds), Vector.fill(calls)(Code.OK))

      assertEquals(client.health(""), ServingStatus.SERVING)
      assertEquals(client.call(article("<p>Golo.</p>")).map(_.blocks.size), Right(1))
      assert(server.isAlive)
