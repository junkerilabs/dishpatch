package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

/** What the bucket store does when the provider is slow, broken or gone. */
class S3ImageStoreTest {

  private HttpServer server;
  private volatile int status = 200;
  private volatile byte[] body = {};
  private volatile boolean chunked;
  private volatile Duration delay = Duration.ZERO;
  private S3ImageStore store;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::answer);
    server.start();
    store = store(Duration.ofSeconds(5));
  }

  @AfterEach
  void stopServer() {
    store.close();
    server.stop(0);
  }

  @Test
  void find_fileOverTheLimit_isNotRead() {
    body = new byte[1025];

    StoredImage image = store.find("t/a.png").orElseThrow();

    assertThat(image.bytes()).isEqualTo(1025);
    assertThat(image.contentType()).isEmpty();
  }

  @Test
  void find_otherFile_hasNoType() {
    body = new byte[] {1, 2, 3};

    assertThat(store.find("t/a.png").orElseThrow().contentType()).isEmpty();
  }

  @Test
  void find_answerWithoutLength_isStillLimited() {
    chunked = true;
    body = new byte[5000];
    assertThat(store.find("t/a.png").orElseThrow().contentType()).isEmpty();
    assertThat(store.find("t/a.png").orElseThrow().bytes()).isGreaterThan(1024);

    body = TestPictures.picture("png", 7, 9);
    assertThat(store.find("t/a.png").orElseThrow())
        .extracting(StoredImage::contentType, StoredImage::bytes)
        .containsExactly("image/png", (long) body.length);
  }

  @Test
  void missingFile_isNotFound_andDeletedAlready() {
    status = 404;

    assertThat(store.find("t/a.png")).isEmpty();
    store.delete("t/a.png");
  }

  @Test
  void missingBucket_isUnavailable() {
    status = 404;
    body = "<Error><Code>NoSuchBucket</Code></Error>".getBytes(StandardCharsets.UTF_8);

    assertUnavailable(() -> store.find("t/a.png"));
    assertUnavailable(() -> store.delete("t/a.png"));
  }

  @Test
  void providerRefusesOrIsGone_isUnavailable() {
    status = 403;
    assertUnavailable(() -> store.find("t/a.png"));
    assertUnavailable(() -> store.delete("t/a.png"));

    server.stop(0);
    assertUnavailable(() -> store.find("t/a.png"));
    assertUnavailable(() -> store.delete("t/a.png"));
  }

  @Test
  void slowProvider_isUnavailableAfterTheTimeout() {
    store.close();
    store = store(Duration.ofSeconds(1));
    delay = Duration.ofSeconds(5);

    long started = System.nanoTime();
    assertUnavailable(() -> store.find("t/a.png"));

    // At least most of the 1-second timeout, so a timeout in the wrong unit can't pass.
    assertThat(Duration.ofNanos(System.nanoTime() - started))
        .isGreaterThanOrEqualTo(Duration.ofMillis(900))
        .isLessThan(Duration.ofSeconds(4));
  }

  private static void assertUnavailable(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
  }

  private S3ImageStore store(Duration timeout) {
    String endpoint = "http://127.0.0.1:%d".formatted(server.getAddress().getPort());
    return new S3ImageStore(
        new MediaProperties(
            TestPictures.bucket(endpoint, TestData.secret("", 20), TestData.secret("", 40)),
            "root",
            DataSize.ofKilobytes(1),
            500,
            timeout));
  }

  private void answer(HttpExchange exchange) throws IOException {
    try {
      Thread.sleep(delay);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    // The JDK's server takes 0 for "length unknown, send it in chunks" and -1 for "no body".
    int length = body.length == 0 ? -1 : body.length;
    exchange.sendResponseHeaders(status, chunked ? 0 : length);
    if (body.length > 0) {
      exchange.getResponseBody().write(body);
    }
    exchange.close();
  }
}
