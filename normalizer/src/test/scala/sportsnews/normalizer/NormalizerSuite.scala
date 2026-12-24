package sportsnews.normalizer

import sportsnews.normalizer.Block.Paragraph
import sportsnews.normalizer.NormalizeError.*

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

  test("the real limits are 1,000 and 1,000,000 characters"):
    assertEquals(Limits(), Limits(title = 1_000, content = 1_000_000))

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
