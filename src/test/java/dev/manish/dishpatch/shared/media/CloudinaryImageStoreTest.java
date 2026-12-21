package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cloudinary.Cloudinary;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The Cloudinary store against a local stand-in for Cloudinary's API. */
class CloudinaryImageStoreTest {

  private static final String TEST_API_KEY = TestData.secret("", 15);
  private static final String TEST_API_SECRET = TestData.secret("", 27);

  private HttpServer server;
  private volatile int status;
  private volatile String body;
  private volatile String lastPath;
  private volatile Duration delay = Duration.ZERO;

  private Cloudinary cloudinary;
  private CloudinaryImageStore store;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::answer);
    server.start();
    cloudinary = new Cloudinary("cloudinary://%s:%s@demo".formatted(TEST_API_KEY, TEST_API_SECRET));
    cloudinary.config.uploadPrefix = "http://127.0.0.1:%d".formatted(server.getAddress().getPort());
    store =
        new CloudinaryImageStore(
            cloudinary,
            Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC),
            Duration.ofSeconds(5));
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void sign_signsTheFolderFormatsAndTime() {
    final UploadTicket ticket = store.sign("root/t/logo", List.of("jpg", "png"));

    Map<String, Object> params = new TreeMap<>();
    params.put("allowed_formats", "jpg,png");
    params.put("folder", "root/t/logo");
    params.put("timestamp", 1_700_000_000L);
    assertThat(ticket.signature())
        .isEqualTo(
            cloudinary.apiSignRequest(params, TEST_API_SECRET, cloudinary.config.signatureVersion));
    assertThat(ticket.uploadUrl()).isEqualTo("https://api.cloudinary.com/v1_1/demo/image/upload");
    assertThat(ticket.apiKey()).isEqualTo(TEST_API_KEY);
    assertThat(ticket.timestamp()).isEqualTo(1_700_000_000L);
  }

  @Test
  void find_readsTheImageFromTheAdminApi() {
    reply(
        200,
        """
        {"public_id": "root/t/logo/a", "secure_url": "https://res.cloudinary.com/demo/a.png",
         "format": "png", "bytes": 1234, "width": 640, "height": 480}
        """);

    StoredImage image = store.find("root/t/logo/a").orElseThrow();

    assertThat(image)
        .isEqualTo(
            new StoredImage(
                "root/t/logo/a", "https://res.cloudinary.com/demo/a.png", "png", 1234, 640, 480));
    assertThat(lastPath).contains("/resources/image/upload/root/t/logo/a");
  }

  @Test
  void find_missingFields_countAsZero() {
    reply(200, "{\"public_id\": \"a\", \"secure_url\": \"https://x/a\", \"format\": \"png\"}");

    assertThat(store.find("a").orElseThrow().width()).isZero();
  }

  @Test
  void find_unknownImage_isEmpty() {
    reply(404, "{\"error\": {\"message\": \"Resource not found\"}}");

    assertThat(store.find("root/t/logo/missing")).isEmpty();
  }

  @Test
  void find_serverError_isUnavailable() {
    reply(500, "{\"error\": {\"message\": \"boom\"}}");

    assertThatThrownBy(() -> store.find("a"))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
  }

  @Test
  void delete_okOrAlreadyGone_succeeds() {
    reply(200, "{\"result\": \"ok\"}");
    store.delete("root/t/logo/a");
    assertThat(lastPath).endsWith("/image/destroy");

    reply(200, "{\"result\": \"not found\"}");
    store.delete("root/t/logo/a");
  }

  @Test
  void delete_otherAnswer_isUnavailable() {
    reply(200, "{\"result\": \"error\"}");

    assertThatThrownBy(() -> store.delete("a"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
  }

  @Test
  void delete_unreachable_isUnavailable() {
    server.stop(0);

    assertThatThrownBy(() -> store.delete("a"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
  }

  @Test
  void find_slowServer_isUnavailableAfterTheTimeout() {
    store = new CloudinaryImageStore(cloudinary, Clock.systemUTC(), Duration.ofSeconds(1));
    delay = Duration.ofSeconds(5);
    reply(200, "{\"public_id\": \"a\"}");

    long started = System.nanoTime();
    assertThatThrownBy(() -> store.find("a"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
    // At least most of the 1-second timeout, so a timeout in the wrong unit can't pass.
    assertThat(Duration.ofNanos(System.nanoTime() - started))
        .isGreaterThanOrEqualTo(Duration.ofMillis(900))
        .isLessThan(delay);
  }

  @Test
  void delete_slowServer_isUnavailableAfterTheTimeout() {
    store = new CloudinaryImageStore(cloudinary, Clock.systemUTC(), Duration.ofSeconds(1));
    delay = Duration.ofSeconds(5);
    reply(200, "{\"result\": \"ok\"}");

    long started = System.nanoTime();
    assertThatThrownBy(() -> store.delete("a"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
    // At least most of the 1-second timeout, so a timeout in the wrong unit can't pass.
    assertThat(Duration.ofNanos(System.nanoTime() - started))
        .isGreaterThanOrEqualTo(Duration.ofMillis(900))
        .isLessThan(delay);
  }

  private void reply(int status, String body) {
    this.status = status;
    this.body = body;
  }

  private void answer(HttpExchange exchange) throws IOException {
    lastPath = exchange.getRequestURI().getPath();
    try {
      Thread.sleep(delay);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    exchange.getRequestBody().readAllBytes();
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
