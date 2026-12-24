package sportsnews.normalizer.server

import io.grpc.ManagedChannelBuilder
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import io.grpc.health.v1.HealthCheckRequest
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import io.grpc.health.v1.HealthGrpc
import java.util.concurrent.TimeUnit
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.*
import sportsnews.normalizer.RawArticle
import sportsnews.normalizer.v1.normalizer as proto

/** A real gRPC client. The only test file that knows the generated code, like [[Contract]]. */
final class TestClient(port: Int):
  private val channel = ManagedChannelBuilder
    .forAddress("127.0.0.1", port)
    .usePlaintext()
    .maxInboundMessageSize(16 * 1024 * 1024)
    .build()

  def send(raw: RawArticle, timeout: FiniteDuration = 30.seconds): Future[proto.NormalizeResponse] =
    proto.NormalizerServiceGrpc
      .stub(channel)
      .withDeadlineAfter(timeout.toMillis, TimeUnit.MILLISECONDS)
      .normalize(proto.NormalizeRequest(raw.website, raw.title, raw.content, raw.isPremium))

  def call(raw: RawArticle): Either[Status, proto.NormalizeResponse] =
    try Right(Await.result(send(raw), 40.seconds))
    catch
      case error: StatusRuntimeException => Left(error.getStatus)
      case error: StatusException        => Left(error.getStatus)

  def health(service: String): ServingStatus =
    HealthGrpc
      .newBlockingStub(channel)
      .withDeadlineAfter(5, TimeUnit.SECONDS)
      .check(HealthCheckRequest.newBuilder.setService(service).build())
      .getStatus

  def close(): Unit =
    val _ = channel.shutdownNow()
