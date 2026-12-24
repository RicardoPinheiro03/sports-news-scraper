package sportsnews.normalizer

import sportsnews.normalizer.Block.Paragraph
import sportsnews.normalizer.NormalizeError.*

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*

class NormalizerSuite extends munit.FunSuite:
  private val blocks = Vector(Paragraph("A equipa treinou de manhã."), Block.Subheading("Balanço"))
  private val limits = Limits(title = 20, content = 30)

  // The fakes: the title is trimmed, and "<ad>" is content with nothing left after cleaning.
  private def fakeText(raw: String) = CleanText(raw.trim, Set.empty)
  private def fakeContent(html: String) =
    CleanContent(if html == "<ad>" || html.isEmpty then Vector.empty else blocks, Set.empty)

  private val normalizer = Normalizer(fakeText, (_, html) => fakeContent(html), limits)

  private def article(
      title: String = " Vitória à justa ",
      content: Option[String] = Some("<p>texto</p>"),
      isPremium: Option[Boolean] = Some(false)
  ) = RawArticle("jornal", title, content, isPremium)

  private val titleOnly = Right(CleanArticle("Vitória à justa", Vector.empty, Set.empty))
  private val full = Right(CleanArticle("Vitória à justa", blocks, Set.empty))

  test("a free article gives the clean title and the parts in order"):
    assertEquals(normalizer.normalize(article()), full)

  test("the content cleaner gets the website and the raw content"):
    var seen = Vector.empty[(String, String)]
    val spy = Normalizer(
      fakeText,
      (website, html) =>
        seen = seen :+ (website, html)
        CleanContent(blocks, Set.empty)
    )
    assert(spy.normalize(article()).isRight)
    assertEquals(seen, Vector(("jornal", "<p>texto</p>")))

  test("a free article without content, or empty after cleaning, is an error"):
    for content <- Seq(None, Some(""), Some("<ad>")) do
      assertEquals(normalizer.normalize(article(content = content)), Left(NoContent))

  test("a premium article gives only the title, and its content is never read"):
    val careful = Normalizer(fakeText, (_, _) => fail("premium content was read"), limits)
    for content <- Seq(None, Some(""), Some("<p>só para assinantes</p>")) do
      val premium = article(content = content, isPremium = Some(true))
      assertEquals(careful.normalize(premium), titleOnly)

  test("premium not known: no content gives only the title"):
    assertEquals(normalizer.normalize(article(content = None, isPremium = None)), titleOnly)

  test("premium not known: content with text is returned"):
    assertEquals(normalizer.normalize(article(isPremium = None)), full)

  test("premium not known: content that is empty after cleaning is an error"):
    for content <- Seq("", "<ad>") do
      val unknown = article(content = Some(content), isPremium = None)
      assertEquals(normalizer.normalize(unknown), Left(NoContent))

  test("an empty title is an error, also for a premium article"):
    for title <- Seq("", "   "); isPremium <- Seq(None, Some(true), Some(false)) do
      val untitled = article(title = title, isPremium = isPremium)
      assertEquals(normalizer.normalize(untitled), Left(EmptyTitle))

  test("a title or content at the limit is fine, one character more is an error"):
    assert(normalizer.normalize(article(title = "ã" * 20)).isRight)
    assertEquals(normalizer.normalize(article(title = "ã" * 21)), Left(TooLarge("title", 20)))
    assert(normalizer.normalize(article(content = Some("ç" * 30))).isRight)
    assertEquals(
      normalizer.normalize(article(content = Some("ç" * 31))),
      Left(TooLarge("content", 30))
    )

  test("the size is checked before any cleaning"):
    val untouched =
      Normalizer(_ => fail("title was cleaned"), (_, _) => fail("content was cleaned"), limits)
    assertEquals(
      untouched.normalize(article(content = Some("x" * 31))),
      Left(TooLarge("content", 30))
    )

  test("the real limits"):
    val expected = Limits(
      title = 1_000,
      content = 1_000_000,
      tags = 5_000,
      formatting = 10_000,
      manyTags = 500,
      manyTagsAtOnce = 3
    )
    assertEquals(Limits(), expected)

  test("content with the most tags is fine, one tag more is an error before any cleaning"):
    var cleaned = 0
    val counting = Normalizer(
      fakeText,
      (_, _) =>
        cleaned += 1
        CleanContent(blocks, Set.empty)
      ,
      Limits(tags = 4)
    )
    assertEquals(counting.normalize(article(content = Some("<p>ã</p>" * 2))), full)
    assertEquals(cleaned, 1)
    val tooMany = article(content = Some("<p>ã</p>" * 2 + "<br>"))
    assertEquals(counting.normalize(tooMany), Left(TooManyTags(4)))
    assertEquals(counting.normalize(tooMany.copy(isPremium = None)), Left(TooManyTags(4)))
    assertEquals(cleaned, 1)

  test("formatting tags with too many attributes are an error before any cleaning"):
    val untouched = Normalizer(fakeText, (_, _) => fail("content was cleaned"))
    val hostile = s"<b ${(1 to 400).map(i => s"a$i").mkString(" ")}>golo"
    for isPremium <- Seq(None, Some(false)) do
      val raw = article(content = Some(hostile), isPremium = isPremium)
      assertEquals(untouched.normalize(raw), Left(TooManyAttributes))
    val premium = article(content = Some(hostile), isPremium = Some(true))
    assertEquals(untouched.normalize(premium), titleOnly)

  test("the tags of a premium article don't matter, because its content is never read"):
    val careful = Normalizer(fakeText, (_, _) => fail("premium content was read"), Limits(tags = 1))
    val premium = article(content = Some("<p>pago</p>"), isPremium = Some(true))
    assertEquals(careful.normalize(premium), titleOnly)

  test("articles with many tags wait for their turn, also after a failure"):
    given ExecutionContext = ExecutionContext.global
    val running = AtomicInteger()
    val most = AtomicInteger()
    val slow = Normalizer(
      fakeText,
      (_, html) =>
        most.accumulateAndGet(running.incrementAndGet(), math.max(_, _))
        Thread.sleep(50)
        running.decrementAndGet()
        if html.contains("erro") then throw IllegalStateException("made up")
        CleanContent(blocks, Set.empty)
      ,
      Limits(manyTags = 1, manyTagsAtOnce = 1)
    )
    intercept[IllegalStateException](slow.normalize(article(content = Some("<p>erro</p>"))))
    val answers = Future.sequence(Vector.fill(4)(Future(slow.normalize(article()))))
    assertEquals(Await.result(answers, 10.seconds), Vector.fill(4)(full))
    assertEquals(most.get, 1)

  test("articles with few tags are cleaned at the same time"):
    given ExecutionContext = ExecutionContext.global
    // Each article waits here for the other one, so this works only in parallel.
    val both = CyclicBarrier(2)
    val parallel = Normalizer(
      fakeText,
      (_, _) =>
        both.await(10, SECONDS)
        CleanContent(blocks, Set.empty)
      ,
      Limits(manyTags = 2, manyTagsAtOnce = 1)
    )
    val answers = Future.sequence(Vector.fill(2)(Future(parallel.normalize(article()))))
    assertEquals(Await.result(answers, 20.seconds), Vector.fill(2)(full))

  test("warnings of the title and of the content are both kept"):
    val lost = Set(Warning.LostCharacters)
    def warnings(title: Set[Warning], content: Set[Warning]) =
      Normalizer(CleanText(_, title), (_, _) => CleanContent(blocks, content))
        .normalize(article())
        .map(_.warnings)
    assertEquals(warnings(lost, Set.empty), Right(lost))
    assertEquals(warnings(Set.empty, lost), Right(lost))
    assertEquals(warnings(lost, lost), Right(lost))
    assertEquals(warnings(Set.empty, Set.empty), Right(Set.empty[Warning]))
