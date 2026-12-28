package dev.manish.dishpatch.platform.domain;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.shared.error.DomainException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a restaurant's owner puts on the home page (KAN-311): the words and pictures at the top and
 * the sections below it, in the order shown. Stored as one JSON document, and the same shape in the
 * API. Text is plain, never HTML; the storefront escapes it. Every part but a section's type may be
 * left out. Its size is limited here and by the API's limit on a request body.
 *
 * @param top the top of the home page
 * @param sections the sections below it, in order
 */
@Schema(description = "What the owner puts on the home page. Text is plain, never HTML.")
public record SiteContent(
    @Valid Top top, @Size(max = SiteContent.MAX_SECTIONS) List<@NotNull @Valid Section> sections) {

  /** The most sections a home page has. */
  static final int MAX_SECTIONS = 20;

  /** A character that may stand in an address: no white space, no control characters. */
  private static final String URL_CHARACTER = "[^\\s\\x00-\\x1F\\x7F-\\x9F]";

  /** An address of a picture or a video, 2048 characters at most. */
  static final String HTTPS_URL =
      "https://[^\\s/?#\\x00-\\x1F\\x7F-\\x9F]" + URL_CHARACTER + "{0,2039}";

  /** An address on another site, or a page of the restaurant's own such as {@code /menu}. */
  static final String LINK =
      HTTPS_URL + "|/([^\\s/\\\\\\x00-\\x1F\\x7F-\\x9F]" + URL_CHARACTER + "{0,2046})?";

  /** Nothing yet: the storefront shows the restaurant's name and its menu. */
  public static final SiteContent NONE = new SiteContent(null, null);

  /** Fills in what was left out. */
  public SiteContent {
    top = top == null ? new Top(null, null, null, null) : top;
    sections = sections == null ? List.of() : sections.stream().toList();
  }

  /**
   * What visitors get: the sections that are switched on.
   *
   * @return this content without the sections that are off
   */
  public SiteContent shown() {
    return withSections(sections.stream().filter(Section::enabled).toList());
  }

  /**
   * The same top with other sections.
   *
   * @param others the sections, in order
   * @return the new content
   * @throws DomainException with {@code SITE_SECTIONS_FULL} when there are too many
   */
  SiteContent withSections(List<Section> others) {
    if (others.size() > MAX_SECTIONS) {
      throw new DomainException(
          SiteDesignErrorCode.SITE_SECTIONS_FULL,
          "A home page has at most %d sections.".formatted(MAX_SECTIONS));
    }
    return new SiteContent(top, others);
  }

  /**
   * The same content with one more section at the end.
   *
   * @param section the section
   * @return the new content
   * @throws DomainException with {@code SITE_SECTIONS_FULL} when there is no room for it
   */
  SiteContent with(Section section) {
    return withSections(Stream.concat(sections.stream(), Stream.of(section)).toList());
  }

  /**
   * The same content without one HTML block.
   *
   * @param blockId the block
   * @return the new content
   */
  SiteContent withoutBlock(UUID blockId) {
    return withSections(
        sections.stream().filter(section -> !blockId.equals(section.blockId())).toList());
  }

  /**
   * The HTML blocks this content shows, once {@link #shown()} left out the hidden sections.
   *
   * @param blocks the restaurant's blocks
   * @return those a section here points at
   */
  public List<SiteHtmlBlock> blocksShown(List<SiteHtmlBlock> blocks) {
    return blocks.stream()
        .filter(
            block -> sections.stream().anyMatch(section -> block.id().equals(section.blockId())))
        .toList();
  }

  /**
   * Checks what the owner sends against the HTML blocks operators put on the page: the owner moves
   * them and switches them on or off, and nothing else (KAN-345).
   *
   * @param blocks the restaurant's blocks
   * @return this content, with only that kept of each block's row
   * @throws DomainException with {@code SITE_HTML_BLOCKS_MISMATCH} unless every block has exactly
   *     one row
   */
  SiteContent holding(List<SiteHtmlBlock> blocks) {
    List<UUID> rows = sections.stream().map(Section::blockId).filter(Objects::nonNull).toList();
    Set<UUID> ids = blocks.stream().map(SiteHtmlBlock::id).collect(Collectors.toSet());
    boolean onlyOnBlocks =
        sections.stream()
            .allMatch(section ->
                (section.type() == SectionType.HTML_BLOCK) == (section.blockId() != null));
    if (!onlyOnBlocks || rows.size() != ids.size() || !ids.equals(Set.copyOf(rows))) {
      throw new DomainException(
          SiteDesignErrorCode.SITE_HTML_BLOCKS_MISMATCH,
          "Keep one HTML_BLOCK section for each HTML block, with its blockId.");
    }
    return withSections(
        sections.stream()
            .map(section ->
                section.blockId() == null
                    ? section
                    : Section.ofBlock(section.blockId(), section.enabled()))
            .toList());
  }

  /**
   * The top of the home page. The {@link SiteLook} decides whether it shows one picture, several or
   * the video.
   *
   * @param heading the main line
   * @param text the words under it
   * @param imageUrls the pictures, in order
   * @param videoUrl the video, played without sound
   */
  @Schema(name = "SiteContentTop")
  public record Top(
      @Size(max = 120) @Pattern(regexp = ONE_LINE) String heading,
      @Size(max = 500) @Pattern(regexp = LINES) String text,
      @Size(max = 10) List<@NotNull @Pattern(regexp = HTTPS_URL) String> imageUrls,
      @Pattern(regexp = HTTPS_URL) String videoUrl) {

    /** Fills in what was left out. */
    public Top {
      imageUrls = imageUrls == null ? List.of() : imageUrls.stream().toList();
    }
  }

  /**
   * One section of the home page.
   *
   * @param type what kind of section it is
   * @param enabled whether visitors see it; a section that is off keeps its content
   * @param heading its title
   * @param text its words
   * @param imageUrl its picture
   * @param couponCode the coupon an offer names
   * @param items what it lists, such as dishes, photos or questions, in order
   * @param blockId the HTML block it shows; there on a section of type {@code HTML_BLOCK} and on no
   *     other
   */
  @Schema(name = "SiteSection")
  public record Section(
      @NotNull SectionType type,
      @NotNull Boolean enabled,
      @Size(max = 120) @Pattern(regexp = ONE_LINE) String heading,
      @Size(max = 4000) @Pattern(regexp = LINES) String text,
      @Pattern(regexp = HTTPS_URL) String imageUrl,
      @Size(max = 50) @Pattern(regexp = ONE_LINE) String couponCode,
      @Size(max = 30) List<@NotNull @Valid Item> items,
      UUID blockId) {

    /** Fills in what was left out. */
    public Section {
      items = items == null ? List.of() : items.stream().toList();
    }

    /**
     * The same section, switched on or off.
     *
     * @param shown whether visitors see it
     * @return the section
     */
    Section withEnabled(boolean shown) {
      return new Section(type, shown, heading, text, imageUrl, couponCode, items, blockId);
    }

    /**
     * A section without words.
     *
     * @param type its type
     * @param shown whether visitors see it
     * @return the section
     */
    static Section empty(SectionType type, boolean shown) {
      return new Section(type, shown, null, null, null, null, null, null);
    }

    /**
     * The row that shows an HTML block.
     *
     * @param blockId the block
     * @param shown whether visitors see it
     * @return the section
     */
    static Section ofBlock(UUID blockId, boolean shown) {
      return new Section(SectionType.HTML_BLOCK, shown, null, null, null, null, null, blockId);
    }
  }

  /**
   * One thing a section lists.
   *
   * @param title its name, a question or a caption
   * @param text its words, such as an answer
   * @param imageUrl its picture
   * @param linkUrl where it leads: an {@code https} address or a page of this site
   * @param menuItemId the dish it is about; one that left the menu is not shown
   */
  @Schema(name = "SiteSectionItem")
  public record Item(
      @Size(max = 200) @Pattern(regexp = ONE_LINE) String title,
      @Size(max = 2000) @Pattern(regexp = LINES) String text,
      @Pattern(regexp = HTTPS_URL) String imageUrl,
      @Pattern(regexp = LINK) String linkUrl,
      UUID menuItemId) {}

  /** The kinds of section. */
  @Schema(name = "SiteSectionType", enumAsRef = true)
  public enum SectionType {
    FEATURED_DISHES,
    DISH_SPOTLIGHTS,
    OFFER,
    MOVING_STRIP,
    STORY,
    GALLERY,
    REWARDS,
    REVIEWS,
    FEATURING,
    QUESTIONS,
    LOCATIONS,
    CATERING,
    /** HTML a platform operator added (KAN-345); the owner moves or hides it. */
    HTML_BLOCK
  }
}
