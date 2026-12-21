package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.CustomerAddress.AddressDetails;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.PrecisionModel;

class CustomerAddressTest {

  private static final GeometryFactory WGS84 = new GeometryFactory(new PrecisionModel(), 4326);

  @Test
  void change_sameStreetNewLabel_keepsThePoint() {
    CustomerAddress address = located(details("Home", "1 Main St"));

    address.change(details("Flat", "1 Main St"));

    assertThat(address.getPoint()).isPresent();
    assertThat(address.getDetails().label()).isEqualTo("Flat");
  }

  @Test
  void change_newStreet_clearsThePointUntilGeocodedAgain() {
    CustomerAddress address = located(details("Home", "1 Main St"));

    address.change(details("Home", "9 Elm St"));

    assertThat(address.getPoint()).isEmpty();
  }

  @Test
  void new_storesTheCountryCodeInUpperCaseAndIsNotDefault() {
    CustomerAddress address =
        new CustomerAddress(
            UUID.randomUUID(),
            new AddressDetails(null, "1 Main St", null, "Austin", "TX", "78701", "us", null));

    assertThat(address.getDetails().countryCode()).isEqualTo("US");
    assertThat(address.isDefault()).isFalse();
  }

  @ParameterizedTest
  @MethodSource("movedAddresses")
  void change_anyOtherAddressPart_clearsThePoint(AddressDetails moved) {
    CustomerAddress address = located(details("Home", "1 Main St"));

    address.change(moved);

    assertThat(address.getPoint()).isEmpty();
  }

  @Test
  void change_lowerCaseSameCountry_keepsThePoint() {
    CustomerAddress address = located(details("Home", "1 Main St"));

    address.change(
        new AddressDetails("Home", "1 Main St", null, "Austin", "TX", "78701", "us", "Ring"));

    assertThat(address.getPoint()).isPresent();
  }

  static Stream<AddressDetails> movedAddresses() {
    return Stream.of(
        new AddressDetails("Home", "1 Main St", "Unit 2", "Austin", "TX", "78701", "US", "Ring"),
        new AddressDetails("Home", "1 Main St", null, "Dallas", "TX", "78701", "US", "Ring"),
        new AddressDetails("Home", "1 Main St", null, "Austin", "CA", "78701", "US", "Ring"),
        new AddressDetails("Home", "1 Main St", null, "Austin", "TX", "78702", "US", "Ring"),
        new AddressDetails("Home", "1 Main St", null, "Austin", "TX", "78701", "CA", "Ring"));
  }

  private static CustomerAddress located(AddressDetails details) {
    CustomerAddress address = new CustomerAddress(UUID.randomUUID(), details);
    address.locate(WGS84.createPoint(new Coordinate(-97.74, 30.27)));
    return address;
  }

  private static AddressDetails details(String label, String line1) {
    return new AddressDetails(label, line1, null, "Austin", "TX", "78701", "US", "Ring");
  }
}
