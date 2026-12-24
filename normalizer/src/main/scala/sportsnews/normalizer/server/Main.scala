package sportsnews.normalizer.server

import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*
import sportsnews.normalizer.*

object Main:
  private val patience = 20.seconds
  private val usage = "usage: normalizer [health | clean <website> <title> <file.html>]"

  // Always UTF-8, also when the system has no language set. Accents would become "?" then.
  private val out =
    PrintStream(FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8)

  def main(args: Array[String]): Unit =
    val normalizer = Normalizer(TextCleaner.clean, ContentCleaner.clean)
    val exitCode = args.toList match
      case Nil            => withSettings(serve(normalizer))
      case List("health") => withSettings(settings => Commands.health(settings.port, out.println))
      case List("clean", website, title, file) =>
        Commands.clean(normalizer, website, title, file, out.println)
      case _ => fail(usage)
    sys.exit(exitCode)

  private def withSettings(run: Settings => Int): Int =
    Settings.read(sys.env).fold(fail, run)

  private def serve(normalizer: Normalizer)(settings: Settings): Int =
    try
      val server =
        NormalizerServer.start(settings.port, normalizer.normalize, normalizer.isBig, out.println)
      // Java runs this on SIGTERM, and ends when it is done.
      Runtime.getRuntime.addShutdownHook(Thread(() => server.stop(patience)))
      out.println(s"normalizer started on port ${server.port}")
      server.awaitEnd()
      0
    catch case _: IOException => fail(s"can't open port ${settings.port}, is it already in use?")

  private def fail(problem: String): Int =
    System.err.println(problem)
    1
