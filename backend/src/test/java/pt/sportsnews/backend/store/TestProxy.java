package pt.sportsnews.backend.store;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Stands between the app and a server, so that a test can cut the connection. */
final class TestProxy implements AutoCloseable {

  private final int port;
  private final int target;
  private final List<Closeable> open = new CopyOnWriteArrayList<>();

  /** Not started yet. */
  TestProxy(int target) {
    this.port = TestStores.closedPort();
    this.target = target;
  }

  int port() {
    return port;
  }

  void start() throws IOException {
    var server = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
    open.add(server);
    Thread.startVirtualThread(() -> {
      try {
        while (true) {
          Socket client = server.accept();
          open.add(client);
          Socket backend = new Socket(InetAddress.getLoopbackAddress(), target);
          open.add(backend);
          copy(client, backend);
          copy(backend, client);
        }
      } catch (IOException e) {
        // Stopped.
      }
    });
  }

  void stop() throws IOException {
    for (Closeable closeable : open) {
      closeable.close();
    }
    open.clear();
  }

  @Override
  public void close() throws IOException {
    stop();
  }

  private static void copy(Socket from, Socket to) {
    Thread.startVirtualThread(() -> {
      try (from;
          to) {
        from.getInputStream().transferTo(to.getOutputStream());
      } catch (IOException e) {
        // Stopped.
      }
    });
  }
}
