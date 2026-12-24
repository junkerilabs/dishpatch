package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.DesignRequest;
import dev.manish.dishpatch.platform.domain.DesignRequestStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * A design change the restaurant asked for (KAN-312).
 *
 * @param id the request
 * @param note what the owner asked for
 * @param status whether it is open or done
 * @param sentBy the owner who sent it
 * @param sentAt when they sent it
 * @param doneAt when Dishpatch marked it done; left out while it is open
 */
record DesignRequestResponse(
    UUID id,
    String note,
    DesignRequestStatus status,
    String sentBy,
    Instant sentAt,
    Instant doneAt) {

  static DesignRequestResponse of(DesignRequest request) {
    return new DesignRequestResponse(
        request.getId(),
        request.getNote(),
        request.getStatus(),
        request.getSentBy(),
        request.getCreatedAt(),
        request.getDoneAt().orElse(null));
  }
}
