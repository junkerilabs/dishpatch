package dev.manish.dishpatch.support;

import dev.manish.dishpatch.shared.media.ImageFormat;
import dev.manish.dishpatch.shared.media.ImageStore;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.media.UploadTicket;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * A picture store in memory, standing in for the bucket: tests put "uploads" in it and see which
 * pictures were deleted.
 */
public class FakeImageStore implements ImageStore {

  /** When every ticket from this store stops working. */
  public static final Instant EXPIRES_AT = Instant.parse("2026-12-24T12:10:00Z");

  private final Map<String, StoredImage> images = new ConcurrentHashMap<>();
  private final Set<String> deleted = ConcurrentHashMap.newKeySet();
  private final Set<String> cleaned = ConcurrentHashMap.newKeySet();

  /**
   * Adds a picture as if the browser had uploaded it.
   *
   * @param publicId the picture's id, starting with its folder
   * @param contentType the type in the file itself, such as {@code image/png}
   * @param bytes the size
   * @param width the width
   * @param height the height
   * @return the picture
   */
  public StoredImage upload(
      String publicId, String contentType, long bytes, int width, int height) {
    StoredImage image =
        new StoredImage(publicId, urlOf(publicId), contentType, bytes, width, height);
    images.put(publicId, image);
    return image;
  }

  /**
   * Where this store serves a picture.
   *
   * @param publicId the picture's id
   * @return the address
   */
  public static String urlOf(String publicId) {
    return "https://pictures.example/%s".formatted(publicId);
  }

  /**
   * The ids of the pictures deleted so far.
   *
   * @return the ids
   */
  public Set<String> deleted() {
    return Set.copyOf(deleted);
  }

  @Override
  public UploadTicket sign(String publicId, ImageFormat format, long bytes) {
    return new UploadTicket(
        publicId,
        "https://bucket.example/%s?signed".formatted(publicId),
        format.contentType(),
        EXPIRES_AT);
  }

  @Override
  public Optional<StoredImage> find(String publicId) {
    return Optional.ofNullable(images.get(publicId));
  }

  @Override
  public Optional<StoredImage> removeMetadata(StoredImage image) {
    cleaned.add(image.publicId());
    return find(image.publicId());
  }

  /**
   * The ids of the pictures whose metadata was taken out.
   *
   * @return the ids
   */
  public Set<String> cleaned() {
    return Set.copyOf(cleaned);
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
