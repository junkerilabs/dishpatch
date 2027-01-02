package dev.manish.dishpatch.shared.media;

import dev.manish.dishpatch.shared.error.DomainException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * Pictures in a bucket at any S3-compatible provider (KAN-317), through the official AWS SDK. It
 * uses only what every such provider offers: a {@code PUT}, signed for a browser or its own, a read
 * and a delete.
 */
class S3ImageStore implements ImageStore, AutoCloseable {

  /** How long a signed upload works; enough for a slow phone, short enough not to be passed on. */
  static final Duration UPLOAD_WINDOW = Duration.ofMinutes(10);

  /**
   * How much of a file is read to find its type and size. A camera's JPEG has them within its first
   * 200 KB; a picture whose embedded data pushes them past this is refused.
   */
  static final int START_BYTES = 1024 * 1024;

  /** Files checked at once, across all restaurants. */
  static final int CHECKS_AT_ONCE = 4;

  /** Files held whole in memory at once, each up to the size limit, across all restaurants. */
  static final int CLEANED_AT_ONCE = 2;

  private final S3Client s3;
  private final S3Presigner presigner;
  private final String bucket;
  private final String publicUrl;
  private final int maxBytes;

  /**
   * Creates the store.
   *
   * @param properties the bucket, its login and the limits
   */
  S3ImageStore(MediaProperties properties) {
    MediaProperties.Bucket settings = properties.bucket();
    URI endpoint = URI.create(settings.endpoint());
    Region region = Region.of(settings.region());
    StaticCredentialsProvider login =
        StaticCredentialsProvider.create(
            AwsBasicCredentials.create(settings.accessKeyId(), settings.secretAccessKey()));
    this.s3 =
        S3Client.builder()
            .endpointOverride(endpoint)
            .region(region)
            .credentialsProvider(login)
            .forcePathStyle(settings.pathStyle())
            // The SDK adds AWS's newer checksums to every request by default, which other providers
            // may refuse.
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
            .httpClient(
                UrlConnectionHttpClient.builder()
                    .connectionTimeout(properties.timeout())
                    .socketTimeout(properties.timeout())
                    .build())
            .overrideConfiguration(override -> override.apiCallTimeout(properties.timeout()))
            .build();
    this.presigner =
        S3Presigner.builder()
            .endpointOverride(endpoint)
            .region(region)
            .credentialsProvider(login)
            .serviceConfiguration(
                S3Configuration.builder().pathStyleAccessEnabled(settings.pathStyle()).build())
            .build();
    this.bucket = settings.name();
    this.publicUrl = StringUtils.trimTrailingCharacter(settings.publicUrl(), '/');
    this.maxBytes = Math.toIntExact(properties.maxSize().toBytes());
  }

  @Override
  public UploadTicket sign(String publicId, ImageFormat format, long bytes) {
    // The type and the length are part of the signature, so the provider refuses any other.
    PresignedPutObjectRequest signed =
        presigner.presignPutObject(presign ->
            presign
                .signatureDuration(UPLOAD_WINDOW)
                .putObjectRequest(put ->
                    put.bucket(bucket)
                        .key(publicId)
                        .contentType(format.contentType())
                        .contentLength(bytes)));
    return new UploadTicket(
        publicId, signed.url().toString(), format.contentType(), signed.expiration());
  }

  /**
   * {@inheritDoc}
   *
   * <p>Reads only the start of the file, and a few files at a time, so checks use a small, fixed
   * amount of memory however large the pictures are (KAN-332). A further check waits its turn; each
   * lasts at most the store's timeout.
   */
  @Override
  @ConcurrencyLimit(CHECKS_AT_ONCE)
  public Optional<StoredImage> find(String publicId) {
    try (ResponseInputStream<GetObjectResponse> file =
        s3.getObject(get -> get.bucket(bucket).key(publicId))) {
      byte[] start = file.readNBytes(START_BYTES);
      long bytes = length(file, start.length);
      if (bytes > start.length || bytes > maxBytes) {
        // The rest is not needed; closing alone would download it.
        file.abort();
      }
      if (bytes > maxBytes) {
        return Optional.of(unreadable(publicId, bytes));
      }
      return Optional.of(
          PictureHeader.read(start)
              .map(header ->
                  new StoredImage(
                      publicId,
                      url(publicId),
                      header.format().contentType(),
                      bytes,
                      header.width(),
                      header.height()))
              .orElseGet(() -> unreadable(publicId, bytes)));
    } catch (SdkException | IOException e) {
      if (isMissingFile(e)) {
        return Optional.empty();
      }
      throw unavailable("read", e);
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>Holds the whole file in memory, so only a few are worked on at once. The file is written
   * back only when something was in it, or when it is stored as another type than it is.
   */
  @Override
  @ConcurrencyLimit(CLEANED_AT_ONCE)
  public Optional<StoredImage> removeMetadata(StoredImage image) {
    ImageFormat format = ImageFormat.of(image.contentType()).orElseThrow();
    byte[] file = new byte[Math.toIntExact(image.bytes())];
    String storedType;
    try (ResponseInputStream<GetObjectResponse> stored =
        s3.getObject(get -> get.bucket(bucket).key(image.publicId()))) {
      storedType = stored.response().contentType();
      if (stored.readNBytes(file, 0, file.length) < file.length) {
        return Optional.empty();
      }
    } catch (SdkException | IOException e) {
      if (isMissingFile(e)) {
        return Optional.empty();
      }
      throw unavailable("read", e);
    }
    return PictureMetadata.without(format, file)
        .map(parts -> {
          long bytes = parts.stream().mapToLong(ByteBuffer::remaining).sum();
          if (bytes == file.length && format.contentType().equals(storedType)) {
            return image;
          }
          write(image.publicId(), format, parts, bytes);
          return new StoredImage(
              image.publicId(),
              image.url(),
              image.contentType(),
              bytes,
              image.width(),
              image.height());
        });
  }

  private void write(String publicId, ImageFormat format, List<ByteBuffer> parts, long bytes) {
    try {
      s3.putObject(
          put -> put.bucket(bucket).key(publicId).contentType(format.contentType()),
          RequestBody.fromContentProvider(
              () -> new SequenceInputStream(Collections.enumeration(streams(parts))),
              bytes,
              format.contentType()));
    } catch (SdkException e) {
      throw unavailable("write", e);
    }
  }

  private static List<InputStream> streams(List<ByteBuffer> parts) {
    return parts.stream()
        .<InputStream>map(part ->
            new ByteArrayInputStream(
                part.array(), part.arrayOffset() + part.position(), part.remaining()))
        .toList();
  }

  @Override
  public void delete(String publicId) {
    try {
      s3.deleteObject(delete -> delete.bucket(bucket).key(publicId));
    } catch (SdkException e) {
      // Most providers answer a delete of a missing file with success, some with 404: it is gone.
      if (!isMissingFile(e)) {
        throw unavailable("delete", e);
      }
    }
  }

  /**
   * The file's length: the provider's word, or counted when it gives none, until it is known to be
   * past the limit.
   */
  private long length(ResponseInputStream<GetObjectResponse> file, int alreadyRead)
      throws IOException {
    Long declared = file.response().contentLength();
    if (declared != null) {
      return declared;
    }
    byte[] buffer = new byte[8192];
    long counted = alreadyRead;
    int read = 0;
    while (read >= 0 && counted <= maxBytes) {
      read = file.read(buffer);
      counted += Math.max(read, 0);
    }
    return counted;
  }

  /** A 404 is a missing file, unless the provider says that the bucket itself is missing. */
  private static boolean isMissingFile(Exception e) {
    return e instanceof AwsServiceException answer
        && answer.statusCode() == 404
        && !(answer instanceof NoSuchBucketException);
  }

  @Override
  public void close() {
    presigner.close();
    s3.close();
  }

  private String url(String publicId) {
    return "%s/%s".formatted(publicUrl, publicId);
  }

  private StoredImage unreadable(String publicId, long bytes) {
    return new StoredImage(publicId, url(publicId), "", bytes, 0, 0);
  }

  /** Keeps the SDK's message, which may name the request, out of the answer and the logs. */
  private static DomainException unavailable(String action, Exception e) {
    return new DomainException(
        MediaErrorCode.MEDIA_UNAVAILABLE,
        "The picture store could not %s the picture (%s)"
            .formatted(action, e.getClass().getSimpleName()));
  }
}
