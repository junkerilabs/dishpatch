package dev.manish.dishpatch.shared.media;

import com.cloudinary.Cloudinary;
import com.cloudinary.api.ApiResponse;
import com.cloudinary.api.exceptions.NotFound;
import dev.manish.dishpatch.shared.error.DomainException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Images on Cloudinary, through its official SDK: request signing, the Admin API lookup and the
 * upload API's destroy call.
 */
class CloudinaryImageStore implements ImageStore {

  private final Cloudinary cloudinary;
  private final Clock clock;
  private final int timeoutSeconds;

  /**
   * Creates the store.
   *
   * @param cloudinary the SDK client, configured with the account
   * @param clock the source of signing times
   * @param timeout the longest wait for Cloudinary to connect or answer, in whole seconds: the
   *     SDK's HTTP client (cloudinary-http5) reads its timeout settings as seconds
   */
  CloudinaryImageStore(Cloudinary cloudinary, Clock clock, Duration timeout) {
    this.cloudinary = cloudinary;
    this.clock = clock;
    this.timeoutSeconds = Math.toIntExact(timeout.toSeconds());
    // The SDK takes the timeout two ways: its upload API reads the account's setting when each
    // call's client is built, and its Admin API reads it from each call's options (below).
    cloudinary.config.timeout = timeoutSeconds;
  }

  @Override
  public UploadTicket sign(String folder, List<String> formats) {
    long timestamp = clock.instant().getEpochSecond();
    String allowedFormats = String.join(",", formats);
    Map<String, Object> params = new TreeMap<>();
    params.put("allowed_formats", allowedFormats);
    params.put("folder", folder);
    params.put("timestamp", timestamp);
    var config = cloudinary.config;
    String signature = cloudinary.apiSignRequest(params, config.apiSecret, config.signatureVersion);
    return new UploadTicket(
        "https://api.cloudinary.com/v1_1/%s/image/upload".formatted(config.cloudName),
        config.apiKey,
        timestamp,
        signature,
        folder,
        allowedFormats);
  }

  @Override
  public Optional<StoredImage> find(String publicId) {
    ApiResponse resource;
    try {
      resource =
          cloudinary
              .api()
              .resource(publicId, Map.of("resource_type", "image", "timeout", timeoutSeconds));
    } catch (NotFound e) {
      return Optional.empty();
    } catch (Exception e) {
      throw unavailable("look up", e);
    }
    return Optional.of(
        new StoredImage(
            String.valueOf(resource.get("public_id")),
            String.valueOf(resource.get("secure_url")),
            String.valueOf(resource.get("format")),
            number(resource.get("bytes")).longValue(),
            number(resource.get("width")).intValue(),
            number(resource.get("height")).intValue()));
  }

  @Override
  public void delete(String publicId) {
    Map<?, ?> answer;
    try {
      answer =
          cloudinary
              .uploader()
              .destroy(
                  publicId,
                  Map.of("resource_type", "image", "invalidate", true, "timeout", timeoutSeconds));
    } catch (IOException e) {
      throw unavailable("delete", e);
    }
    Object result = answer.get("result");
    if (!"ok".equals(result) && !"not found".equals(result)) {
      throw new DomainException(
          MediaErrorCode.MEDIA_UNAVAILABLE,
          "Cloudinary did not delete the image: %s".formatted(result));
    }
  }

  private static Number number(Object value) {
    return value instanceof Number number ? number : 0;
  }

  /** Keeps the SDK's message, which may name the request, out of the answer and the logs. */
  private static DomainException unavailable(String action, Exception e) {
    return new DomainException(
        MediaErrorCode.MEDIA_UNAVAILABLE,
        "Cloudinary could not %s the image (%s)".formatted(action, e.getClass().getSimpleName()));
  }
}
