package dev.manish.dishpatch.platform.domain;

import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.GALLERY;
import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.HTML_BLOCK;
import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.OFFER;
import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.QUESTIONS;
import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.REVIEWS;
import static dev.manish.dishpatch.platform.domain.SiteContent.SectionType.STORY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteContent.SectionType;
import dev.manish.dishpatch.platform.domain.SiteSectionOrder.Place;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What an operator's order does to the live home page and to the owner's draft (KAN-344). */
class SiteSectionOrderTest {

  private static final SiteContent PUBLISHED =
      page(on(STORY, "Since 1998"), on(GALLERY, "Our food"), off(OFFER, "Ten off"));

  @Test
  void applyTo_movesAndSwitchesSections_andKeepsTheirWords() {
    SiteSectionOrder order =
        order(place(2, OFFER, true), place(0, STORY, true), place(1, GALLERY, false));

    assertThat(order.applyTo(PUBLISHED))
        .isEqualTo(page(on(OFFER, "Ten off"), on(STORY, "Since 1998"), off(GALLERY, "Our food")));
  }

  @Test
  void applyTo_newSection_startsWithoutWords() {
    SiteSectionOrder order = order(place(null, REVIEWS, true));

    assertThat(order.applyTo(SiteContent.NONE)).isEqualTo(page(on(REVIEWS, null)));
  }

  @ParameterizedTest
  @MethodSource("ordersThatDoNotFit")
  void applyTo_orderThatDoesNotNameEachSectionOnce_isRefused(SiteSectionOrder order) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> order.applyTo(PUBLISHED))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(SiteDesignErrorCode.SITE_SECTIONS_MISMATCH));
  }

  static Stream<SiteSectionOrder> ordersThatDoNotFit() {
    return Stream.of(
        order(),
        order(place(0, STORY, true), place(1, GALLERY, true)),
        order(place(0, STORY, true), place(0, STORY, true), place(1, GALLERY, true)),
        order(place(0, STORY, true), place(1, OFFER, true), place(2, GALLERY, true)),
        order(place(0, STORY, true), place(1, GALLERY, true), place(3, OFFER, true)));
  }

  @Test
  void carryTo_draftEqualToThePublishedPage_staysEqual() {
    SiteSectionOrder order =
        order(
            place(1, GALLERY, false),
            place(null, REVIEWS, true),
            place(2, OFFER, true),
            place(0, STORY, true));

    assertThat(order.carryTo(PUBLISHED, PUBLISHED)).isEqualTo(order.applyTo(PUBLISHED));
  }

  @Test
  void carryTo_ownersNewWords_areKeptAndMoved() {
    SiteContent draft =
        page(on(STORY, "New story"), on(GALLERY, "Our food"), off(OFFER, "Twenty off"));
    SiteSectionOrder order =
        order(place(2, OFFER, true), place(0, STORY, true), place(1, GALLERY, true));

    assertThat(order.carryTo(draft, PUBLISHED))
        .isEqualTo(page(on(OFFER, "Twenty off"), on(STORY, "New story"), on(GALLERY, "Our food")));
  }

  @Test
  void carryTo_onlySwitchedOnOrOff_leavesTheOwnersOwnOrderAndSwitches() {
    SiteContent draft =
        page(off(GALLERY, "Our food"), on(STORY, "Since 1998"), off(OFFER, "Ten off"));
    SiteSectionOrder order =
        order(place(0, STORY, false), place(1, GALLERY, true), place(2, OFFER, false));

    assertThat(order.carryTo(draft, PUBLISHED))
        .isEqualTo(page(off(GALLERY, "Our food"), off(STORY, "Since 1998"), off(OFFER, "Ten off")));
  }

  @Test
  void carryTo_sectionOnlyTheDraftHas_staysBehindTheOneItFollows() {
    SiteContent draft =
        page(
            on(REVIEWS, "First"),
            on(STORY, "Since 1998"),
            on(QUESTIONS, "Parking?"),
            on(GALLERY, "Our food"),
            off(OFFER, "Ten off"));
    SiteSectionOrder order =
        order(place(1, GALLERY, true), place(0, STORY, true), place(2, OFFER, false));

    assertThat(order.carryTo(draft, PUBLISHED))
        .isEqualTo(
            page(
                on(REVIEWS, "First"),
                on(GALLERY, "Our food"),
                on(STORY, "Since 1998"),
                on(QUESTIONS, "Parking?"),
                off(OFFER, "Ten off")));
  }

  @Test
  void carryTo_sectionTheOwnerRemovedFromTheDraft_staysRemoved() {
    SiteContent draft = page(on(STORY, "Since 1998"), off(OFFER, "Ten off"));
    SiteSectionOrder order =
        order(place(2, OFFER, false), place(1, GALLERY, false), place(0, STORY, true));

    assertThat(order.carryTo(draft, PUBLISHED))
        .isEqualTo(page(off(OFFER, "Ten off"), on(STORY, "Since 1998")));
  }

  @Test
  void carryTo_newSectionThatWaitsInTheDraft_isMovedThere_withItsWordsStillWaiting() {
    SiteContent published = page(on(STORY, "Since 1998"));
    SiteContent draft = page(on(STORY, "Since 1998"), off(REVIEWS, "Loved by locals"));
    SiteSectionOrder order = order(place(null, REVIEWS, true), place(0, STORY, true));

    assertThat(order.applyTo(published))
        .isEqualTo(page(on(REVIEWS, null), on(STORY, "Since 1998")));
    assertThat(order.carryTo(draft, published))
        .isEqualTo(page(on(REVIEWS, "Loved by locals"), on(STORY, "Since 1998")));
  }

  @Test
  void carryTo_twoSectionsOfOneType_areToldApartByTheirOrder() {
    SiteContent published = page(on(STORY, "One"), on(STORY, "Two"));
    SiteContent draft = page(on(STORY, "One, new"), on(STORY, "Two, new"));
    SiteSectionOrder order = order(place(1, STORY, true), place(0, STORY, false));

    assertThat(order.applyTo(published)).isEqualTo(page(on(STORY, "Two"), off(STORY, "One")));
    assertThat(order.carryTo(draft, published))
        .isEqualTo(page(on(STORY, "Two, new"), off(STORY, "One, new")));
  }

  @Test
  void carryTo_htmlBlocks_areToldApartByTheirIds() {
    UUID news = UUID.randomUUID();
    UUID video = UUID.randomUUID();
    SiteContent published = page(Section.ofBlock(news, false), Section.ofBlock(video, true));
    SiteContent draft = page(Section.ofBlock(video, true), Section.ofBlock(news, false));
    SiteSectionOrder order = order(place(0, HTML_BLOCK, true), place(1, HTML_BLOCK, false));

    assertThat(order.carryTo(draft, published))
        .isEqualTo(page(Section.ofBlock(video, false), Section.ofBlock(news, true)));
  }

  @Test
  void applyTo_newHtmlBlock_isRefused_becauseItNeedsItsHtml() {
    SiteSectionOrder order = order(place(null, HTML_BLOCK, true));

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> order.applyTo(SiteContent.NONE));
  }

  @Test
  void carryTo_draftWithoutRoom_isRefused() {
    SiteContent draft =
        new SiteContent(
            null, Collections.nCopies(SiteContent.MAX_SECTIONS, on(QUESTIONS, "Parking?")));
    SiteSectionOrder order = order(place(null, REVIEWS, true));

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> order.carryTo(draft, SiteContent.NONE))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(SiteDesignErrorCode.SITE_SECTIONS_FULL));
  }

  private static SiteSectionOrder order(Place... places) {
    return new SiteSectionOrder(List.of(places));
  }

  private static Place place(Integer from, SectionType type, boolean enabled) {
    return new Place(from, type, enabled);
  }

  private static SiteContent page(Section... sections) {
    return new SiteContent(null, List.of(sections));
  }

  private static Section on(SectionType type, String text) {
    return new Section(type, true, null, text, null, null, null, null);
  }

  private static Section off(SectionType type, String text) {
    return new Section(type, false, null, text, null, null, null, null);
  }
}
