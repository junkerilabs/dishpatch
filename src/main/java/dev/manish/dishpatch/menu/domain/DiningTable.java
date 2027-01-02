package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A table where a location seats guests (KAN-485). A removed table keeps its row, because orders
 * name it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "dining_tables")
public class DiningTable extends TenantOwnedEntity {

  /** The longest name of a room. */
  public static final int ROOM_MAX = 40;

  /** The longest name, short enough to print large. */
  public static final int NAME_MAX = 30;

  /** The most seats. */
  public static final int SEATS_MAX = 99;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String room;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private int seats;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private TableShape shape;

  // In hundredths of the plan's width and height.
  private Integer planLeft;

  private Integer planTop;

  // In percent of the usual size, as are the room's.
  @Column(nullable = false)
  private int planWidth;

  @Column(nullable = false)
  private int planHeight;

  @Column(nullable = false)
  private int roomWidth;

  @Column(nullable = false)
  private int roomHeight;

  @Column(nullable = false)
  private int sortOrder;

  // Queries leave removed tables out by it.
  @SuppressWarnings("UnusedVariable")
  private Instant archivedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected DiningTable() {}

  /**
   * A new table.
   *
   * @param locationId the location
   * @param room the room, with a name of 1 to 40 characters
   * @param name the table's name or number, 1 to 30 characters
   * @param seats how many guests it seats
   * @param look its shape, size and place on a plan
   * @param sortOrder its position among all of the location's tables
   */
  public DiningTable(UUID locationId, Room room, String name, int seats, Look look, int sortOrder) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    set(room, name, seats, look, sortOrder);
  }

  /**
   * Changes the table. Orders that were seated there keep the name it had.
   *
   * @param room the room, with a name of 1 to 40 characters
   * @param name the table's name or number, 1 to 30 characters
   * @param seats how many guests it seats
   * @param look its shape, size and place on a plan
   * @param sortOrder its position among all of the location's tables
   */
  public void change(Room room, String name, int seats, Look look, int sortOrder) {
    set(room, name, seats, look, sortOrder);
  }

  private void set(Room room, String name, int seats, Look look, int sortOrder) {
    if (seats < 1 || seats > SEATS_MAX) {
      throw new IllegalArgumentException("A table has 1 to %d seats".formatted(SEATS_MAX));
    }
    this.room = MenuRules.name(room.name(), ROOM_MAX);
    this.roomWidth = room.size().width();
    this.roomHeight = room.size().height();
    this.name = MenuRules.name(name, NAME_MAX);
    this.seats = seats;
    this.shape = look.shape();
    this.planWidth = look.size().width();
    this.planHeight = look.size().height();
    this.planLeft = look.place().map(Place::x).orElse(null);
    this.planTop = look.place().map(Place::y).orElse(null);
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Removes the table from its room.
   *
   * @param now the time
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * The room it stands in.
   *
   * @return the room's name and size
   */
  public Room getRoom() {
    return new Room(room, new PlanSize(roomWidth, roomHeight));
  }

  /**
   * The name.
   *
   * @return the name or number
   */
  public String getName() {
    return name;
  }

  /**
   * How many guests it seats.
   *
   * @return the seats
   */
  public int getSeats() {
    return seats;
  }

  /**
   * How it looks on a plan of its room.
   *
   * @return its shape and size, and its place when it has one
   */
  public Look getLook() {
    return new Look(
        shape,
        new PlanSize(planWidth, planHeight),
        Optional.ofNullable(planLeft).map(x -> new Place(x, planTop)));
  }

  /**
   * How a table looks on a plan of its room.
   *
   * @param shape its shape
   * @param size how large it is drawn
   * @param place where its middle is; empty for a table that only shows in its room's order
   */
  public record Look(TableShape shape, PlanSize size, Optional<Place> place) {

    /** Checks the parts are present. */
    public Look {
      Objects.requireNonNull(shape, "shape");
      Objects.requireNonNull(size, "size");
      Objects.requireNonNull(place, "place");
    }
  }

  /**
   * A room.
   *
   * @param name its name
   * @param size how large its plan is
   */
  public record Room(String name, PlanSize size) {

    /** Checks the parts are present. */
    public Room {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(size, "size");
    }
  }

  /**
   * How large a table or a room is drawn, in percent of its usual size. What is usual for a table
   * follows from its shape and seats.
   *
   * @param width across
   * @param height from top to bottom
   */
  public record PlanSize(int width, int height) {

    /** The smallest, in percent. */
    public static final int MIN = 50;

    /** The largest, in percent. */
    public static final int MAX = 300;

    /** As it is drawn until an owner changes it. */
    public static final PlanSize USUAL = new PlanSize(100, 100);

    /**
     * Checks that it can be drawn.
     *
     * @throws IllegalArgumentException if it is too small or too large
     */
    public PlanSize {
      if (width < MIN || width > MAX || height < MIN || height > MAX) {
        throw new IllegalArgumentException(
            "A size is %d to %d percent of the usual one".formatted(MIN, MAX));
      }
    }
  }

  /**
   * A place on a plan, in hundredths of its width and height, so that it fits any screen.
   *
   * @param x from the left
   * @param y from the top
   */
  public record Place(int x, int y) {

    /**
     * Checks that it is on the plan.
     *
     * @throws IllegalArgumentException if it is not
     */
    public Place {
      if (x < 0 || x > 100 || y < 0 || y > 100) {
        throw new IllegalArgumentException("A place is 0 to 100 from the left and from the top");
      }
    }
  }
}
