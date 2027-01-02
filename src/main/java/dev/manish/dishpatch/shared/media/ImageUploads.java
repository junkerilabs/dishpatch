package dev.manish.dishpatch.shared.media;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Direct picture uploads for every module (KAN-82). A module asks for a ticket for one purpose,
 * such as {@code locations/<id>}; the browser uploads straight to the store with it; the module
 * then confirms the upload before it shows the picture, and schedules the replaced picture's
 * delete.
 *
 * <p>Each tenant has its own folder, so a ticket or an id from one tenant never fits another. The
 * store refuses a file of another size or declared type than the ticket's. The confirmation reads
 * the file itself, checks its real type, size and dimensions, and deletes an upload it refuses.
 *
 * <p>Pictures are kept as they were sent, without what the file says about where and when it was
 * taken ({@link PictureMetadata}), and not resized: the front ends resize them when they show them.
 * An upload that is never attached stays in the bucket.
 */
public class ImageUploads {

  /** Deletes a replaced or refused image, retried until the store answers. */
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
   * @param properties the limits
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
   * @param purpose what the picture is for, such as {@code locations/<id>}
   * @param file the file's type and exact size
   * @return the signed upload
   * @throws DomainException with {@code INVALID_IMAGE} when the type or size is not allowed, or
   *     {@code MEDIA_NOT_CONFIGURED} when there is no bucket
   */
  public UploadTicket ticket(String purpose, ImageUploadRequest file) {
    ImageFormat format =
        ImageFormat.of(file.contentType())
            .filter(allowed -> file.bytes() <= properties.maxSize().toBytes())
            .orElseThrow(this::notAllowed);
    String publicId = "%s/%s.%s".formatted(folder(purpose), UUID.randomUUID(), format.extension());
    return store.sign(publicId, format, file.bytes());
  }

  /**
   * Checks an upload made with a ticket for the same purpose.
   *
   * @param purpose what the image is for
   * @param publicId the id the ticket gave the upload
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
    if (!isAllowed(image)) {
      deleteNow(publicId);
      throw notAllowed();
    }
    // Before anyone is given its address: a phone writes where a photo was taken into the file.
    return store
        .removeMetadata(image)
        .orElseThrow(() -> {
          deleteNow(publicId);
          return notAllowed();
        });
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

  private boolean isAllowed(StoredImage image) {
    int max = properties.maxDimension();
    return image.bytes() <= properties.maxSize().toBytes()
        && ImageFormat.of(image.contentType()).isPresent()
        && image.width() >= 1
        && image.height() >= 1
        && image.width() <= max
        && image.height() <= max;
  }

  /** Names every limit, so staff know which picture to send instead. */
  private DomainException notAllowed() {
    return new DomainException(
        MediaErrorCode.INVALID_IMAGE,
        "Send a JPEG, PNG or WebP picture of at most %d MB and %d pixels on each side"
            .formatted(properties.maxSize().toMegabytes(), properties.maxDimension()));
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
