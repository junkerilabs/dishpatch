package dev.manish.dishpatch.shared.media;

import dev.manish.dishpatch.shared.error.DomainException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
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
 * uses only what every such provider offers: a signed {@code PUT}, a read and a delete.
 */
class S3ImageStore implements ImageStore, AutoCloseable {

  /** How long a signed upload works; enough for a slow phone, short enough not to be passed on. */
  static final Duration UPLOAD_WINDOW = Duration.ofMinutes(10);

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

  @Override
  public Optional<StoredImage> find(String publicId) {
    try (ResponseInputStream<GetObjectResponse> file =
        s3.getObject(get -> get.bucket(bucket).key(publicId))) {
      // Counted here, not taken from the answer's headers, which may leave the length out.
      byte[] content = file.readNBytes(maxBytes + 1);
      if (content.length > maxBytes) {
        file.abort();
        return Optional.of(unreadable(publicId, content.length));
      }
      return Optional.of(
          PictureHeader.read(content)
              .map(header ->
                  new StoredImage(
                      publicId,
                      url(publicId),
                      header.format().contentType(),
                      content.length,
                      header.width(),
                      header.height()))
              .orElseGet(() -> unreadable(publicId, content.length)));
    } catch (SdkException | IOException e) {
      if (isMissingFile(e)) {
        return Optional.empty();
      }
      throw unavailable("read", e);
    }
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
