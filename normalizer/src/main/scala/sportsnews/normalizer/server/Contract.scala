package sportsnews.normalizer.server

import io.grpc.ServerServiceDefinition
import io.grpc.Status
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import sportsnews.normalizer.*
import sportsnews.normalizer.v1.normalizer as proto

/** The only file that knows the generated code of the shared contract. */
object Contract:

  val serviceName: String = proto.NormalizerServiceGrpc.SERVICE.getName

  def bind(
      handle: RawArticle => Future[CleanArticle],
      executor: ExecutionContext
  ): ServerServiceDefinition =
    val service = new proto.NormalizerServiceGrpc.NormalizerService:
      def normalize(request: proto.NormalizeRequest): Future[proto.NormalizeResponse] =
        handle(toRaw(request)).map(toResponse)(using executor)
    proto.NormalizerServiceGrpc.bindService(service, executor)

  def toStatus(error: NormalizeError): Status =
    val code = error match
      case NormalizeError.EmptyTitle        => Status.INVALID_ARGUMENT
      case NormalizeError.TooLarge(_, _)    => Status.INVALID_ARGUMENT
      case NormalizeError.TooManyTags(_)    => Status.INVALID_ARGUMENT
      case NormalizeError.TooManyAttributes => Status.INVALID_ARGUMENT
      case NormalizeError.NoContent         => Status.FAILED_PRECONDITION
    code.withDescription(error.message)

  private def toRaw(request: proto.NormalizeRequest): RawArticle =
    RawArticle(request.website, request.titleRaw, request.contentRaw, request.isPremium)

  private def toResponse(article: CleanArticle): proto.NormalizeResponse =
    proto.NormalizeResponse(
      title = article.title,
      blocks = article.blocks.map(toBlock),
      warnings = article.warnings.toSeq.map(toWarning)
    )

  private def toBlock(block: Block): proto.Block =
    import proto.Block.Kind
    proto.Block(block match
      case Block.Paragraph(text)          => Kind.Paragraph(proto.Paragraph(text))
      case Block.Subheading(text)         => Kind.Subheading(proto.Subheading(text))
      case Block.Quote(text)              => Kind.Quote(proto.Quote(text))
      case Block.ItemList(items, ordered) => Kind.List(proto.List(items, ordered)))

  private def toWarning(warning: Warning): proto.Warning = warning match
    case Warning.LostCharacters => proto.Warning.WARNING_LOST_CHARACTERS
