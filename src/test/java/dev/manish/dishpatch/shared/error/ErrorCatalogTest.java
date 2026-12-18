package dev.manish.dishpatch.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

class ErrorCatalogTest {

  @Test
  void codes_platformAndModuleSets_areSortedByName() {
    ErrorCatalog catalog =
        new ErrorCatalog(
            List.of(ErrorCodeSet.of(PlatformErrorCode.class), ErrorCodeSet.of(MenuCode.class)));

    assertThat(catalog.codes()).hasSize(PlatformErrorCode.values().length + 1);
    assertThat(catalog.codes().stream().map(ErrorCode::name).toList()).isSorted();
  }

  @Test
  void constructor_sameCodeFromTwoEnums_isRejected() {
    List<ErrorCodeSet> sets =
        List.of(ErrorCodeSet.of(PlatformErrorCode.class), ErrorCodeSet.of(ClashingCode.class));

    assertThatThrownBy(() -> new ErrorCatalog(sets))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("NOT_FOUND")
        .hasMessageContaining(ClashingCode.class.getName());
  }

  @Test
  void constructor_sameSetTwice_isAccepted() {
    ErrorCodeSet platform = ErrorCodeSet.of(PlatformErrorCode.class);

    assertThat(new ErrorCatalog(List.of(platform, platform)).codes())
        .hasSize(PlatformErrorCode.values().length);
  }

  @Test
  void constructor_codeNotUpperSnakeCase_isRejected() {
    List<ErrorCodeSet> sets = List.of(ErrorCodeSet.of(BadlyNamedCode.class));

    assertThatThrownBy(() -> new ErrorCatalog(sets))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Menu_Missing");
  }

  @Test
  void type_derivesKebabCasePathFromCode() {
    assertThat(PlatformErrorCode.INVALID_PAGE_REQUEST.type())
        .isEqualTo(URI.create("/problems/invalid-page-request"));
  }

  @ParameterizedTest
  @CsvSource({
    "400, MALFORMED_REQUEST",
    "403, ACCESS_DENIED",
    "404, NOT_FOUND",
    "405, METHOD_NOT_ALLOWED",
    "406, NOT_ACCEPTABLE",
    "413, PAYLOAD_TOO_LARGE",
    "415, UNSUPPORTED_MEDIA_TYPE",
    "409, REQUEST_REJECTED",
    "500, INTERNAL_ERROR",
    "502, INTERNAL_ERROR",
    "503, SERVICE_UNAVAILABLE"
  })
  void forStatus_mapsEachStatusToItsCode(int status, PlatformErrorCode expected) {
    assertThat(PlatformErrorCode.forStatus(HttpStatusCode.valueOf(status))).isEqualTo(expected);
  }

  @Test
  void platformCodes_carryTheStatusTheirNameImplies() {
    assertThat(PlatformErrorCode.NOT_FOUND.status()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(PlatformErrorCode.CSRF_TOKEN_INVALID.status()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(PlatformErrorCode.CSRF_TOKEN_INVALID.title())
        .isEqualTo("Missing or invalid CSRF token");
  }

  /** A module's codes with no clash. */
  enum MenuCode implements ErrorCode {
    MENU_ITEM_MISSING;

    @Override
    public HttpStatus status() {
      return HttpStatus.NOT_FOUND;
    }

    @Override
    public String title() {
      return "Menu item missing";
    }
  }

  /** A module that reuses a platform code's name. */
  enum ClashingCode implements ErrorCode {
    NOT_FOUND;

    @Override
    public HttpStatus status() {
      return HttpStatus.NOT_FOUND;
    }

    @Override
    public String title() {
      return "Not found";
    }
  }

  /** A module whose code is not UPPER_SNAKE_CASE. */
  enum BadlyNamedCode implements ErrorCode {
    Menu_Missing;

    @Override
    public HttpStatus status() {
      return HttpStatus.NOT_FOUND;
    }

    @Override
    public String title() {
      return "Menu missing";
    }
  }
}
