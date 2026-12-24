package dev.manish.dishpatch.platform;

import java.util.Optional;
import java.util.UUID;

/** What the email about a design request says, read when the email is built (KAN-312). */
public interface DesignRequestNotices {

  /**
   * The notice about a request that is still open.
   *
   * @param designRequestId the request
   * @return the notice, or empty when the request is gone or already done
   */
  Optional<DesignRequestNotice> open(UUID designRequestId);

  /**
   * A design request, as the operators' email tells it.
   *
   * @param restaurant the restaurant's name
   * @param sentBy the owner who sent it
   * @param note what they asked for
   */
  record DesignRequestNotice(String restaurant, String sentBy, String note) {

    /** Leaves the owner's name and words out of the logs. */
    @Override
    public String toString() {
      return "DesignRequestNotice[]";
    }
  }
}
