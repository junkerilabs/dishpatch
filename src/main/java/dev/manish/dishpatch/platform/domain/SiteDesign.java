package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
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

  /** Shared by the draft and the published page, whose sections point at a block by its id. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private List<SiteHtmlBlock> htmlBlocks = List.of();

  /** Custom scripts, which operators keep and nobody publishes: a save is live at once. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private List<SiteScript> scripts = List.of();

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
   * @throws DomainException with {@code SITE_HTML_BLOCKS_MISMATCH} when it adds, drops or repeats
   *     an HTML block
   */
  public void saveDraft(SiteContent content, Change change) {
    draft = content.holding(htmlBlocks);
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
   * Adds an HTML block at the end of the page, switched off until an operator places it.
   *
   * @param block the block
   * @param change who adds it, and when
   * @throws DomainException with {@code SITE_SECTIONS_FULL} when the page or the draft has no room
   */
  public void addHtmlBlock(SiteHtmlBlock block, Change change) {
    SiteContent.Section row = SiteContent.Section.ofBlock(block.id(), false);
    published = published.with(row);
    draft = draft.with(row);
    htmlBlocks = Stream.concat(htmlBlocks.stream(), Stream.of(block)).toList();
    changed(change);
  }

  /**
   * Replaces an HTML block, live at once where it shows.
   *
   * @param block the block, with the id it has
   * @param change who changes it, and when
   * @throws DomainException with {@code SITE_HTML_BLOCK_NOT_FOUND} when there is none with that id
   */
  public void changeHtmlBlock(SiteHtmlBlock block, Change change) {
    SiteHtmlBlock current = getHtmlBlock(block.id());
    htmlBlocks = htmlBlocks.stream().map(each -> each.equals(current) ? block : each).toList();
    changed(change);
  }

  /**
   * Removes an HTML block from the published page and the draft.
   *
   * @param blockId the block
   * @param change who removes it, and when
   * @throws DomainException with {@code SITE_HTML_BLOCK_NOT_FOUND} when there is none with that id
   */
  public void removeHtmlBlock(UUID blockId, Change change) {
    SiteHtmlBlock current = getHtmlBlock(blockId);
    published = published.withoutBlock(blockId);
    draft = draft.withoutBlock(blockId);
    htmlBlocks = htmlBlocks.stream().filter(each -> !each.equals(current)).toList();
    changed(change);
  }

  /**
   * Adds a custom script.
   *
   * @param script the script
   * @param change who adds it, and when
   * @throws DomainException with {@code SITE_SCRIPTS_FULL} when there are too many
   */
  public void addScript(SiteScript script, Change change) {
    if (scripts.size() >= SiteScript.MAX_SCRIPTS) {
      throw new DomainException(
          SiteDesignErrorCode.SITE_SCRIPTS_FULL,
          "A website has at most %d scripts.".formatted(SiteScript.MAX_SCRIPTS));
    }
    scripts = Stream.concat(scripts.stream(), Stream.of(script)).toList();
    changed(change);
  }

  /**
   * Replaces a custom script.
   *
   * @param script the script, with the id it has
   * @param change who changes it, and when
   * @throws DomainException with {@code SITE_SCRIPT_NOT_FOUND} when there is none with that id
   */
  public void changeScript(SiteScript script, Change change) {
    SiteScript current = getScript(script.id());
    scripts = scripts.stream().map(each -> each.equals(current) ? script : each).toList();
    changed(change);
  }

  /**
   * Switches a custom script off.
   *
   * @param scriptId the script
   * @param change who switches it off, and when
   * @throws DomainException with {@code SITE_SCRIPT_NOT_FOUND} when there is none with that id
   */
  public void switchScriptOff(UUID scriptId, Change change) {
    changeScript(getScript(scriptId).switchedOff(change), change);
  }

  /**
   * Removes a custom script.
   *
   * @param scriptId the script
   * @param change who removes it, and when
   * @throws DomainException with {@code SITE_SCRIPT_NOT_FOUND} when there is none with that id
   */
  public void removeScript(UUID scriptId, Change change) {
    SiteScript current = getScript(scriptId);
    scripts = scripts.stream().filter(each -> !each.equals(current)).toList();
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
   * The HTML blocks, whether they show or not.
   *
   * @return the blocks, oldest first
   */
  public List<SiteHtmlBlock> getHtmlBlocks() {
    return htmlBlocks;
  }

  /**
   * One HTML block.
   *
   * @param blockId its id
   * @return the block
   * @throws DomainException with {@code SITE_HTML_BLOCK_NOT_FOUND} when there is none with that id
   */
  public SiteHtmlBlock getHtmlBlock(UUID blockId) {
    return htmlBlocks.stream()
        .filter(block -> block.id().equals(blockId))
        .findFirst()
        .orElseThrow(() ->
            new DomainException(
                SiteDesignErrorCode.SITE_HTML_BLOCK_NOT_FOUND,
                "This restaurant's home page has no such HTML block."));
  }

  /**
   * The custom scripts, on or off.
   *
   * @return the scripts, oldest first
   */
  public List<SiteScript> getScripts() {
    return scripts;
  }

  /**
   * One custom script.
   *
   * @param scriptId its id
   * @return the script
   * @throws DomainException with {@code SITE_SCRIPT_NOT_FOUND} when there is none with that id
   */
  public SiteScript getScript(UUID scriptId) {
    return scripts.stream()
        .filter(script -> script.id().equals(scriptId))
        .findFirst()
        .orElseThrow(() ->
            new DomainException(
                SiteDesignErrorCode.SITE_SCRIPT_NOT_FOUND,
                "This restaurant's website has no such script."));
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
