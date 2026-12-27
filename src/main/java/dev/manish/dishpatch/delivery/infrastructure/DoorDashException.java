package dev.manish.dishpatch.delivery.infrastructure;

/** DoorDash did not do what it was asked. */
public abstract sealed class DoorDashException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message what went wrong, without any key or customer detail
   */
  protected DoorDashException(String message) {
    super(message);
  }

  /**
   * DoorDash could not be reached, was too busy or failed. The same call may work later, and a
   * booking may have gone through even so.
   */
  public static final class Unavailable extends DoorDashException {

    private static final long serialVersionUID = 1L;

    Unavailable(String message) {
      super(message);
    }
  }

  /** DoorDash understood the call and said no. The same call gets the same answer. */
  public static final class Refused extends DoorDashException {

    private static final long serialVersionUID = 1L;

    private final Refusal refusal;
    private final String detail;

    /**
     * Creates the refusal.
     *
     * @param refusal what kind it is
     * @param detail DoorDash's own explanation, which may quote an address, so it is for the
     *     restaurant's staff and never for the logs
     */
    Refused(Refusal refusal, String detail) {
      super("DoorDash refused the request: %s".formatted(refusal));
      this.refusal = refusal;
      this.detail = detail;
    }

    /**
     * What kind of refusal it is.
     *
     * @return the kind
     */
    public Refusal refusal() {
      return refusal;
    }

    /**
     * DoorDash's own explanation, for the restaurant's staff.
     *
     * @return the text, empty when DoorDash gave none
     */
    public String detail() {
      return detail;
    }
  }

  /** Why DoorDash said no. */
  public enum Refusal {
    /** The access key is wrong, was removed, or may not do this. */
    CREDENTIALS,
    /** Something in the request is missing or malformed. */
    INVALID,
    /** DoorDash does not make this delivery, such as one that is too far. */
    NOT_DELIVERABLE,
    /** DoorDash has no delivery with this id. */
    UNKNOWN_DELIVERY,
    /**
     * The delivery's state rules it out: the id is already booked, or it can't be cancelled now.
     */
    CONFLICT
  }
}
