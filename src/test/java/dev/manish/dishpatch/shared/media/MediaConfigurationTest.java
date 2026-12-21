package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class MediaConfigurationTest {

  private final MediaConfiguration configuration = new MediaConfiguration();

  @Test
  void imageStore_withoutAnAccount_answersNotConfigured() {
    ImageStore store = configuration.imageStore(properties(" "));

    assertThatThrownBy(() -> store.sign("f", List.of("png")))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_NOT_CONFIGURED);
    assertThatThrownBy(() -> store.find("f/a"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_NOT_CONFIGURED);
    store.delete("f/a");
  }

  @Test
  void imageStore_withAnAccount_isCloudinary() {
    assertThat(configuration.imageStore(properties(account(TestData.secret("", 27)))))
        .isInstanceOf(CloudinaryImageStore.class);
  }

  @Test
  void imageStore_withAnAccount_givesUpOnSlowCloudinary() throws IOException {
    HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    slow.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    slow.createContext(
        "/",
        exchange -> {
          try {
            Thread.sleep(Duration.ofSeconds(5));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          exchange.close();
        });
    slow.start();
    try {
      String account =
          "%s?upload_prefix=http://127.0.0.1:%d"
              .formatted(account(TestData.secret("", 27)), slow.getAddress().getPort());
      ImageStore store =
          configuration.imageStore(
              new MediaProperties(
                  account,
                  "root",
                  List.of("png"),
                  DataSize.ofMegabytes(5),
                  6000,
                  Duration.ofSeconds(1)));

      long started = System.nanoTime();
      assertThatThrownBy(() -> store.find("f/a"))
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(MediaErrorCode.MEDIA_UNAVAILABLE);
      // At least most of the 1-second timeout, so a timeout in the wrong unit can't pass.
      assertThat(Duration.ofNanos(System.nanoTime() - started))
          .isGreaterThanOrEqualTo(Duration.ofMillis(900))
          .isLessThan(Duration.ofSeconds(4));
    } finally {
      slow.stop(0);
    }
  }

  @Test
  void properties_toString_hidesTheAccount() {
    String secret = TestData.secret("", 27);
    MediaProperties properties = properties(account(secret));

    assertThat(properties.canUpload()).isTrue();
    assertThat(properties.toString()).doesNotContain(secret);
    assertThat(properties(null).canUpload()).isFalse();
  }

  @Test
  void imageDeleteTask_deletesTheImage() {
    FakeImageStore store = new FakeImageStore();
    OneTimeTask<ImageUploads.ImageDeletion> task = configuration.imageDeleteTask(store);

    task.execute(
        new TaskInstance<>(
            ImageUploads.DELETE.getTaskName(),
            "i",
            new ImageUploads.ImageDeletion("f/a", UUID.randomUUID(), null)),
        mock(ExecutionContext.class));

    assertThat(store.deleted()).containsExactly("f/a");
  }

  private static String account(String secret) {
    return "cloudinary://%s:%s@demo".formatted(TestData.secret("", 15), secret);
  }

  private static MediaProperties properties(String url) {
    return new MediaProperties(
        url, "root", List.of("png"), DataSize.ofMegabytes(5), 6000, Duration.ofSeconds(10));
  }
}
