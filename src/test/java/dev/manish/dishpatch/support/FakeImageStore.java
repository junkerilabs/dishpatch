package dev.manish.dishpatch.support;

import dev.manish.dishpatch.shared.media.ImageStore;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.media.UploadTicket;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * An image store in memory, standing in for Cloudinary: tests put "uploads" in it and see which
 * images were deleted.
 */
public class FakeImageStore implements ImageStore {

  private final Map<String, StoredImage> images = new ConcurrentHashMap<>();
  private final Set<String> deleted = ConcurrentHashMap.newKeySet();

  /**
   * Adds an image as if the browser had uploaded it.
   *
   * @param publicId the image's id, starting with its folder
   * @param format the format, such as {@code png}
   * @param bytes the size
   * @param width the width
   * @param height the height
   * @return the image
   */
  public StoredImage upload(String publicId, String format, long bytes, int width, int height) {
    StoredImage image =
        new StoredImage(
            publicId,
            "https://res.cloudinary.example/" + publicId + "." + format,
            format,
            bytes,
            width,
            height);
    images.put(publicId, image);
    return image;
  }

  /**
   * The ids of the images deleted so far.
   *
   * @return the ids
   */
  public Set<String> deleted() {
    return Set.copyOf(deleted);
  }

  @Override
  public UploadTicket sign(String folder, List<String> formats) {
    return new UploadTicket(
        "https://api.cloudinary.example/v1_1/test/image/upload",
        "test-api-key",
        1_700_000_000L,
        "test-signature",
        folder,
        String.join(",", formats));
  }

  @Override
  public Optional<StoredImage> find(String publicId) {
    return Optional.ofNullable(images.get(publicId));
  }

  @Override
  public void delete(String publicId) {
    images.remove(publicId);
    deleted.add(publicId);
  }

  /** Replaces the real store in a test's application context. */
  @TestConfiguration(proxyBeanMethods = false)
  public static class Config {

    @Bean
    @Primary
    FakeImageStore fakeImageStore() {
      return new FakeImageStore();
    }
  }
}
