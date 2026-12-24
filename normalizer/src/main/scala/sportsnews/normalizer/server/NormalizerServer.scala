package sportsnews.normalizer.server

import io.grpc.Context
import io.grpc.Server
import io.grpc.Status
import io.grpc.health.v1.HealthCheckResponse.ServingStatus
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.protobuf.services.HealthStatusManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.FiniteDuration
import sportsnews.normalizer.*

/** A running gRPC server with the normalizer and the standard health service. */
final class NormalizerServer private (
    server: Server,
    health: HealthStatusManager,
    pools: Seq[ExecutorService]
):
  def port: Int = server.getPort

  def awaitEnd(): Unit = server.awaitTermination()

  /** Takes no new calls, and gives the calls in progress some time to finish. */
  def stop(patience: FiniteDuration): Unit =
    health.enterTerminalState()
    server.shutdown()
    if !server.awaitTermination(patience.toMillis, TimeUnit.MILLISECONDS) then
      server.shutdownNow()
      // The clients get their error first. This needs the threads below.
      val _ = server.awaitTermination(1, TimeUnit.SECONDS)
    pools.foreach(_.shutdownNow())

object NormalizerServer:
  private val maxMessageBytes = 4 * 1024 * 1024
  // Each article in progress needs memory, and the limits were measured with this many. Without
  // this, a small container on a machine with many CPUs would run out of memory.
  private val maxCleaners = 4
  private val maxBigCleaners = 3

  /** The number of threads that clean small articles. */
  def cleaners(cpus: Int): Int = math.min(cpus, maxCleaners)

  /** Port 0 takes any free port. */
  def start(
      port: Int,
      normalize: RawArticle => Either[NormalizeError, CleanArticle],
      isBig: RawArticle => Boolean,
      log: String => Unit,
      cpus: Int = Runtime.getRuntime.availableProcessors
  ): NormalizerServer =
    // Big articles get their own threads, so that small ones never wait for them.
    val cleaning = Executors.newFixedThreadPool(cleaners(cpus))
    val cleaningBig = Executors.newFixedThreadPool(math.min(cpus, maxBigCleaners))
    // gRPC gets its own threads, so that health checks are answered while all cleaners are busy.
    val calls = Executors.newFixedThreadPool(2)
    def executor(pool: ExecutorService) =
      ExecutionContext.fromExecutor(pool, error => log(CallLog.describe(error)))
    val small = executor(cleaning)
    val big = executor(cleaningBig)
    val pools = Seq(cleaning, cleaningBig, calls)
    val health = HealthStatusManager()
    val server = NettyServerBuilder
      .forPort(port)
      .executor(calls)
      .maxInboundMessageSize(maxMessageBytes)
      // More calls than this wait at the client, so that they don't fill our memory.
      .maxConcurrentCallsPerConnection(cleaners(cpus) * 4)
      .addService(
        Contract.bind(handler(normalize, log, raw => if isBig(raw) then big else small), small)
      )
      .addService(health.getHealthService)
      .build()
    try server.start()
    catch
      case error: Throwable =>
        pools.foreach(_.shutdownNow())
        throw error
    health.setStatus(Contract.serviceName, ServingStatus.SERVING)
    NormalizerServer(server, health, pools)

  private def handler(
      normalize: RawArticle => Either[NormalizeError, CleanArticle],
      log: String => Unit,
      executorFor: RawArticle => ExecutionContext
  )(raw: RawArticle): Future[CleanArticle] =
    val start = System.nanoTime()
    val call = Context.current()
    Future {
      val result =
        // The client may have stopped waiting while the call was in the queue.
        if call.isCancelled then Left(Status.CANCELLED)
        else answer(normalize, log, raw)
      val code = result.fold(_.getCode, _ => Status.Code.OK)
      val milliseconds = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
      log(CallLog.line(raw.website, code, result.toOption, milliseconds))
      result.fold(status => throw status.asException(), identity)
    }(using executorFor(raw))

  private def answer(
      normalize: RawArticle => Either[NormalizeError, CleanArticle],
      log: String => Unit,
      raw: RawArticle
  ): Either[Status, CleanArticle] =
    try normalize(raw).left.map(Contract.toStatus)
    catch
      // Not NonFatal: HTML with very deep nesting can give a StackOverflowError, and the client
      // must get an answer then too.
      case error: Throwable =>
        log(CallLog.describe(error))
        Left(Status.INTERNAL.withDescription("unexpected error in the normalizer"))
