package dev.manish.dishpatch.shared.media;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.stream.Stream;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Picture upload settings (KAN-82, KAN-317).
 *
 * @param bucket where pictures live; without it uploads answer 503
 * @param rootFolder the folder in the bucket every tenant folder sits in
 * @param maxSize the largest upload kept
 * @param maxDimension the most pixels an upload may have in width or height
 * @param timeout the longest wait for the bucket's provider to connect or answer; without it a slow
 *     provider would hold the staff member's request for minutes
 */
@Validated
@ConfigurationProperties("dishpatch.media")
public record MediaProperties(
    @Valid @NotNull @DefaultValue Bucket bucket,
    @NotNull @Pattern(regexp = "[a-z0-9-]+") @DefaultValue("dishpatch") String rootFolder,
    @NotNull @DefaultValue("10MB") DataSize maxSize,
    @Min(1) @Max(10_000) @DefaultValue("10000") int maxDimension,
    @NotNull @DurationMin(seconds = 1) @DefaultValue("10s") Duration timeout) {

  /**
   * A bucket at any S3-compatible provider and the login to it.
   *
   * @param endpoint the provider's S3 address, such as {@code https://s3.us-east-1.amazonaws.com}
   * @param region the region requests are signed for, as the provider names it
   * @param name the bucket's name
   * @param accessKeyId the login's id
   * @param secretAccessKey the login's secret, never logged
   * @param publicUrl the {@code https} address visitors load the bucket's files from
   * @param pathStyle whether the bucket's name goes in the path instead of the host name, which
   *     some self-hosted servers need
   */
  public record Bucket(
      @DefaultValue("") @Pattern(regexp = "(https?://\\S+)?") String endpoint,
      @DefaultValue("") String region,
      @DefaultValue("") String name,
      @DefaultValue("") String accessKeyId,
      @DefaultValue("") String secretAccessKey,
      @DefaultValue("") @Pattern(regexp = "(https://\\S+)?") String publicUrl,
      @DefaultValue("false") boolean pathStyle) {

    /**
     * Whether every setting of the bucket is there.
     *
     * @return true when uploads can be signed
     */
    public boolean isConfigured() {
      return settings().allMatch(StringUtils::hasText);
    }

    /**
     * Whether the bucket is set up fully or not at all, so a forgotten setting stops the
     * application at startup instead of failing the first upload.
     *
     * @return false when only some settings are there
     */
    @AssertTrue public boolean isFullySetOrEmpty() {
      return isConfigured() || settings().noneMatch(StringUtils::hasText);
    }

    private Stream<String> settings() {
      return Stream.of(endpoint, region, name, accessKeyId, secretAccessKey, publicUrl);
    }

    /** Keeps the login out of logs. */
    @Override
    public String toString() {
      return "Bucket[endpoint=%s, region=%s, name=%s, publicUrl=%s, pathStyle=%s]"
          .formatted(endpoint, region, name, publicUrl, pathStyle);
    }
  }
}
