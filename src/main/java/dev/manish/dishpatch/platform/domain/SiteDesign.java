package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A restaurant's website design (KAN-311): the look, which is live as soon as an operator saves it,
 * and the home page content, which the owner edits as a draft and then publishes. One row per
 * tenant, saved with the first change.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "site_designs")
public class SiteDesign extends TenantOwnedEntity {

  @Embedded private SiteLook look;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private SiteContent draft;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private SiteContent published;

  private Instant publishedAt;

  @Column(nullable = false)
  private Instant changedAt;

  @Column(nullable = false)
  private UUID changedBy;

  @Column(nullable = false)
  private boolean changedByOperator;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected SiteDesign() {}

  private SiteDesign(SiteLook look, SiteContent content) {
    this.look = look;
    this.draft = content;
    this.published = content;
  }

  /**
   * The design a restaurant starts with: the default look and no content.
   *
   * @return a new design, not yet saved; the first change must be made before it is
   */
  public static SiteDesign defaults() {
    return new SiteDesign(SiteLook.DEFAULT, SiteContent.NONE);
  }

  /**
   * Picks another look, live at once.
   *
   * @param newLook the look
   * @param change who picks it, and when
   */
  public void changeLook(SiteLook newLook, Change change) {
    look = Objects.requireNonNull(newLook, "newLook");
    changed(change);
  }

  /**
   * Replaces the draft, which visitors do not see.
   *
   * @param content the new draft
   * @param change who saves it, and when
   */
  public void saveDraft(SiteContent content, Change change) {
    draft = Objects.requireNonNull(content, "content");
    changed(change);
  }

  /**
   * Shows, hides, moves and adds sections, live at once. The owner's draft follows, and what waits
   * in it stays unpublished.
   *
   * @param order the published sections in their new order
   * @param change who saves it, and when
   */
  public void arrangeSections(SiteSectionOrder order, Change change) {
    SiteContent before = published;
    published = order.applyTo(before);
    draft = order.carryTo(draft, before);
    changed(change);
  }

  /**
   * Shows the draft to visitors.
   *
   * @param change who publishes it, and when
   */
  public void publish(Change change) {
    published = draft;
    publishedAt = change.at();
    changed(change);
  }

  private void changed(Change change) {
    changedAt = change.at();
    changedBy = change.by();
    changedByOperator = change.operator();
  }

  /**
   * The look visitors see.
   *
   * @return the look
   */
  public SiteLook getLook() {
    return look;
  }

  /**
   * The content the owner is working on.
   *
   * @return the draft
   */
  public SiteContent getDraft() {
    return draft;
  }

  /**
   * The content visitors see.
   *
   * @return the published content
   */
  public SiteContent getPublished() {
    return published;
  }

  /**
   * When content was last published.
   *
   * @return the time, or empty when it never was
   */
  public Optional<Instant> getPublishedAt() {
    return Optional.ofNullable(publishedAt);
  }

  /**
   * The last change of any kind.
   *
   * @return who and when, or empty for a design nobody changed yet
   */
  public Optional<Change> getLastChange() {
    return changedAt == null
        ? Optional.empty()
        : Optional.of(new Change(changedAt, changedBy, changedByOperator));
  }

  /**
   * The optimistic-lock version, raised by every change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Who changed a design, and when.
   *
   * @param at when
   * @param by the member of staff's or operator's id
   * @param operator whether it was a platform operator
   */
  public record Change(Instant at, UUID by, boolean operator) {

    /** Checks the parts are present. */
    public Change {
      Objects.requireNonNull(at, "at");
      Objects.requireNonNull(by, "by");
    }
  }
}
