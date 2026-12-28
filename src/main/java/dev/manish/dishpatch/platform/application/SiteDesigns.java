package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteDesign;
import dev.manish.dishpatch.platform.domain.SiteDesign.Change;
import dev.manish.dishpatch.platform.domain.SiteDesignErrorCode;
import dev.manish.dishpatch.platform.domain.SiteHtmlBlock;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.platform.domain.SiteSectionOrder;
import dev.manish.dishpatch.platform.infrastructure.SiteDesignRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The bound tenant's website design (KAN-311). A platform operator's look is live as soon as it is
 * saved; the owner's content waits as a draft until they publish it. The two never overwrite each
 * other: each change touches only its own part.
 *
 * <p>Until the first change a restaurant has the default design, read at version 0 without writing
 * a row. A saved row reads at its version plus one, so a client that read the default cannot
 * overwrite the first saved design.
 */
@Service
public class SiteDesigns {

  private static final String ONE_PER_TENANT = "uq_site_designs_tenant_id";
  private static final String TARGET = "site_design";

  private final SiteDesignRepository designs;
  private final AccountNames names;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param designs the design table
   * @param names the names of the people who changed a design
   * @param events publishes audit events
   * @param clock when a change is made
   */
  public SiteDesigns(
      SiteDesignRepository designs,
      AccountNames names,
      ApplicationEventPublisher events,
      Clock clock) {
    this.designs = designs;
    this.names = names;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The design as staff and operators see it.
   *
   * @return the design, or the default at version 0
   */
  @Transactional(readOnly = true)
  public DesignView view() {
    return designs.findCurrent().map(this::viewOf).orElseGet(SiteDesigns::defaultView);
  }

  /**
   * What visitors see, without looking up who changed it.
   *
   * @return the look, the published content and when it was published
   */
  @Transactional(readOnly = true)
  public PublishedDesign published() {
    SiteDesign design = current();
    SiteContent shown = design.getPublished().shown();
    return new PublishedDesign(
        design.getLook(),
        shown,
        shown.blocksShown(design.getHtmlBlocks()),
        design.getPublishedAt());
  }

  /**
   * Replaces the owner's draft. Visitors keep seeing the published content.
   *
   * @param precondition the version the caller read
   * @param content the new draft
   * @param accountId who saves it
   * @param operator whether that is a platform operator inside the restaurant, not its owner
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView saveDraft(
      IfMatch precondition, SiteContent content, UUID accountId, boolean operator) {
    return viewOf(
        change(precondition, design -> design.saveDraft(content, by(accountId, operator))));
  }

  /**
   * Shows the draft to visitors.
   *
   * @param precondition the version the caller read, so nobody publishes a draft they have not seen
   * @param accountId who publishes it
   * @param operator whether that is a platform operator inside the restaurant, not its owner
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView publish(IfMatch precondition, UUID accountId, boolean operator) {
    SiteDesign saved = change(precondition, design -> design.publish(by(accountId, operator)));
    events.publishEvent(event("SITE_DESIGN_PUBLISHED", saved));
    return viewOf(saved);
  }

  /**
   * Picks another look, live at once.
   *
   * @param precondition the version the caller read
   * @param look the look
   * @param operatorId the operator who picks it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public DesignView changeLook(IfMatch precondition, SiteLook look, UUID operatorId) {
    SiteLook before = current().getLook();
    SiteDesign saved =
        change(precondition, design -> design.changeLook(look, by(operatorId, true)));
    events.publishEvent(
        event("SITE_LOOK_CHANGED", saved)
            .withDetail(
                new ChangeSummary()
                    .add("Theme", before.theme(), look.theme())
                    .add("Header", before.header(), look.header())
                    .add("Top", before.top(), look.top())
                    .add("Footer", before.footer(), look.footer())
                    .add("Menu page", before.menu(), look.menu())
                    .text()));
    return viewOf(saved);
  }

  /**
   * Shows, hides, moves and adds home page sections, live at once. What the owner has not published
   * stays unpublished.
   *
   * @param precondition the version the caller read
   * @param order every published section in its new place, and any new ones
   * @param operatorId the operator who saves it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, {@code SITE_SECTIONS_MISMATCH} when the order does not
   *     name every published section once, or {@code SITE_SECTIONS_FULL} when the owner's draft has
   *     no room for a new one
   */
  @Transactional
  public DesignView arrangeSections(IfMatch precondition, SiteSectionOrder order, UUID operatorId) {
    SiteContent before = current().getPublished();
    SiteDesign saved =
        change(precondition, design -> design.arrangeSections(order, by(operatorId, true)));
    events.publishEvent(
        event("SITE_SECTIONS_CHANGED", saved).withDetail(whatChanged(order, before)));
    return viewOf(saved);
  }

  /**
   * Adds an HTML block to the home page, hidden at the end until an operator places it.
   *
   * @param precondition the version the caller read
   * @param input the block
   * @param operatorId the operator who adds it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, {@code SITE_HTML_BLOCK_EMPTY} when nothing in the HTML
   *     may be shown, or {@code SITE_SECTIONS_FULL} when the page has no room
   */
  @Transactional
  public DesignView addHtmlBlock(IfMatch precondition, HtmlBlockInput input, UUID operatorId) {
    SiteHtmlBlock block = cleaned(UUID.randomUUID(), input);
    SiteDesign saved =
        change(precondition, design -> design.addHtmlBlock(block, by(operatorId, true)));
    events.publishEvent(
        event("SITE_HTML_BLOCK_ADDED", saved)
            .withDetail("Name: %s; Width: %s".formatted(block.name(), block.width())));
    return viewOf(saved);
  }

  /**
   * Changes an HTML block, live at once where it shows.
   *
   * @param precondition the version the caller read
   * @param blockId the block
   * @param input its new name, width and HTML
   * @param operatorId the operator who changes it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, {@code SITE_HTML_BLOCK_EMPTY} when nothing in the HTML
   *     may be shown, or {@code SITE_HTML_BLOCK_NOT_FOUND} when there is no such block
   */
  @Transactional
  public DesignView changeHtmlBlock(
      IfMatch precondition, UUID blockId, HtmlBlockInput input, UUID operatorId) {
    SiteHtmlBlock before = current().getHtmlBlock(blockId);
    SiteHtmlBlock after = cleaned(blockId, input);
    SiteDesign saved =
        change(precondition, design -> design.changeHtmlBlock(after, by(operatorId, true)));
    ChangeSummary summary =
        new ChangeSummary()
            .note("Block: %s".formatted(before.name()))
            .add("Name", before.name(), after.name())
            .add("Width", before.width(), after.width());
    if (!before.html().equals(after.html())) {
      summary.note("HTML changed");
    }
    events.publishEvent(event("SITE_HTML_BLOCK_CHANGED", saved).withDetail(summary.text()));
    return viewOf(saved);
  }

  /**
   * Removes an HTML block from the home page and the owner's draft.
   *
   * @param precondition the version the caller read
   * @param blockId the block
   * @param operatorId the operator who removes it
   * @return the design after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, or {@code SITE_HTML_BLOCK_NOT_FOUND} when there is no
   *     such block
   */
  @Transactional
  public DesignView removeHtmlBlock(IfMatch precondition, UUID blockId, UUID operatorId) {
    SiteHtmlBlock removed = current().getHtmlBlock(blockId);
    SiteDesign saved =
        change(precondition, design -> design.removeHtmlBlock(blockId, by(operatorId, true)));
    events.publishEvent(
        event("SITE_HTML_BLOCK_REMOVED", saved).withDetail("Name: %s".formatted(removed.name())));
    return viewOf(saved);
  }

  /**
   * The bound tenant's design, for the other use cases of this module.
   *
   * @return the saved design, or a new default one
   */
  @Transactional(readOnly = true)
  public SiteDesign current() {
    return designs.findCurrent().orElseGet(SiteDesign::defaults);
  }

  private static SiteHtmlBlock cleaned(UUID id, HtmlBlockInput input) {
    SiteHtmlCleaner.Cleaned safe = SiteHtmlCleaner.clean(input.html());
    if (safe.html().isBlank()) {
      throw new DomainException(
          SiteDesignErrorCode.SITE_HTML_BLOCK_EMPTY,
          "Scripts, forms and event attributes are removed, and nothing else was left.");
    }
    return new SiteHtmlBlock(id, input.name(), input.width(), safe.html(), safe.frameSources());
  }

  private static String whatChanged(SiteSectionOrder order, SiteContent before) {
    ChangeSummary summary = new ChangeSummary();
    for (SiteSectionOrder.Place place : order.sections()) {
      if (place.from() == null) {
        summary.note("%s added, %s".formatted(place.type(), place.enabled() ? "shown" : "hidden"));
      } else if (!place.enabled().equals(before.sections().get(place.from()).enabled())) {
        summary.note("%s %s".formatted(place.type(), place.enabled() ? "shown" : "hidden"));
      }
    }
    return summary
        .add(
            "Order",
            before.sections().stream().map(Section::type).toList(),
            order.sections().stream().map(SiteSectionOrder.Place::type).toList())
        .text();
  }

  /**
   * Changes the bound tenant's design and saves it, for the use cases of this module.
   *
   * @param precondition the version the caller read
   * @param edit the change
   * @return the saved design
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read
   */
  @Transactional
  public SiteDesign change(IfMatch precondition, Consumer<SiteDesign> edit) {
    Optional<SiteDesign> saved = designs.findCurrent();
    precondition.check(saved.map(SiteDesigns::versionOf).orElse(0L));
    SiteDesign design = saved.orElseGet(SiteDesign::defaults);
    edit.accept(design);
    // Two first changes at the same moment: the second one's row is refused.
    return UniqueConstraints.save(
        () -> designs.saveAndFlush(design),
        ONE_PER_TENANT,
        () ->
            new DomainException(
                PlatformErrorCode.STALE_VERSION, "The design was changed by another request."));
  }

  private Change by(UUID accountId, boolean operator) {
    return new Change(clock.instant(), accountId, operator);
  }

  private static AuditEvent event(String action, SiteDesign design) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, null, TARGET, design.getId().toString());
  }

  /**
   * The version a change must name: 0 for the default design nobody saved yet.
   *
   * @param design the design
   * @return the version
   */
  static long versionOf(SiteDesign design) {
    return design.getLastChange().isEmpty() ? 0 : design.getVersion() + 1;
  }

  private static DesignView defaultView() {
    SiteDesign none = SiteDesign.defaults();
    return new DesignView(
        none.getLook(),
        none.getDraft(),
        none.getPublished(),
        none.getHtmlBlocks(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        0);
  }

  private DesignView viewOf(SiteDesign saved) {
    return new DesignView(
        saved.getLook(),
        saved.getDraft(),
        saved.getPublished(),
        saved.getHtmlBlocks(),
        saved.getPublishedAt(),
        saved.getLastChange(),
        saved
            .getLastChange()
            .flatMap(change ->
                change.operator() ? names.ofOperator(change.by()) : names.ofUser(change.by())),
        versionOf(saved));
  }

  /**
   * A design as visitors see it.
   *
   * @param look the look
   * @param content the published sections that are switched on
   * @param htmlBlocks the HTML blocks those sections show
   * @param publishedAt when content was last published, if it ever was
   */
  public record PublishedDesign(
      SiteLook look,
      SiteContent content,
      List<SiteHtmlBlock> htmlBlocks,
      Optional<Instant> publishedAt) {}

  /**
   * An HTML block as an operator types it.
   *
   * @param name what operators and the owner know it by
   * @param width how wide it is drawn
   * @param html the HTML, not cleaned yet
   */
  public record HtmlBlockInput(String name, SiteHtmlBlock.Width width, String html) {}

  /**
   * A design as staff and operators see it.
   *
   * @param look the look visitors see
   * @param draft the content the owner is working on
   * @param published the content visitors see
   * @param htmlBlocks the HTML blocks operators added, whether they show or not
   * @param publishedAt when content was last published, if it ever was
   * @param lastChange who changed the design last, and when, if anyone did
   * @param lastChangeName that person's name, while their account exists
   * @param version the version a change must name; 0 for the default design
   */
  public record DesignView(
      SiteLook look,
      SiteContent draft,
      SiteContent published,
      List<SiteHtmlBlock> htmlBlocks,
      Optional<Instant> publishedAt,
      Optional<Change> lastChange,
      Optional<String> lastChangeName,
      long version) {

    /**
     * Whether the owner saved something visitors do not see yet.
     *
     * @return true when the draft differs from the published content
     */
    public boolean hasUnpublishedChanges() {
      return !draft.equals(published);
    }
  }
}
