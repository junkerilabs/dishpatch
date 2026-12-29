package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.util.unit.DataSize;

/** What the bucket store does when the provider is slow, broken or gone. */
class S3ImageStoreTest {

  private HttpServer server;
  private volatile int status = 200;
  private volatile byte[] body = {};
  private volatile boolean chunked;
  private volatile Duration delay = Duration.ZERO;
  private volatile int written;
  private final AtomicInteger atOnce = new AtomicInteger();
  private final AtomicInteger mostAtOnce = new AtomicInteger();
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

  /** The storefront is told this origin and lets a browser send files nowhere else (DS-113). */
  @ParameterizedTest
  @CsvSource({
    "false, https://pictures.account.r2.cloudflarestorage.com, /t/a.png",
    "true, https://account.r2.cloudflarestorage.com, /pictures/t/a.png"
  })
  void sign_addressesTheBucketByHostOrByPath(boolean pathStyle, String origin, String path) {
    MediaProperties.Bucket bucket =
        new MediaProperties.Bucket(
            "https://account.r2.cloudflarestorage.com",
            "auto",
            "pictures",
            TestData.secret("", 20),
            TestData.secret("", 40),
            "https://pictures.example",
            pathStyle);
    try (S3ImageStore r2 =
        new S3ImageStore(
            new MediaProperties(
                bucket, "root", DataSize.ofMegabytes(10), 500, Duration.ofSeconds(5)))) {
      URI upload = URI.create(r2.sign("t/a.png", ImageFormat.PNG, 10).uploadUrl());

      assertThat("%s://%s".formatted(upload.getScheme(), upload.getAuthority())).isEqualTo(origin);
      assertThat(upload.getPath()).isEqualTo(path);
      // Only what a browser sends by itself or the bucket's browser rule allows.
      assertThat(upload.getQuery())
          .contains("X-Amz-SignedHeaders=content-length;content-type;host&");
    }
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
  void find_tooLargeAnswerWithoutLength_underLimitBelowTheStart_isNotDownloadedWhole() {
    chunked = true;
    body = new byte[10 * 1024 * 1024];

    assertThat(store.find("t/a.png").orElseThrow().contentType()).isEmpty();
    assertThat(written).isLessThan(body.length);
  }

  @Test
  void find_largestAllowedPicture_readsOnlyItsStart() {
    store.close();
    store = store(Duration.ofSeconds(5), DataSize.ofMegabytes(10));
    byte[] picture = TestPictures.withComment(TestPictures.picture("jpg", 40, 30), 100_000);
    body = Arrays.copyOf(picture, 10 * 1024 * 1024);

    StoredImage image = store.find("t/a.jpg").orElseThrow();

    assertThat(image)
        .extracting(StoredImage::contentType, StoredImage::bytes, StoredImage::width)
        .containsExactly("image/jpeg", (long) body.length, 40);
    // The JDK's server fails to write what nobody reads, well before the end of the file.
    assertThat(written).isLessThan(body.length);
  }

  @Test
  void find_manyAtOnce_checksFewAtTime() throws Exception {
    body = TestPictures.picture("png", 7, 9);
    delay = Duration.ofMillis(200);

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        ExecutorService uploads = Executors.newVirtualThreadPerTaskExecutor()) {
      context.register(ResilientMethods.class);
      context.registerBean(ImageStore.class, () -> store);
      context.refresh();
      ImageStore limited = context.getBean(ImageStore.class);
      List<Future<Optional<StoredImage>>> found =
          uploads.invokeAll(
              Collections.nCopies(3 * S3ImageStore.CHECKS_AT_ONCE, () -> limited.find("t/a.png")));
      for (Future<Optional<StoredImage>> image : found) {
        assertThat(image.get()).isPresent();
      }
    }

    assertThat(mostAtOnce.get()).isLessThanOrEqualTo(S3ImageStore.CHECKS_AT_ONCE);
    assertThat(DishpatchApplication.class).hasAnnotation(EnableResilientMethods.class);
  }

  @EnableResilientMethods
  static class ResilientMethods {}

  @Test
  void find_sizeBehindTooMuchEmbeddedData_hasNoType() {
    store.close();
    store = store(Duration.ofSeconds(5), DataSize.ofMegabytes(10));
    body = TestPictures.withComment(TestPictures.picture("jpg", 40, 30), S3ImageStore.START_BYTES);

    assertThat(store.find("t/a.jpg").orElseThrow().contentType()).isEmpty();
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
    return store(timeout, DataSize.ofKilobytes(1));
  }

  private S3ImageStore store(Duration timeout, DataSize maxSize) {
    String endpoint = "http://127.0.0.1:%d".formatted(server.getAddress().getPort());
    return new S3ImageStore(
        new MediaProperties(
            TestPictures.bucket(endpoint, TestData.secret("", 20), TestData.secret("", 40)),
            "root",
            maxSize,
            500,
            timeout));
  }

  private void answer(HttpExchange exchange) throws IOException {
    int now = atOnce.incrementAndGet();
    mostAtOnce.accumulateAndGet(now, Math::max);
    try {
      send(exchange);
    } finally {
      atOnce.decrementAndGet();
    }
  }

  private void send(HttpExchange exchange) throws IOException {
    try {
      Thread.sleep(delay);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    // The JDK's server takes 0 for "length unknown, send it in chunks" and -1 for "no body".
    int length = body.length == 0 ? -1 : body.length;
    exchange.sendResponseHeaders(status, chunked ? 0 : length);
    if (body.length > 0) {
      for (int from = 0; from < body.length; from += 8192) {
        exchange.getResponseBody().write(body, from, Math.min(8192, body.length - from));
        written = from + 8192;
      }
    }
    exchange.close();
  }
}
