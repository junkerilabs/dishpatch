package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteContent.SectionType;
import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * Which home page sections show, and in what order, as a platform operator sets them (KAN-344).
 *
 * <p>It moves sections and switches them on or off, and never touches the owner's words. The
 * published page changes at once. The owner's draft gets the same changes and nothing else, so the
 * words waiting there stay unpublished and the next publish does not undo the operator's work.
 *
 * @param sections every section of the published home page once, in the new order, and any new ones
 */
@Schema(name = "SiteSectionOrder")
public record SiteSectionOrder(
    @NotNull @Size(max = SiteContent.MAX_SECTIONS) List<@NotNull @Valid Place> sections) {

  /** Copies the list. */
  public SiteSectionOrder {
    sections = sections == null ? null : sections.stream().toList();
  }

  /**
   * Puts the published home page in this order.
   *
   * @param published what visitors see now
   * @return what they see next
   * @throws DomainException with {@code SITE_SECTIONS_MISMATCH} unless this names every published
   *     section exactly once
   */
  SiteContent applyTo(SiteContent published) {
    List<Section> before = published.sections();
    List<Integer> named = sections.stream().map(Place::from).filter(Objects::nonNull).toList();
    boolean each =
        named.size() == before.size()
            && named.stream().distinct().count() == named.size()
            && sections.stream().allMatch(place -> place.fits(before));
    if (!each) {
      throw new DomainException(
          SiteDesignErrorCode.SITE_SECTIONS_MISMATCH,
          "Name every published section once, by its place and type.");
    }
    return published.withSections(
        sections.stream()
            .map(place -> place.isNew() ? place.added() : place.shownOn(before.get(place.from())))
            .toList());
  }

  /**
   * Makes the same changes to the owner's draft. A section is the same one in both when it is the
   * first, second and so on of its type, or shows the same HTML block. One the owner removed from
   * the draft stays removed, and one only the draft has stays behind the section it follows.
   *
   * @param draft the owner's draft
   * @param published what visitors saw before this order
   * @return the draft with the operator's changes
   * @throws DomainException with {@code SITE_SECTIONS_FULL} when the draft has no room for a new
   *     section
   */
  SiteContent carryTo(SiteContent draft, SiteContent published) {
    List<Integer> inDraft = placesInDraft(draft, published);
    List<Section> merged = new ArrayList<>(draft.sections());
    List<Section> before = published.sections();
    for (int i = 0; i < sections.size(); i++) {
      Place place = sections.get(i);
      Integer at = inDraft.get(i);
      if (at != null && place.changesWhatShows(before)) {
        merged.set(at, place.shownOn(merged.get(at)));
      }
    }
    return draft.withSections(isReordered() ? reordered(merged, inDraft) : merged);
  }

  /** Whether this does more than switch sections on and off. */
  boolean isReordered() {
    return !IntStream.range(0, sections.size())
        .allMatch(i -> Objects.equals(sections.get(i).from(), i));
  }

  /** For each place in this order, where its section stands in the draft, or {@code null}. */
  private List<Integer> placesInDraft(SiteContent draft, SiteContent published) {
    Map<Integer, Integer> sameAs = new HashMap<>();
    for (int i = 0; i < published.sections().size(); i++) {
      Section section = published.sections().get(i);
      Predicate<Section> alike =
          other ->
              other.type() == section.type() && Objects.equals(other.blockId(), section.blockId());
      int nth = placesOf(alike, published).indexOf(i);
      List<Integer> candidates = placesOf(alike, draft);
      if (nth < candidates.size()) {
        sameAs.put(i, candidates.get(nth));
      }
    }
    List<Integer> found = new ArrayList<>();
    for (Place place : sections) {
      // A new section takes over one of its type that waits in the draft, words and all.
      found.add(
          place.isNew()
              ? placesOf(other -> other.type() == place.type(), draft).stream()
                  .filter(at -> !sameAs.containsValue(at) && !found.contains(at))
                  .findFirst()
                  .orElse(null)
              : sameAs.get(place.from()));
    }
    return found;
  }

  private List<Section> reordered(List<Section> draft, List<Integer> inDraft) {
    // Sections only the draft has, listed under the one they follow; -1 for the start of the page.
    Map<Integer, List<Section>> followers = new HashMap<>();
    int leader = -1;
    for (int at = 0; at < draft.size(); at++) {
      if (inDraft.contains(at)) {
        leader = at;
      } else {
        followers.computeIfAbsent(leader, none -> new ArrayList<>()).add(draft.get(at));
      }
    }
    List<Section> result = new ArrayList<>(followers.getOrDefault(-1, List.of()));
    for (int i = 0; i < sections.size(); i++) {
      Integer at = inDraft.get(i);
      if (at != null) {
        result.add(draft.get(at));
        result.addAll(followers.getOrDefault(at, List.of()));
      } else if (sections.get(i).isNew()) {
        result.add(sections.get(i).added());
      }
    }
    return result;
  }

  private static List<Integer> placesOf(Predicate<Section> which, SiteContent content) {
    return IntStream.range(0, content.sections().size())
        .filter(at -> which.test(content.sections().get(at)))
        .boxed()
        .toList();
  }

  /**
   * One section's place on the page.
   *
   * @param from where the section stands in the published list that was read, counted from 0; left
   *     out for a new section
   * @param type the section's type, which must match the one at {@code from}
   * @param enabled whether visitors see it
   */
  @Schema(name = "SiteSectionPlace")
  public record Place(
      @Schema(
              description =
                  "The section's place in the published list as last read, counted from 0. Leave it"
                      + " out to add a section, which starts without words.")
          @PositiveOrZero Integer from,
      @NotNull SectionType type,
      @NotNull Boolean enabled) {

    /**
     * Whether this adds a section.
     *
     * @return true when it names no published section
     */
    boolean isNew() {
      return from == null;
    }

    /**
     * Whether this switches a published section on or off, or adds one.
     *
     * @param published the published sections before the change
     * @return true when visitors see a difference in whether it shows
     */
    boolean changesWhatShows(List<Section> published) {
      return isNew() || !published.get(from).enabled().equals(enabled);
    }

    private boolean fits(List<Section> published) {
      // An HTML block is added with its HTML, not here.
      if (isNew()) {
        return type != SectionType.HTML_BLOCK;
      }
      return from < published.size() && published.get(from).type() == type;
    }

    private Section added() {
      return Section.empty(type, enabled);
    }

    private Section shownOn(Section section) {
      return section.withEnabled(enabled);
    }
  }
}
