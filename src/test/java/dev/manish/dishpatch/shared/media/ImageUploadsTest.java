package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.FakeImageStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class ImageUploadsTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final long MEGABYTE = 1024L * 1024;

  private final FakeImageStore store = new FakeImageStore();
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final MediaProperties properties =
      new MediaProperties(
          TestPictures.bucket("", "", ""),
          "root",
          DataSize.ofMegabytes(1),
          500,
          Duration.ofSeconds(10));
  private final ImageUploads uploads =
      new ImageUploads(store, properties, scheduler, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

  private TenantContext.Scope scope;

  @BeforeEach
  void bindTenant() {
    scope = TenantContext.open(TENANT);
  }

  @AfterEach
  void unbindTenant() {
    scope.close();
  }

  @Test
  void ticket_signsOneNameInTheTenantsFolderForThePurpose() {
    UploadTicket ticket = uploads.ticket("menus/item-1", file("image/jpeg", MEGABYTE));

    assertThat(ticket.publicId())
        .startsWith("root/%s/menus/item-1/".formatted(TENANT))
        .endsWith(".jpg");
    assertThat(ticket.contentType()).isEqualTo("image/jpeg");
    assertThat(uploads.ticket("menus/item-1", file("image/jpeg", 1)).publicId())
        .isNotEqualTo(ticket.publicId());
  }

  @Test
  void ticket_typeOrSizeNotAllowed_isRefusedWithTheLimits() {
    for (ImageUploadRequest file :
        List.of(file("image/heic", 10), file("image/png", MEGABYTE + 1), file("PNG", 10))) {
      assertThatThrownBy(() -> uploads.ticket("logo", file))
          .isInstanceOf(DomainException.class)
          .hasMessageContaining("JPEG, PNG or WebP picture of at most 1 MB and 500 pixels")
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(MediaErrorCode.INVALID_IMAGE);
    }
  }

  @Test
  void ticket_oddPurpose_isRefused() {
    ImageUploadRequest file = file("image/png", 10);

    assertThatIllegalArgumentException().isThrownBy(() -> uploads.ticket("../menus", file));
    assertThatIllegalArgumentException().isThrownBy(() -> uploads.ticket("Menus", file));
  }

  @Test
  void confirm_acceptsAnUploadWithinTheLimits() {
    String id = logo("a");
    store.upload(id, "image/png", MEGABYTE, 500, 1);

    assertThat(uploads.confirm("logo", id).publicId()).isEqualTo(id);
    assertThat(store.cleaned()).containsExactly(id);
  }

  @Test
  void confirm_damagedFile_isRefusedAndDeleted() {
    FakeImageStore damaged =
        new FakeImageStore() {
          @Override
          public Optional<StoredImage> removeMetadata(StoredImage image) {
            return Optional.empty();
          }
        };
    String id = logo("a");
    damaged.upload(id, "image/png", 10, 10, 10);

    assertThatThrownBy(() ->
            new ImageUploads(damaged, properties, scheduler, Clock.systemUTC()).confirm("logo", id))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.INVALID_IMAGE);
    assertThat(damaged.deleted()).containsExactly(id);
  }

  @Test
  void confirm_refusedUpload_isDeletedAtOnce() {
    store.upload(logo("big"), "image/png", MEGABYTE + 1, 10, 10);
    store.upload(logo("tall"), "image/png", 10, 10, 501);
    store.upload(logo("empty"), "image/png", 10, 0, 10);
    store.upload(logo("flat"), "image/png", 10, 10, 0);
    store.upload(logo("wide"), "image/png", 10, 501, 10);
    store.upload(logo("gif"), "image/gif", 10, 10, 10);

    for (String name : List.of("big", "tall", "empty", "flat", "wide", "gif")) {
      assertThatThrownBy(() -> uploads.confirm("logo", logo(name)))
          .isInstanceOf(DomainException.class)
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(MediaErrorCode.INVALID_IMAGE);
    }
    assertThat(store.deleted()).hasSize(6);
  }

  @Test
  void confirm_refusedUploadThatCannotBeDeleted_isStillRefused() {
    ImageStore failing =
        new FakeImageStore() {
          @Override
          public void delete(String publicId) {
            throw new DomainException(MediaErrorCode.MEDIA_UNAVAILABLE, "down");
          }
        };
    String id = logo("gif");
    ((FakeImageStore) failing).upload(id, "image/gif", 10, 10, 10);
    ImageUploads withFailingDeletes =
        new ImageUploads(failing, properties, scheduler, Clock.systemUTC());

    assertThatThrownBy(() -> withFailingDeletes.confirm("logo", id))
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(MediaErrorCode.INVALID_IMAGE);
  }

  @Test
  void confirm_idOutsideTheFolderOrMissing_isNotFound() {
    for (String id :
        List.of(
            "root/%s/logo/a".formatted(UUID.randomUUID()), logo("../menus/a"), logo("missing"))) {
      assertThatThrownBy(() -> uploads.confirm("logo", id))
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(MediaErrorCode.IMAGE_NOT_FOUND);
    }
  }

  @Test
  void scheduleDelete_schedulesTheTaskForTheImage() {
    uploads.scheduleDelete(logo("a"));

    verify(scheduler).scheduleIfNotExists(any(SchedulableInstance.class));
  }

  private static ImageUploadRequest file(String contentType, long bytes) {
    return new ImageUploadRequest(contentType, bytes);
  }

  private static String logo(String name) {
    return "root/%s/logo/%s".formatted(TENANT, name);
  }
}
