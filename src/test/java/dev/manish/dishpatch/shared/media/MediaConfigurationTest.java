package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.FakeImageStore;
import java.util.List;
import java.util.UUID;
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
    assertThat(configuration.imageStore(properties("cloudinary://k:s@demo")))
        .isInstanceOf(CloudinaryImageStore.class);
  }

  @Test
  void properties_toString_hidesTheAccount() {
    MediaProperties properties = properties("cloudinary://k:very-secret@demo");

    assertThat(properties.canUpload()).isTrue();
    assertThat(properties.toString()).doesNotContain("very-secret");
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

  private static MediaProperties properties(String url) {
    return new MediaProperties(url, "root", List.of("png"), DataSize.ofMegabytes(5), 6000);
  }
}
