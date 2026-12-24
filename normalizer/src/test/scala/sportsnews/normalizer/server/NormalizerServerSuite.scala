package sportsnews.normalizer.server

import io.grpc.Status.Code
import io.grpc.StatusRuntimeException
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Await
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import sportsnews.normalizer.*
import sportsnews.normalizer.v1.normalizer as proto

/** The real server on a free port, called over real gRPC. Only the cleaners are fakes. */
class NormalizerServerSuite extends munit.FunSuite:
  private type Clean = String => CleanContent

  private val accents = "ãõç áàâ éê í óô ú ÃÕÇ ÁÀÂ ÉÊ Í ÓÔ Ú «ção» – €"
  private val allBlocks = Vector(
    Block.Subheading("Antevisão"),
    Block.Paragraph(accents),
    Block.Quote("Não há jogos fáceis"),
    Block.ItemList(Vector("Avançado", "Médio"), ordered = true)
  )
  private val simple: Clean = _ => CleanContent(allBlocks, Set.empty)

  private final class Running(server: NormalizerServer, lines: ConcurrentLinkedQueue[String]):
    private val stopped = AtomicBoolean()
    val port: Int = server.port
    val client = TestClient(server.port)
    def log: Vector[String] = lines.asScala.toVector
    def stop(patience: FiniteDuration): Unit =
      if !stopped.getAndSet(true) then server.stop(patience)

  private def withServer(clean: Clean, cpus: Int = 2)(test: Running => Unit): Unit =
    val lines = ConcurrentLinkedQueue[String]()
    val normalizer =
      Normalizer(raw => CleanText(raw.trim, Set.empty), (_, html) => clean(html))
    val server = NormalizerServer.start(
      0,
      normalizer.normalize,
      normalizer.isBig,
      line =>
        val _ = lines.add(line)
      ,
      cpus
    )
    val running = Running(server, lines)
    try test(running)
    finally
      running.client.close()
      running.stop(5.seconds)

  private def free(content: String = "<p>texto</p>", title: String = "Título") =
    RawArticle("jornal", title, Some(content), Some(false))

  test("a free article comes back with all kinds of parts and all accents"):
    withServer(simple): running =>
      val answer = running.client.call(free(title = s" $accents ")).fold(s => fail(s"$s"), identity)
      assertEquals(answer.title, accents)
      assertEquals(
        answer.blocks.map(_.kind),
        Seq(
          proto.Block.Kind.Subheading(proto.Subheading("Antevisão")),
          proto.Block.Kind.Paragraph(proto.Paragraph(accents)),
          proto.Block.Kind.Quote(proto.Quote("Não há jogos fáceis")),
          proto.Block.Kind.List(proto.List(Seq("Avançado", "Médio"), ordered = true))
        )
      )
      assertEquals(answer.warnings, Seq.empty)

  test("accents in the request reach the cleaner unchanged"):
    withServer(html => CleanContent(Vector(Block.Paragraph(html)), Set.empty)): running =>
      val answer = running.client.call(free(content = accents))
      assertEquals(answer.map(_.blocks.map(_.getParagraph.text)), Right(Seq(accents)))

  test("a warning reaches the client and the log"):
    withServer(_ => CleanContent(allBlocks, Set(Warning.LostCharacters))): running =>
      val answer = running.client.call(free())
      assertEquals(answer.map(_.warnings), Right(Seq(proto.Warning.WARNING_LOST_CHARACTERS)))
      assert(running.log.exists(_.contains("warnings=LostCharacters")), running.log)

  test("a premium article gives only the title"):
    withServer(simple): running =>
      val premium = free().copy(isPremium = Some(true))
      assertEquals(running.client.call(premium), Right(proto.NormalizeResponse("Título")))

  test("premium not known and no content differs from empty content"):
    withServer(_ => CleanContent(Vector.empty, Set.empty)): running =>
      val unknown = free().copy(isPremium = None)
      assertEquals(
        running.client.call(unknown.copy(content = None)),
        Right(proto.NormalizeResponse("Título"))
      )
      assertEquals(
        running.client.call(unknown.copy(content = Some(""))).left.map(_.getCode),
        Left(Code.FAILED_PRECONDITION)
      )

  test("each problem has its own code and a message without article text"):
    withServer(_ => CleanContent(Vector.empty, Set.empty)): running =>
      def problem(raw: RawArticle) =
        running.client.call(raw).left.map(status => (status.getCode, status.getDescription))
      assertEquals(
        problem(free(title = "  ")),
        Left((Code.INVALID_ARGUMENT, "the title is empty after cleaning"))
      )
      assertEquals(
        problem(free(title = "á" * 1_001)),
        Left((Code.INVALID_ARGUMENT, "title is longer than 1000 characters"))
      )
      assertEquals(
        problem(free(content = "á" * 1_000_001)),
        Left((Code.INVALID_ARGUMENT, "content is longer than 1000000 characters"))
      )
      assertEquals(
        problem(free(content = "<p>á" * 5_001)),
        Left((Code.INVALID_ARGUMENT, "content has more than 5000 HTML tags"))
      )
      val attributes = (1 to 400).map(i => s"a$i").mkString(" ")
      assertEquals(
        problem(free(content = s"<b $attributes>golo</b>")),
        Left((Code.INVALID_ARGUMENT, NormalizeError.TooManyAttributes.message))
      )
      assertEquals(
        problem(free()),
        Left((Code.FAILED_PRECONDITION, "a free article has no content after cleaning"))
      )

  test("a message of more than 4 MB is refused, and the server still works"):
    var cleaned = false
    val spy: Clean = html =>
      cleaned = true
      simple(html)
    withServer(spy): running =>
      val answer = running.client.call(free(content = "a" * (4 * 1024 * 1024 + 1)))
      assertEquals(answer.left.map(_.getCode), Left(Code.RESOURCE_EXHAUSTED))
      assert(!cleaned)
      assert(running.client.call(free()).isRight)

  test("one line for each call, without title or text"):
    withServer(simple): running =>
      assert(running.client.call(free("<p>golo do João</p>", "Vitória")).isRight)
      assertEquals(running.log.size, 1)
      val expected = "website=jornal code=OK parts=4 warnings= ms=\\d+"
      assert(running.log.head.matches(expected), running.log)

  test("an exception or a stack overflow gives INTERNAL, and its text goes nowhere"):
    val secret = "golo do João"
    val failures = Seq[Clean](
      html => throw IllegalStateException(html),
      html => throw StackOverflowError(html)
    )
    for clean <- failures do
      // Standard error too: gRPC writes its own log there.
      val errors = ByteArrayOutputStream()
      val before = System.err
      System.setErr(PrintStream(errors, true))
      try
        withServer(clean): running =>
          val status = running.client.call(free(secret, secret)).left.toOption.get
          assertEquals(status.getCode, Code.INTERNAL)
          assertEquals(status.getDescription, "unexpected error in the normalizer")
          assert(running.log.exists(_.startsWith("error=java.lang.")), running.log)
          assert(running.log.exists(_.contains("code=INTERNAL")), running.log)
          assert(!running.log.exists(_.contains("golo")), running.log)
      finally System.setErr(before)
      assert(!errors.toString.contains("golo"), errors.toString)

  test("calls are cleaned at the same time"):
    // Each call waits here for the other one, so this works only in parallel.
    val both = CyclicBarrier(2)
    val clean: Clean = html =>
      both.await(10, SECONDS)
      CleanContent(Vector(Block.Paragraph(html)), Set.empty)
    withServer(clean, cpus = 2): running =>
      val answers = Vector("um", "dois").map(text => running.client.send(free(text)))
      val texts = answers.map(answer => Await.result(answer, 20.seconds).blocks.head)
      assertEquals(texts.map(_.getParagraph.text), Vector("um", "dois"))

  test("there is one cleaner for each CPU, but not more than 4"):
    assertEquals(Seq(1, 2, 4, 5, 64).map(NormalizerServer.cleaners), Seq(1, 2, 4, 4, 4))

  test("many calls get their own answers"):
    withServer(html => CleanContent(Vector(Block.Paragraph(html)), Set.empty)): running =>
      val sent = (1 to 200).map(number => number.toString -> running.client.send(free(s"$number")))
      for (text, answer) <- sent do
        assertEquals(Await.result(answer, 20.seconds).blocks.head.getParagraph.text, text)

  test("only 3 big articles run at the same time, and small ones don't wait for them"):
    val big = "<br>" * 501
    val running3 = CountDownLatch(3)
    val release = CountDownLatch(1)
    val running = AtomicInteger()
    val most = AtomicInteger()
    val slow: Clean = html =>
      if html == big then
        most.accumulateAndGet(running.incrementAndGet(), math.max(_, _))
        running3.countDown()
        release.await(20, SECONDS)
        running.decrementAndGet()
      simple(html)
    withServer(slow, cpus = 4): server =>
      val waiting = Vector.fill(6)(server.client.send(free(big)))
      assert(running3.await(10, SECONDS))
      assert(Await.result(server.client.send(free()), 5.seconds).blocks.nonEmpty)
      assert(waiting.forall(!_.isCompleted))
      release.countDown()
      for answer <- waiting do assertEquals(Await.result(answer, 10.seconds).blocks.size, 4)
      assertEquals(most.get, 3)

  test("health is SERVING, also while all cleaners are busy"):
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val slow: Clean = html =>
      started.countDown()
      release.await(20, SECONDS)
      simple(html)
    withServer(slow, cpus = 1): running =>
      val answer = running.client.send(free())
      assert(started.await(10, SECONDS))
      assertEquals(running.client.health(""), ServingStatus.SERVING)
      assertEquals(running.client.health(Contract.serviceName), ServingStatus.SERVING)
      release.countDown()
      assertEquals(Await.result(answer, 10.seconds).blocks.size, 4)

  test("a call that nobody waits for any more is not cleaned"):
    val cleaned = AtomicInteger()
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val slow: Clean = html =>
      cleaned.incrementAndGet()
      started.countDown()
      release.await(20, SECONDS)
      simple(html)
    withServer(slow, cpus = 1): running =>
      val first = running.client.send(free())
      assert(started.await(10, SECONDS))
      val second = running.client.send(free(), timeout = 300.millis)
      intercept[StatusRuntimeException](Await.result(second, 10.seconds))
      // The deadline also ends at the server, on its own clock.
      Thread.sleep(500)
      release.countDown()
      assertEquals(Await.result(first, 10.seconds).blocks.size, 4)
      running.stop(5.seconds)
      assertEquals(cleaned.get, 1)
      assert(running.log.exists(_.contains("code=CANCELLED")), running.log)

  test("a stop finishes the running call and takes no new ones"):
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val slow: Clean = html =>
      started.countDown()
      release.await(20, SECONDS)
      simple(html)
    withServer(slow): running =>
      val answer = running.client.send(free())
      assert(started.await(10, SECONDS))
      val stopping = Thread(() => running.stop(20.seconds))
      stopping.start()
      val late = TestClient(running.port)
      try
        // Wait until the port is closed. The first call is still running then.
        val deadline = 10.seconds.fromNow
        def refused = late.call(free().copy(isPremium = Some(true))).isLeft
        while !refused && deadline.hasTimeLeft() do Thread.sleep(20)
        assert(refused)
        assert(!answer.isCompleted)
        release.countDown()
        assertEquals(Await.result(answer, 10.seconds).blocks.size, 4)
        stopping.join(10_000)
        assert(!stopping.isAlive)
      finally late.close()

  test("a stop does not wait longer than its patience"):
    val started = CountDownLatch(1)
    val never = CountDownLatch(1)
    val stuck: Clean = html =>
      started.countDown()
      never.await(30, SECONDS)
      simple(html)
    withServer(stuck): running =>
      val answer = running.client.send(free())
      assert(started.await(10, SECONDS))
      val before = System.nanoTime()
      running.stop(200.millis)
      assert((System.nanoTime() - before).nanos < 10.seconds)
      intercept[StatusRuntimeException](Await.result(answer, 10.seconds))

  test("a port that is in use gives an error at the start"):
    withServer(simple): running =>
      intercept[IOException](
        NormalizerServer.start(
          running.port,
          _ => Left(NormalizeError.NoContent),
          _ => false,
          _ => ()
        )
      )
