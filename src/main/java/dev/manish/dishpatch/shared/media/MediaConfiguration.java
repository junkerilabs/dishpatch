package dev.manish.dishpatch.shared.media;

import com.cloudinary.Cloudinary;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires image uploads: Cloudinary when an account is configured, and the delete task. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MediaProperties.class)
class MediaConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The image store: Cloudinary, or one that answers 503 when no account is configured.
   *
   * @param properties the account
   * @return the store
   */
  @Bean
  ImageStore imageStore(MediaProperties properties) {
    if (!properties.canUpload()) {
      return new UnconfiguredImageStore();
    }
    Cloudinary cloudinary = new Cloudinary(properties.cloudinaryUrl());
    cloudinary.config.secure = true;
    return new CloudinaryImageStore(cloudinary, CLOCK, properties.cloudinaryTimeout());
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
   * Deletes a replaced image, retried while Cloudinary cannot be reached.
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

  /** Answers 503 to every upload while no Cloudinary account is configured. */
  private static final class UnconfiguredImageStore implements ImageStore {

    @Override
    public UploadTicket sign(String folder, List<String> formats) {
      throw notConfigured();
    }

    @Override
    public Optional<StoredImage> find(String publicId) {
      throw notConfigured();
    }

    @Override
    public void delete(String publicId) {
      // Nothing can have been uploaded without an account, so nothing needs deleting.
    }

    private static DomainException notConfigured() {
      return new DomainException(
          MediaErrorCode.MEDIA_NOT_CONFIGURED, "Set CLOUDINARY_URL to allow image uploads");
    }
  }
}
