package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.media.ShownImage;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A notice a location shows in the storefront for a while, such as a holiday menu. The text is
 * plain and the client encodes it; a line break is the only formatting.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "location_announcements")
public class Announcement extends TenantOwnedEntity {

  /** The most announcements one location may have, which keeps every list small. */
  public static final int MAX_PER_LOCATION = 20;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  private String title;

  private String body;

  @Embedded
  @AttributeOverride(name = "url", column = @Column(name = "image_url"))
  @AttributeOverride(name = "publicId", column = @Column(name = "image_public_id"))
  private ShownImage image = ShownImage.none();

  @Column(nullable = false)
  private int priority;

  @Column(nullable = false)
  private boolean published;

  private Instant startsAt;

  private Instant endsAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AnnouncementType type;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AnnouncementPlacement placement;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private AnnouncementFrequency frequency;

  /** ISO day numbers, Monday 1 to Sunday 7, in order; empty for every day. */
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false)
  private List<Short> daysOfWeek = new ArrayList<>();

  private String promoCode;

  private String buttonLabel;

  private String buttonPath;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Announcement() {}

  /**
   * A new announcement of a location.
   *
   * @param locationId the location
   * @param content what it says and when it shows
   */
  public Announcement(UUID locationId, Content content) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    apply(content);
  }

  /**
   * Replaces what the announcement says and when it shows.
   *
   * @param content the new content; the address of the uploaded picture it shows keeps that picture
   * @return the uploaded picture it no longer shows, to delete
   */
  public Optional<String> change(Content content) {
    return apply(content);
  }

  /**
   * Shows an uploaded picture.
   *
   * @param uploaded the checked upload
   * @return the uploaded picture it replaces, to delete
   */
  public Optional<String> showUpload(StoredImage uploaded) {
    return show(ShownImage.of(uploaded));
  }

  /**
   * The uploaded picture, to delete with the announcement.
   *
   * @return the picture's id, or empty when it shows none or one at a web address
   */
  public Optional<String> getUploadedImage() {
    return Optional.ofNullable(image().publicId());
  }

  private Optional<String> apply(Content content) {
    Objects.requireNonNull(content, "content");
    this.title = content.title();
    this.body = content.body();
    this.priority = content.priority();
    this.published = content.published();
    this.startsAt = content.startsAt();
    this.endsAt = content.endsAt();
    AnnouncementDisplay display = content.display();
    this.type = display.type();
    this.placement = display.placement();
    this.frequency = display.frequency();
    this.daysOfWeek =
        display.daysOfWeek().stream()
            .sorted()
            .map(day -> (short) day.getValue())
            .collect(Collectors.toCollection(ArrayList::new));
    this.promoCode = content.promoCode();
    AnnouncementButton button = content.button();
    this.buttonLabel = button == null ? null : button.label();
    this.buttonPath = button == null ? null : button.path();
    return show(image().at(content.imageUrl()));
  }

  private Optional<String> show(ShownImage next) {
    Optional<String> replaced = image().uploadReplacedBy(next);
    this.image = next;
    return replaced;
  }

  /** The picture; Hibernate loads one with no column set as {@code null}. */
  private ShownImage image() {
    return image == null ? ShownImage.none() : image;
  }

  /**
   * The location it belongs to.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What it says and when it shows.
   *
   * @return the content
   */
  public Content getContent() {
    // skipcq: JAVA-W1035 a record with many fields, not a class of static members
    return new Content(
        title,
        body,
        image().url(),
        priority,
        published,
        startsAt,
        endsAt,
        new AnnouncementDisplay(
            type,
            placement,
            frequency,
            daysOfWeek.stream().map(DayOfWeek::of).collect(Collectors.toUnmodifiableSet())),
        promoCode,
        buttonLabel == null ? null : new AnnouncementButton(buttonLabel, buttonPath));
  }

  /**
   * The version that If-Match checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * What an announcement says and when it shows.
   *
   * @param title the heading, or null
   * @param body the text, or null; at least one of title and body is set
   * @param imageUrl an https image address, or null
   * @param priority higher shows first, from 0 to 1000
   * @param published whether it may show at all
   * @param startsAt when it starts showing, or null for now
   * @param endsAt when it stops showing, or null for never
   * @param display how, where, how often and on which days it shows
   * @param promoCode the code an offer gives, or null
   * @param button a button to a page of the site, or null
   */
  public record Content(
      String title,
      String body,
      String imageUrl,
      int priority,
      boolean published,
      Instant startsAt,
      Instant endsAt,
      AnnouncementDisplay display,
      String promoCode,
      AnnouncementButton button) {

    /**
     * Checks there is some text, the times are in order and only an offer has a code.
     *
     * @throws IllegalArgumentException when both texts are missing, it ends before it starts, or
     *     something other than an offer has a promo code
     */
    public Content {
      Objects.requireNonNull(display, "display");
      if (promoCode != null && display.type() != AnnouncementType.OFFER) {
        throw new IllegalArgumentException("Only an offer can have a promo code");
      }
      if (title == null && body == null) {
        throw new IllegalArgumentException("An announcement needs a title or a body");
      }
      if (startsAt != null && endsAt != null && !endsAt.isAfter(startsAt)) {
        throw new IllegalArgumentException("An announcement must end after it starts");
      }
    }

    /**
     * Whether it shows at a time.
     *
     * @param now the time
     * @param zone the location's time zone, which decides the day
     * @return true when published, inside its start and end times and on one of its days
     */
    public boolean showsAt(Instant now, ZoneId zone) {
      return published
          && (display.daysOfWeek().isEmpty()
              || display.daysOfWeek().contains(now.atZone(zone).getDayOfWeek()))
          && Optional.ofNullable(startsAt).map(start -> !start.isAfter(now)).orElse(true)
          && Optional.ofNullable(endsAt).map(end -> end.isAfter(now)).orElse(true);
    }
  }
}
