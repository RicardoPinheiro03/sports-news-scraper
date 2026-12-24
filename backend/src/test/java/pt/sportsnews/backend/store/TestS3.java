package pt.sportsnews.backend.store;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.util.unit.DataSize;

/** A small S3 server that knows only GET. */
final class TestS3 implements AutoCloseable {

  final Map<String, byte[]> objects = new ConcurrentHashMap<>();
  final List<String> requests = new CopyOnWriteArrayList<>();
  private final HttpServer server;

  TestS3() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          requests.add(path);
          byte[] body = objects.get(path);
          exchange.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : body.length);
          if (body != null) {
            exchange.getResponseBody().write(body);
          }
          exchange.close();
        });
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  TextStorage reader(int maxBytes) {
    return reader(port(), maxBytes);
  }

  static TextStorage reader(int port, int maxBytes) {
    var properties =
        new StorageProperties(
            URI.create("http://localhost:" + port),
            "garage",
            "articles",
            "test-key",
            "test-secret",
            DataSize.ofBytes(maxBytes));
    return new TextStorage(new StoreConfiguration().s3Client(properties), "articles", maxBytes);
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
