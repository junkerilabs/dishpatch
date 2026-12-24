package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class MediaConfigurationTest {

  private static final MediaProperties.Bucket NO_BUCKET =
      new MediaProperties.Bucket("", "", "", "", "", "", false);
  private static final String SECRET = TestData.secret("", 40);

  private final MediaConfiguration configuration = new MediaConfiguration();

  @Test
  void imageStore_withoutBucket_answersNotConfigured() {
    ImageStore store = configuration.imageStore(properties(NO_BUCKET));

    assertThatThrownBy(() -> store.sign("f/a.png", ImageFormat.PNG, 1))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_NOT_CONFIGURED);
    assertThatThrownBy(() -> store.find("f/a.png"))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.MEDIA_NOT_CONFIGURED);
    store.delete("f/a.png");
  }

  @Test
  void imageStore_withBucket_signsForIt() {
    MediaProperties.Bucket bucket =
        new MediaProperties.Bucket(
            "https://s3.example.com", "auto", "pictures", "id", SECRET, "https://p.example", false);

    UploadTicket ticket =
        configuration.imageStore(properties(bucket)).sign("f/a.png", ImageFormat.PNG, 7);

    assertThat(ticket.uploadUrl())
        .startsWith("https://pictures.s3.example.com/f/a.png?")
        .contains("X-Amz-SignedHeaders=content-length%3Bcontent-type%3Bhost")
        .doesNotContain("checksum");
  }

  @Test
  void bucket_withOnlySomeSettings_isRefusedAtStartup() {
    MediaProperties.Bucket half =
        new MediaProperties.Bucket("https://s3.example.com", "auto", "p", "id", "", "", false);

    assertThat(half.isConfigured()).isFalse();
    assertThat(half.isFullySetOrEmpty()).isFalse();
    assertThat(NO_BUCKET.isFullySetOrEmpty()).isTrue();
    assertThat(TestPictures.bucket("https://s3.example.com", "id", SECRET).isFullySetOrEmpty())
        .isTrue();
  }

  @Test
  void properties_toString_hidesTheLogin() {
    assertThat(properties(TestPictures.bucket("https://s3.example.com", "id", SECRET)).toString())
        .contains("s3.example.com")
        .doesNotContain(SECRET);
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

  private static MediaProperties properties(MediaProperties.Bucket bucket) {
    return new MediaProperties(
        bucket, "root", DataSize.ofMegabytes(5), 6000, Duration.ofSeconds(10));
  }
}
