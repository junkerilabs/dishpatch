package dev.manish.dishpatch.shared.paging;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Page sizes that apply to every list endpoint unless the endpoint asks for smaller ones.
 *
 * @param defaultSize the page size when the request gives none
 * @param maxSize the largest page any request gets; larger requests are capped to it
 */
@Validated
@ConfigurationProperties("dishpatch.paging")
public record PagingProperties(
    @Positive @DefaultValue("50") int defaultSize, @Positive @DefaultValue("100") int maxSize) {

  /**
   * Checks that the default page size fits under the maximum.
   *
   * @throws IllegalArgumentException if the default is larger than the maximum
   */
  public PagingProperties {
    if (defaultSize > maxSize) {
      throw new IllegalArgumentException(
          "dishpatch.paging.default-size ("
              + defaultSize
              + ") must not exceed dishpatch.paging.max-size ("
              + maxSize
              + ")");
    }
  }
}
