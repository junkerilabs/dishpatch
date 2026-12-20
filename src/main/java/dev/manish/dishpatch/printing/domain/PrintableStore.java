package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.util.List;

/**
 * The location details printed in a receipt header. Empty text means "not set".
 *
 * @param name the location's display name
 * @param addressLines the address, one entry per printed line
 * @param phone the location's phone number in E.164 form, or empty
 * @param website the location's website, or empty
 */
public record PrintableStore(String name, List<String> addressLines, String phone, String website) {

  /** Requires every part; copies the address. */
  public PrintableStore {
    requireNonNull(name, "name");
    addressLines = List.copyOf(addressLines);
    requireNonNull(phone, "phone");
    requireNonNull(website, "website");
  }
}
