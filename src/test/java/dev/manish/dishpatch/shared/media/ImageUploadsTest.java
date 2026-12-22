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
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

class ImageUploadsTest {

  private static final UUID TENANT = UUID.randomUUID();

  private final FakeImageStore store = new FakeImageStore();
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final MediaProperties properties =
      new MediaProperties(
          null,
          "root",
          List.of("jpg", "png"),
          DataSize.ofKilobytes(10),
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
  void ticket_signsTheTenantsFolderForThePurpose() {
    UploadTicket ticket = uploads.ticket("menus/item-1");

    assertThat(ticket.folder()).isEqualTo("root/%s/menus/item-1".formatted(TENANT));
    assertThat(ticket.allowedFormats()).isEqualTo("jpg,png");
  }

  @Test
  void ticket_oddPurpose_isRefused() {
    assertThatIllegalArgumentException().isThrownBy(() -> uploads.ticket("../menus"));
    assertThatIllegalArgumentException().isThrownBy(() -> uploads.ticket("Menus"));
  }

  @Test
  void confirm_acceptsAnUploadWithinTheLimits() {
    String id = logo("a");
    store.upload(id, "PNG", 10 * 1024, 500, 1);

    assertThat(uploads.confirm("logo", id).publicId()).isEqualTo(id);
  }

  @Test
  void confirm_refusedUpload_isDeletedAtOnce() {
    store.upload(logo("big"), "png", 10 * 1024 + 1, 10, 10);
    store.upload(logo("tall"), "png", 10, 10, 501);
    store.upload(logo("empty"), "png", 10, 0, 10);
    store.upload(logo("flat"), "png", 10, 10, 0);
    store.upload(logo("wide"), "png", 10, 501, 10);
    store.upload(logo("gif"), "gif", 10, 10, 10);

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
    ((FakeImageStore) failing).upload(id, "gif", 10, 10, 10);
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

  private static String logo(String name) {
    return "root/%s/logo/%s".formatted(TENANT, name);
  }
}
