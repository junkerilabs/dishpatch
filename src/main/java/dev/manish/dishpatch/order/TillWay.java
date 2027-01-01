package dev.manish.dishpatch.order;

import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A way that an order is paid at a till.
 *
 * @param type what it is
 * @param tenderId which of the location's own ways to pay; only for a {@code CUSTOM_TENDER}
 * @param tenderName what that is called, which the order keeps
 */
public record TillWay(OrderTender.Type type, @Nullable UUID tenderId, @Nullable String tenderName) {

  /** Checks that the location's own way to pay is named, and only that one. */
  public TillWay {
    Objects.requireNonNull(type, "type");
    boolean custom = type == OrderTender.Type.CUSTOM_TENDER;
    if (custom != (tenderId != null) || custom != (tenderName != null)) {
      throw new IllegalArgumentException("Only the location's own way to pay has a name");
    }
  }
}
