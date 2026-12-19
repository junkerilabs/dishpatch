package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.List;
import org.springframework.http.ETag;

/**
 * The {@code If-Match} precondition that ADR 0012 puts on every update of an editable resource,
 * with the resource's {@code ETag} built from its optimistic-lock version. Parsing and comparison
 * are Spring's own {@link ETag}; this class only adds the 428 and 412 problems.
 *
 * <pre>{@code
 * IfMatch precondition = IfMatch.require(ifMatchHeader); // 428 when the header is missing
 * precondition.check(entity.getVersion());               // 412 when it names another version
 * }</pre>
 *
 * @param tags the entity tags the client sent
 */
public record IfMatch(List<ETag> tags) {

  /**
   * Keeps a copy of the tags.
   *
   * @param tags the entity tags the client sent
   */
  public IfMatch {
    tags = List.copyOf(tags);
  }

  /**
   * The strong {@code ETag} of a resource at a version.
   *
   * @param version the resource's optimistic-lock version
   * @return the tag, written as {@code "<version>"}
   */
  public static ETag etag(long version) {
    return new ETag(Long.toString(version), false);
  }

  /**
   * Reads the {@code If-Match} header of an update.
   *
   * @param header the header value, or {@code null} when the request has none
   * @return the precondition
   * @throws DomainException with {@link PlatformErrorCode#PRECONDITION_REQUIRED} when the header is
   *     missing or names no tag
   */
  public static IfMatch require(String header) {
    List<ETag> tags = header == null ? List.of() : ETag.parse(header);
    if (tags.isEmpty()) {
      throw new DomainException(
          PlatformErrorCode.PRECONDITION_REQUIRED,
          "Send the ETag from your last read of this resource in the If-Match header.");
    }
    return new IfMatch(tags);
  }

  /**
   * Checks the precondition against the version the resource has now.
   *
   * @param currentVersion the resource's optimistic-lock version
   * @throws DomainException with {@link PlatformErrorCode#PRECONDITION_FAILED} when no tag is
   *     {@code *} or the strong tag of that version
   */
  public void check(long currentVersion) {
    ETag current = etag(currentVersion);
    if (tags.stream().noneMatch(tag -> tag.isWildcard() || tag.compare(current, true))) {
      throw new DomainException(
          PlatformErrorCode.PRECONDITION_FAILED,
          "This resource changed since you read it. Read it again and retry with its new ETag.");
    }
  }
}
