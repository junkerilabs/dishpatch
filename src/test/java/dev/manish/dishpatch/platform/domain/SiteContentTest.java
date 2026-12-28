package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.platform.domain.SiteContent.Section;
import dev.manish.dishpatch.platform.domain.SiteContent.SectionType;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What an owner may do with the HTML blocks on their home page (KAN-345). */
class SiteContentTest {

  private static final UUID NEWS = UUID.fromString("019b0000-0000-7000-8000-000000000001");
  private static final UUID VIDEO = UUID.fromString("019b0000-0000-7000-8000-000000000002");
  private static final List<SiteHtmlBlock> BLOCKS = List.of(block(NEWS), block(VIDEO));
  private static final Section STORY = Section.empty(SectionType.STORY, true);

  @Test
  void holding_blocksMovedAndHidden_keepsOnlyThat() {
    Section withWords =
        new Section(SectionType.HTML_BLOCK, false, "Mine", "Mine", null, null, null, VIDEO);

    assertThat(page(withWords, STORY, Section.ofBlock(NEWS, true)).holding(BLOCKS))
        .isEqualTo(page(Section.ofBlock(VIDEO, false), STORY, Section.ofBlock(NEWS, true)));
  }

  @ParameterizedTest
  @MethodSource("pagesThatChangeTheBlocks")
  void holding_blockAddedDroppedOrRepeated_isRefused(SiteContent content) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> content.holding(BLOCKS))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(SiteDesignErrorCode.SITE_HTML_BLOCKS_MISMATCH));
  }

  static Stream<SiteContent> pagesThatChangeTheBlocks() {
    Section news = Section.ofBlock(NEWS, true);
    Section video = Section.ofBlock(VIDEO, true);
    return Stream.of(
        page(STORY),
        page(news),
        page(news, news),
        page(news, video, video),
        page(news, video, Section.ofBlock(UUID.randomUUID(), true)),
        page(news, video, Section.empty(SectionType.HTML_BLOCK, true)),
        page(news, new Section(SectionType.STORY, true, null, null, null, null, null, VIDEO)));
  }

  @Test
  void blocksShown_leavesOutBlocksWhoseRowIsHidden() {
    SiteContent shown = page(Section.ofBlock(NEWS, false), Section.ofBlock(VIDEO, true)).shown();

    assertThat(shown.blocksShown(BLOCKS)).extracting(SiteHtmlBlock::id).containsExactly(VIDEO);
  }

  private static SiteHtmlBlock block(UUID id) {
    return new SiteHtmlBlock(id, "Block", SiteHtmlBlock.Width.PAGE_COLUMN, "<p>Hi</p>", List.of());
  }

  private static SiteContent page(Section... sections) {
    return new SiteContent(null, List.of(sections));
  }
}
