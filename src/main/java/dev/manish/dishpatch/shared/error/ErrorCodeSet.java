package dev.manish.dishpatch.shared.error;

import java.util.List;

/**
 * The error codes one module contributes to the catalogue.
 *
 * <p>A module registers its enum as a bean, for example {@code @Bean ErrorCodeSet menuErrorCodes()
 * { return ErrorCodeSet.of(MenuErrorCode.class); }}. The catalogue rejects duplicate codes at
 * startup.
 *
 * @param codes the codes, in declaration order
 */
public record ErrorCodeSet(List<ErrorCode> codes) {

  /**
   * Copies the codes so the set cannot change after it is registered.
   *
   * @param codes the codes, in declaration order
   */
  public ErrorCodeSet {
    codes = List.copyOf(codes);
  }

  /**
   * The set of every constant of an error code enum.
   *
   * @param type the enum
   * @param <E> the enum type
   * @return the set
   */
  public static <E extends Enum<E> & ErrorCode> ErrorCodeSet of(Class<E> type) {
    return new ErrorCodeSet(List.of(type.getEnumConstants()));
  }
}
