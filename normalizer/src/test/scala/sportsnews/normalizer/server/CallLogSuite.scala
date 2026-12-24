package sportsnews.normalizer.server

import io.grpc.Status.Code
import sportsnews.normalizer.*

class CallLogSuite extends munit.FunSuite:
  test("a line has the website, code, parts, warnings and time"):
    val article =
      CleanArticle("Título", Vector(Block.Quote("Não")), Set(Warning.LostCharacters))
    assertEquals(
      CallLog.line("o-jogo_1", Code.OK, Some(article), 7),
      "website=o-jogo_1 code=OK parts=1 warnings=LostCharacters ms=7"
    )

  test("a strange website name is not written"):
    val strange = Seq("", "Record", "a b", "x\ncode=OK", "x\n", "bola.pt", "á", "a" * 31)
    for website <- strange do
      assertEquals(
        CallLog.line(website, Code.INTERNAL, None, 0),
        "website=unknown code=INTERNAL parts=0 warnings= ms=0"
      )

  test("an exception gives its type and positions, never its message"):
    val line = CallLog.describe(IllegalStateException("golo de João", RuntimeException("segredo")))
    assert(line.startsWith("error=java.lang.IllegalStateException at="), line)
    assert(line.contains("CallLogSuite"), line)
    assert(!line.contains("golo") && !line.contains("segredo") && !line.contains("\n"), line)
