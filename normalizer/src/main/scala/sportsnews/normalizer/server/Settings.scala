package sportsnews.normalizer.server

final case class Settings(port: Int)

object Settings:
  private val defaultPort = 50051

  def read(environment: Map[String, String]): Either[String, Settings] =
    environment.get("NORMALIZER_PORT") match
      case None        => Right(Settings(defaultPort))
      case Some(value) =>
        value.toIntOption
          .filter(port => port >= 1 && port <= 65535)
          .map(Settings(_))
          .toRight("NORMALIZER_PORT must be a number from 1 to 65535")
