package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.order.OrderStatus;
import java.util.Optional;

/** What a message to a phone is about. */
public enum PushKind {
  /** To the diner: the restaurant accepted the order. */
  ORDER_ACCEPTED(PhoneApp.CUSTOMER, null),
  /** To the diner: the order is ready to pick up. */
  ORDER_READY(PhoneApp.CUSTOMER, null),
  /** To the diner: the order left for delivery. */
  ORDER_ON_ITS_WAY(PhoneApp.CUSTOMER, null),
  /** To the diner: the order was cancelled. */
  ORDER_CANCELLED(PhoneApp.CUSTOMER, null),
  /** To the diner: staff moved the order to another time. */
  ORDER_TIME_CHANGED(PhoneApp.CUSTOMER, null),
  /** To the team: {@link StaffEvent#NEW_ORDER}. */
  NEW_ORDER(PhoneApp.STAFF, StaffEvent.NEW_ORDER),
  /** To the team: {@link StaffEvent#CANCELLED_ORDER}. */
  CANCELLED_ORDER(PhoneApp.STAFF, StaffEvent.CANCELLED_ORDER),
  /** To the team: {@link StaffEvent#PRINT_FAILED}. */
  PRINT_FAILED(PhoneApp.STAFF, StaffEvent.PRINT_FAILED),
  /** To the team: {@link StaffEvent#PRINTER_OFFLINE}. */
  PRINTER_OFFLINE(PhoneApp.STAFF, StaffEvent.PRINTER_OFFLINE),
  /** To the team: {@link StaffEvent#NEW_RESERVATION}. */
  NEW_RESERVATION(PhoneApp.STAFF, StaffEvent.NEW_RESERVATION),
  /** To the team: {@link StaffEvent#CARD_DISPUTE}. */
  CARD_DISPUTE(PhoneApp.STAFF, StaffEvent.CARD_DISPUTE);

  private final PhoneApp app;
  private final StaffEvent staffEvent;

  PushKind(PhoneApp app, StaffEvent staffEvent) {
    this.app = app;
    this.staffEvent = staffEvent;
  }

  /**
   * The app it goes to.
   *
   * @return the diner's or the team's
   */
  public PhoneApp app() {
    return app;
  }

  /**
   * What someone on the team chose to hear about.
   *
   * @return the choice, or empty for a message to a diner
   */
  public Optional<StaffEvent> staffEvent() {
    return Optional.ofNullable(staffEvent);
  }

  /**
   * The sound of the app's own that it arrives with, so that a cook hears a new order without
   * looking. The app must have it: see docs/operations/push-messages.md.
   *
   * @return the sound's name, or empty for the phone's usual one
   */
  public Optional<String> sound() {
    return this == NEW_ORDER ? Optional.of("new-order") : Optional.empty();
  }

  /**
   * Whether nobody hears anything more about an order.
   *
   * @param status where the order is
   * @return true once it is finished or cancelled
   */
  public static boolean nothingFollows(OrderStatus status) {
    return switch (status) {
      case PICKED_UP, DELIVERED, SERVED, CANCELLED -> true;
      case PENDING, CONFIRMED, PREPARING, READY_FOR_PICKUP, READY, OUT_FOR_DELIVERY -> false;
    };
  }

  /**
   * What a diner is told about an order's new status.
   *
   * @param status the status it moved to
   * @return the message, or empty for a status that is not worth one
   */
  public static Optional<PushKind> ofStatus(OrderStatus status) {
    return switch (status) {
      case CONFIRMED -> Optional.of(ORDER_ACCEPTED);
      case READY_FOR_PICKUP -> Optional.of(ORDER_READY);
      case OUT_FOR_DELIVERY -> Optional.of(ORDER_ON_ITS_WAY);
      case CANCELLED -> Optional.of(ORDER_CANCELLED);
      case PENDING, PREPARING, READY, PICKED_UP, DELIVERED, SERVED -> Optional.empty();
    };
  }
}
