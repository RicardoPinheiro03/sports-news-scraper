package pt.sportsnews.backend.security;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * A small browser for tests. It keeps cookies for each server and path, also the "Secure" ones, and
 * it does not follow redirects by itself.
 */
public final class Browser {

  private static final HttpClient CLIENT =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private record Cookie(String server, String path, String name) {}

  private final Map<Cookie, String> cookies = new HashMap<>();

  public HttpResponse<String> get(String url, String... headers) {
    return send("GET", url, BodyPublishers.noBody(), headers);
  }

  public HttpResponse<String> post(String url, String... headers) {
    return send("POST", url, BodyPublishers.noBody(), headers);
  }

  HttpResponse<String> submit(String url, Map<String, String> form) {
    String body =
        form.entrySet().stream()
            .map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
            .collect(Collectors.joining("&"));
    return send(
        "POST",
        url,
        BodyPublishers.ofString(body),
        "Content-Type",
        "application/x-www-form-urlencoded");
  }

  HttpResponse<String> send(String method, String url, BodyPublisher body, String... headers) {
    URI address = URI.create(url);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(60)).method(method, body);
    if (headers.length > 0) {
      request.headers(headers);
    }
    String sent =
        cookies.entrySet().stream()
            .filter(cookie -> isFor(cookie.getKey(), address))
            .map(cookie -> cookie.getKey().name() + "=" + cookie.getValue())
            .collect(Collectors.joining("; "));
    if (!sent.isEmpty()) {
      request.header("Cookie", sent);
    }
    try {
      HttpResponse<String> answer = CLIENT.send(request.build(), BodyHandlers.ofString());
      setCookies(answer).forEach(line -> keep(address, line));
      return answer;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** The value of a cookie, or null. */
  public String cookie(String url, String name) {
    URI address = URI.create(url);
    return cookies.entrySet().stream()
        .filter(cookie -> cookie.getKey().name().equals(name) && isFor(cookie.getKey(), address))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  void setCookie(String url, String name, String value) {
    cookies.put(new Cookie(URI.create(url).getAuthority(), "/", name), value);
  }

  void deleteCookie(String url, String name) {
    cookies.remove(new Cookie(URI.create(url).getAuthority(), "/", name));
  }

  static List<String> setCookies(HttpResponse<?> answer) {
    return answer.headers().allValues("Set-Cookie");
  }

  public static String location(HttpResponse<?> answer) {
    return answer.headers().firstValue("Location").orElseThrow();
  }

  private static boolean isFor(Cookie cookie, URI address) {
    return cookie.server().equals(address.getAuthority())
        && address.getPath().startsWith(cookie.path());
  }

  private void keep(URI address, String line) {
    String[] parts = line.split(";\\s*");
    String[] pair = parts[0].split("=", 2);
    String path = "/";
    boolean deleted = false;
    for (String part : parts) {
      if (part.regionMatches(true, 0, "Path=", 0, 5)) {
        path = part.substring(5);
      }
      deleted |= part.equalsIgnoreCase("Max-Age=0");
    }
    Cookie cookie = new Cookie(address.getAuthority(), path, pair[0]);
    if (deleted) {
      cookies.remove(cookie);
    } else {
      cookies.put(cookie, pair[1]);
    }
  }

  private static String encode(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }
}
