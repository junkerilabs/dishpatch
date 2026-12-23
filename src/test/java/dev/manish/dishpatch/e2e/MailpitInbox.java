package dev.manish.dishpatch.e2e;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Staging's inbox: every email staging sends lands in Mailpit, whose web API this reads (KAN-201).
 * The search and message formats are Mailpit's documented API (/api/v1/search, /api/v1/message).
 */
final class MailpitInbox {

  private static final Duration WAIT = Duration.ofSeconds(90);
  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  private final URI baseUrl;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

  MailpitInbox(URI baseUrl) {
    this.baseUrl = baseUrl;
  }

  /**
   * Waits for the newest email to an address with a subject and returns its plain text.
   *
   * @param recipient the address
   * @param subject the exact subject
   * @return the email's text part
   */
  String await(String recipient, String subject) {
    String query = "to:\"%s\" subject:\"%s\"".formatted(recipient, subject);
    String id =
        Awaitility.await("an email to %s titled %s".formatted(recipient, subject))
            .atMost(WAIT)
            .pollInterval(Duration.ofSeconds(2))
            // Mailpit can answer with an error while staging settles after a deploy; keep waiting.
            .ignoreExceptions()
            .until(
                () ->
                    newestId(
                        get(
                            "/api/v1/search?query=%s"
                                .formatted(URLEncoder.encode(query, StandardCharsets.UTF_8)))),
                Optional::isPresent)
            .orElseThrow();
    return text(get("/api/v1/message/%s".formatted(URLEncoder.encode(id, StandardCharsets.UTF_8))));
  }

  /** The id of the first (newest) message in a search answer, if any. */
  static Optional<String> newestId(String searchJson) {
    JsonNode messages = JsonMapper.shared().readTree(searchJson).path("messages");
    return messages.isArray() && !messages.isEmpty()
        ? Optional.of(messages.get(0).path("ID").asString())
        : Optional.empty();
  }

  /** The plain text of a message answer. */
  static String text(String messageJson) {
    return JsonMapper.shared().readTree(messageJson).path("Text").asString();
  }

  /** The first group the pattern finds in a text, such as a link's token. */
  static String find(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    if (!matcher.find()) {
      throw new AssertionError("No %s in the email".formatted(pattern));
    }
    return matcher.group(1);
  }

  private String get(String path) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("%s%s".formatted(baseUrl, path)))
            .timeout(TIMEOUT)
            .GET()
            .build();
    try {
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        throw new IllegalStateException(
            "Mailpit answered %d for %s".formatted(response.statusCode(), path));
      }
      return response.body();
    } catch (IOException e) {
      throw new IllegalStateException("Mailpit can't be reached", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while reading Mailpit", e);
    }
  }
}
