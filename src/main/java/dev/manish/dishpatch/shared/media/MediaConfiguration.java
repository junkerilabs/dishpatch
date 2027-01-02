package dev.manish.dishpatch.shared.media;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import java.util.Optional;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires picture uploads: the bucket when one is configured, and the delete task. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The picture store: the bucket, or one that answers 503 when none is configured.
   *
   * @param properties the bucket
   * @return the store
   */
  @Bean
  ImageStore imageStore(MediaProperties properties) {
    return properties.bucket().isConfigured()
        ? new S3ImageStore(properties)
        : new UnconfiguredImageStore();
  }

  /**
   * The upload use cases.
   *
   * @param store where images live
   * @param properties the formats and limits
   * @param scheduler schedules deletes
   * @return the use cases
   */
  @Bean
  ImageUploads imageUploads(
      ImageStore store, MediaProperties properties, SchedulerClient scheduler) {
    return new ImageUploads(store, properties, scheduler, CLOCK);
  }

  /**
   * Deletes a replaced image, retried while the store cannot be reached.
   *
   * @param store where images live
   * @return the task
   */
  @Bean
  OneTimeTask<ImageUploads.ImageDeletion> imageDeleteTask(ImageStore store) {
    return Tasks.oneTime(ImageUploads.DELETE)
        .onFailure(SideEffectRetries.<ImageUploads.ImageDeletion>retryThenKeep())
        .execute((instance, context) -> store.delete(instance.getData().publicId()));
  }

  /** Answers 503 to every upload while no bucket is configured. */
  private static final class UnconfiguredImageStore implements ImageStore {

    @Override
    public UploadTicket sign(String publicId, ImageFormat format, long bytes) {
      throw notConfigured();
    }

    @Override
    public Optional<StoredImage> find(String publicId) {
      throw notConfigured();
    }

    @Override
    public Optional<StoredImage> removeMetadata(StoredImage image) {
      throw notConfigured();
    }

    @Override
    public void delete(String publicId) {
      // Nothing can have been uploaded without a bucket, so nothing needs deleting.
    }

    private static DomainException notConfigured() {
      return new DomainException(
          MediaErrorCode.MEDIA_NOT_CONFIGURED,
          "Set the MEDIA_BUCKET_ settings to allow picture uploads");
    }
  }
}
