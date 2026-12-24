package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.DesignRequest;
import dev.manish.dishpatch.platform.domain.DesignRequestStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * A restaurant's design request as operators see it (KAN-312).
 *
 * @param id the request
 * @param tenantId the restaurant
 * @param tenantName the restaurant's name
 * @param note what the owner asked for
 * @param status whether it is open or done
 * @param sentBy the owner who sent it
 * @param sentAt when they sent it
 * @param doneAt when it was marked done; left out while it is open
 */
record PlatformDesignRequestResponse(
    UUID id,
    UUID tenantId,
    String tenantName,
    String note,
    DesignRequestStatus status,
    String sentBy,
    Instant sentAt,
    Instant doneAt) {

  static PlatformDesignRequestResponse of(DesignRequest request) {
    return new PlatformDesignRequestResponse(
        request.getId(),
        request.getTenant().getId(),
        request.getTenant().getName(),
        request.getNote(),
        request.getStatus(),
        request.getSentBy(),
        request.getCreatedAt(),
        request.getDoneAt().orElse(null));
  }
}
