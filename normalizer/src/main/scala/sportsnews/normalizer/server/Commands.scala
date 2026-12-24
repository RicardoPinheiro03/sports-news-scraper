package sportsnews.normalizer.server

import io.grpc.ManagedChannelBuilder
import io.grpc.StatusRuntimeException
import io.grpc.health.v1.HealthCheckRequest
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import io.grpc.health.v1.HealthGrpc
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import sportsnews.normalizer.*

/** The small commands next to the server. Each one gives back the exit code. */
object Commands:

  /** Asks the server on this machine if it is healthy. Docker runs this. */
  def health(port: Int, print: String => Unit): Int =
    val channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build()
    try
      val status = HealthGrpc
        .newBlockingStub(channel)
        .withDeadlineAfter(3, TimeUnit.SECONDS)
        .check(HealthCheckRequest.getDefaultInstance)
        .getStatus
      print(status.toString)
      if status == ServingStatus.SERVING then 0 else 1
    catch
      case error: StatusRuntimeException =>
        print(s"no healthy answer: ${error.getStatus.getCode}")
        1
    finally channel.shutdownNow()

  /** Cleans one local file and prints the parts, to try the normalizer by hand. */
  def clean(
      normalizer: Normalizer,
      website: String,
      title: String,
      file: String,
      print: String => Unit
  ): Int =
    readFile(file).flatMap { html =>
      normalizer.normalize(RawArticle(website, title, Some(html), None)).left.map(_.message)
    } match
      case Left(problem) =>
        print(s"error: $problem")
        1
      case Right(article) =>
        print(s"title: ${article.title}")
        article.blocks.map(describe).foreach(print)
        article.warnings.foreach(warning => print(s"warning: $warning"))
        0

  private def readFile(file: String): Either[String, String] =
    try Right(Files.readString(Path.of(file)))
    catch
      case _: IOException | _: InvalidPathException =>
        Left(s"can't read $file as a UTF-8 text file")

  private def describe(block: Block): String = block match
    case Block.Paragraph(text)          => s"paragraph: $text"
    case Block.Subheading(text)         => s"subheading: $text"
    case Block.Quote(text)              => s"quote: $text"
    case Block.ItemList(items, ordered) =>
      val kind = if ordered then "ordered list" else "list"
      items.map(item => s"\n  - $item").mkString(s"$kind:", "", "")
