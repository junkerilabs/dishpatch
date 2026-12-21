package dev.manish.dishpatch.shared.media;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Direct image uploads for every module (KAN-82). A module asks for a ticket for one purpose, such
 * as {@code locations/<id>}; the browser uploads to Cloudinary with it; the module then confirms
 * the upload before it stores the image, and schedules the replaced image's delete.
 *
 * <p>Each tenant has its own folder, so a ticket or an id from one tenant never fits another.
 * Cloudinary checks the format when the file arrives, from the file itself; the confirmation checks
 * the format, size and dimensions again, and deletes an upload it refuses.
 */
public class ImageUploads {

  /** Deletes a replaced or refused image, retried until Cloudinary answers. */
  public static final TaskDescriptor<ImageDeletion> DELETE =
      TaskDescriptor.of("media-image-delete", ImageDeletion.class);

  private static final Logger LOG = LoggerFactory.getLogger(ImageUploads.class);

  private static final Pattern PURPOSE = Pattern.compile("[a-z0-9-]++(?:/[a-z0-9-]++)*+");

  private final ImageStore store;
  private final MediaProperties properties;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the uploads.
   *
   * @param store where images live
   * @param properties the formats and limits
   * @param scheduler schedules deletes
   * @param clock the source of the current time
   */
  public ImageUploads(
      ImageStore store, MediaProperties properties, SchedulerClient scheduler, Clock clock) {
    this.store = store;
    this.properties = properties;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Signs one upload into the bound tenant's folder for a purpose.
   *
   * @param purpose what the image is for, such as {@code locations/<id>}
   * @return the signed parameters
   * @throws DomainException with {@code MEDIA_NOT_CONFIGURED} when there is no account
   */
  public UploadTicket ticket(String purpose) {
    return store.sign(folder(purpose), properties.allowedFormats());
  }

  /**
   * Checks an upload made with a ticket for the same purpose.
   *
   * @param purpose what the image is for
   * @param publicId the id Cloudinary gave the upload
   * @return the image
   * @throws DomainException with {@code IMAGE_NOT_FOUND} when no such upload is in the purpose's
   *     folder, or {@code INVALID_IMAGE} when its format, size or dimensions are not allowed
   */
  public StoredImage confirm(String purpose, String publicId) {
    String folder = folder(purpose);
    if (!publicId.startsWith("%s/".formatted(folder)) || publicId.contains("..")) {
      throw notFound(publicId);
    }
    StoredImage image = store.find(publicId).orElseThrow(() -> notFound(publicId));
    String problem = problem(image);
    if (problem != null) {
      deleteNow(publicId);
      throw new DomainException(MediaErrorCode.INVALID_IMAGE, problem);
    }
    return image;
  }

  /**
   * Schedules an image's delete in the current transaction, so it runs only if the change that
   * replaced the image commits.
   *
   * @param publicId the image's id
   */
  public void scheduleDelete(String publicId) {
    scheduler.scheduleIfNotExists(
        DELETE
            .instance(publicId.replace('/', ':'))
            .data(ImageDeletion.of(publicId))
            .scheduledTo(clock.instant()));
  }

  private String folder(String purpose) {
    if (!PURPOSE.matcher(purpose).matches()) {
      throw new IllegalArgumentException("Not an upload purpose: %s".formatted(purpose));
    }
    return String.join("/", properties.rootFolder(), TenantContext.require().toString(), purpose);
  }

  private String problem(StoredImage image) {
    if (!properties.allowedFormats().contains(image.format().toLowerCase(Locale.ROOT))) {
      return "Only %s images are allowed".formatted(String.join(", ", properties.allowedFormats()));
    }
    if (image.bytes() > properties.maxSize().toBytes()) {
      return "The image is larger than %d MB".formatted(properties.maxSize().toMegabytes());
    }
    int max = properties.maxDimension();
    if (image.width() < 1 || image.height() < 1 || image.width() > max || image.height() > max) {
      return "The image must be at most %d pixels wide and high".formatted(max);
    }
    return null;
  }

  /** Deletes a refused upload at once; the request fails, so a scheduled delete would roll back. */
  private void deleteNow(String publicId) {
    try {
      store.delete(publicId);
    } catch (DomainException e) {
      LOG.warn("Could not delete refused upload {}: {}", publicId, e.getMessage());
    }
  }

  private static DomainException notFound(String publicId) {
    return new DomainException(MediaErrorCode.IMAGE_NOT_FOUND, "No upload %s".formatted(publicId));
  }

  /**
   * The image a delete task removes.
   *
   * @param publicId the image's id
   * @param tenantId the tenant it belonged to
   * @param requestId the request that scheduled the delete
   */
  public record ImageDeletion(String publicId, UUID tenantId, String requestId)
      implements TenantTaskData, RequestIdTaskData {

    static ImageDeletion of(String publicId) {
      // skipcq: JAVA-W1035 a record with three fields, not a class of static members
      return new ImageDeletion(
          publicId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
    }
  }
}
