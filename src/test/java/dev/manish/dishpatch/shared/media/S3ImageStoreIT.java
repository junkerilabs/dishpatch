package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The bucket store against SeaweedFS, a real S3-compatible server that is not Amazon's and checks
 * every signature (KAN-317).
 */
class S3ImageStoreIT {

  private static final String IMAGE = "chrislusf/seaweedfs:4.58";
  private static final int S3_PORT = 8333;
  private static final String ACCESS_KEY_ID = TestData.secret("", 20);
  private static final String SECRET = TestData.secret("", 40);
  private static final String CONFIG =
      """
      {"identities": [{"name": "app", "actions": ["Admin", "Read", "Write", "List"],
        "credentials": [{"accessKey": "%s", "secretKey": "%s"}]}]}
      """
          .formatted(ACCESS_KEY_ID, SECRET);

  private static final HttpClient BROWSER = HttpClient.newHttpClient();

  private static GenericContainer<?> server;
  private static S3ImageStore store;

  @BeforeAll
  static void startServer() {
    server =
        new GenericContainer<>(IMAGE)
            .withCopyToContainer(Transferable.of(CONFIG), "/etc/seaweedfs/s3.json")
            .withCommand("server", "-s3", "-s3.config=/etc/seaweedfs/s3.json")
            .withExposedPorts(S3_PORT)
            .waitingFor(
                Wait.forHttp("/")
                    .forPort(S3_PORT)
                    .forStatusCodeMatching(status -> status < 500)
                    .withStartupTimeout(Duration.ofMinutes(2)));
    server.start();
    String endpoint = "http://%s:%d".formatted(server.getHost(), server.getMappedPort(S3_PORT));
    MediaProperties properties =
        new MediaProperties(
            TestPictures.bucket(endpoint, ACCESS_KEY_ID, SECRET),
            "root",
            DataSize.ofMegabytes(1),
            500,
            Duration.ofSeconds(20));
    try (S3Client admin =
        S3Client.builder()
            .endpointOverride(URI.create(endpoint))
            .region(Region.US_EAST_1)
            .forcePathStyle(true)
            .credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY_ID, SECRET)))
            .build()) {
      admin.createBucket(bucket -> bucket.bucket(properties.bucket().name()));
    }
    store = new S3ImageStore(properties);
  }

  @AfterAll
  static void stopServer() {
    store.close();
    server.stop();
  }

  @Test
  void signedUpload_isStoredReadAndDeleted() throws Exception {
    byte[] photo = TestPictures.picture("jpg", 40, 30);
    UploadTicket ticket = store.sign("root/t/logo/a.jpg", ImageFormat.JPEG, photo.length);

    assertThat(ticket.expiresAt()).isAfter(Instant.now().plus(Duration.ofMinutes(8)));
    assertThat(put(ticket.uploadUrl(), ticket.contentType(), photo)).isEqualTo(200);

    assertThat(store.find("root/t/logo/a.jpg"))
        .contains(
            new StoredImage(
                "root/t/logo/a.jpg",
                "https://pictures.example/root/t/logo/a.jpg",
                "image/jpeg",
                photo.length,
                40,
                30));

    store.delete("root/t/logo/a.jpg");
    assertThat(store.find("root/t/logo/a.jpg")).isEmpty();
    store.delete("root/t/logo/a.jpg");
  }

  @Test
  void signedUpload_ofAnotherSizeTypeOrName_isRefused() throws Exception {
    byte[] photo = TestPictures.picture("png", 40, 30);
    String url = store.sign("root/t/logo/b.png", ImageFormat.PNG, photo.length).uploadUrl();

    assertThat(put(url, "image/png", new byte[photo.length + 1])).isEqualTo(403);
    assertThat(put(url, "text/html", photo)).isEqualTo(403);
    assertThat(put(url.replace("/b.png", "/c.png"), "image/png", photo)).isEqualTo(403);

    assertThat(store.find("root/t/logo/b.png")).isEmpty();
    assertThat(store.find("root/t/logo/c.png")).isEmpty();
  }

  @Test
  void removeMetadata_writesThePictureBackWithoutIt() throws Exception {
    byte[] photo = TestPictures.withComment(TestPictures.picture("jpg", 40, 30), 100);
    String id = "root/t/logo/photo.png";
    // Named and declared as a PNG, as some phones' files are.
    String url = store.sign(id, ImageFormat.PNG, photo.length).uploadUrl();
    assertThat(put(url, "image/png", photo)).isEqualTo(200);

    StoredImage cleaned = store.removeMetadata(store.find(id).orElseThrow()).orElseThrow();

    assertThat(cleaned.bytes()).isLessThan(photo.length);
    assertThat(store.find(id)).contains(cleaned);
    assertThat(store.removeMetadata(cleaned)).contains(cleaned);
  }

  private static int put(String url, String contentType, byte[] file)
      throws IOException, InterruptedException {
    return BROWSER
        .send(
            HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(file))
                .build(),
            HttpResponse.BodyHandlers.discarding())
        .statusCode();
  }
}
