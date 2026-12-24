package sportsnews.normalizer.server

import java.nio.file.Files
import java.nio.file.Path
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import sportsnews.normalizer.*

class CommandsSuite extends munit.FunSuite:
  private val normalizer = Normalizer(
    raw => CleanText(raw.trim, Set.empty),
    (_, html) =>
      if html.isEmpty then CleanContent(Vector.empty, Set.empty)
      else
        CleanContent(
          Vector(
            Block.Subheading("Balanço"),
            Block.Paragraph(html),
            Block.Quote("Não"),
            Block.ItemList(Vector("um", "dois"), ordered = false),
            Block.ItemList(Vector("três"), ordered = true)
          ),
          Set(Warning.LostCharacters)
        )
  )

  private val file = FunFixture[Path](
    _ => Files.createTempFile("artigo", ".html"),
    path => Files.delete(path)
  )

  private def run(command: (String => Unit) => Int): (Int, String) =
    val lines = ArrayBuffer.empty[String]
    val code = command(line => lines += line)
    (code, lines.mkString("\n"))

  test("health is 0 for a running server and 1 when it is gone"):
    val server = NormalizerServer.start(0, normalizer.normalize, normalizer.isBig, _ => ())
    val port = server.port
    try assertEquals(run(Commands.health(port, _)), (0, "SERVING"))
    finally server.stop(5.seconds)
    assertEquals(run(Commands.health(port, _)), (1, "no healthy answer: UNAVAILABLE"))

  file.test("clean prints each part of a file"): path =>
    Files.writeString(path, "Coração")
    assertEquals(
      run(Commands.clean(normalizer, "jornal", " Vitória ", path.toString, _)),
      (
        0,
        """title: Vitória
          |subheading: Balanço
          |paragraph: Coração
          |quote: Não
          |list:
          |  - um
          |  - dois
          |ordered list:
          |  - três
          |warning: LostCharacters""".stripMargin
      )
    )

  file.test("clean says why an article can't be cleaned"): path =>
    assertEquals(
      run(Commands.clean(normalizer, "jornal", "Título", path.toString, _)),
      (1, "error: a free article has no content after cleaning")
    )

  file.test("clean gives an error for a missing file or a file that is not UTF-8"): path =>
    Files.write(path, "Coração".getBytes("ISO-8859-1"))
    for name <- Seq(path.toString, s"$path.missing", "bad\u0000name") do
      val (code, output) = run(Commands.clean(normalizer, "jornal", "Título", name, _))
      assertEquals(code, 1)
      assertEquals(output, s"error: can't read $name as a UTF-8 text file")
