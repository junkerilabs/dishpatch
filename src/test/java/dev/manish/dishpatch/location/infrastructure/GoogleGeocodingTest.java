package dev.manish.dishpatch.location.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocodingClient.Answer;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocodingClient.Geometry;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocodingClient.LatLng;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocodingClient.Result;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/** The lookup's handling of Google's answers, without the retry proxy (LocationMapsIT runs it). */
class GoogleGeocodingTest {

  private static final String KEY = TestData.secret("AIza", 35);

  private final GoogleGeocodingClient client = mock(GoogleGeocodingClient.class);
  private final GoogleGeocoding google =
      new GoogleGeocoding(
          client, new MapsProperties(KEY, null, Duration.ofDays(30), 1000, 10000, 100));

  @Test
  void ok_givesTheBestMatch() {
    given(client.geocode("1 main st", KEY))
        .willReturn(
            new Answer(
                "OK",
                List.of(
                    new Result(new Geometry(new LatLng(40.75, -73.99))),
                    new Result(new Geometry(new LatLng(1, 1)))),
                null));

    assertThat(google.lookUp("1 main st")).contains(new Coordinates(40.75, -73.99));
  }

  @Test
  void okWithoutResultsOrZeroResults_findsNothing() {
    given(client.geocode("a", KEY)).willReturn(new Answer("OK", null, null));
    given(client.geocode("b", KEY)).willReturn(new Answer("ZERO_RESULTS", List.of(), null));

    assertThat(google.lookUp("a")).isEmpty();
    assertThat(google.lookUp("b")).isEmpty();
  }

  @Test
  void busyAnswersAndServerErrorsAndIoErrors_areRetryable() {
    given(client.geocode("a", KEY)).willReturn(new Answer("OVER_QUERY_LIMIT", null, null));
    given(client.geocode("b", KEY))
        .willThrow(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
    given(client.geocode("c", KEY))
        .willThrow(
            new ResourceAccessException(
                "I/O error on GET request for \"https://x/?key=%s\"".formatted(KEY),
                new IOException()));

    assertThatThrownBy(() -> google.lookUp("a")).isInstanceOf(GoogleGeocoding.BusyException.class);
    assertThatThrownBy(() -> google.lookUp("b"))
        .isInstanceOf(GoogleGeocoding.BusyException.class)
        .hasMessage("Google Maps answered 503");
    assertThatThrownBy(() -> google.lookUp("c"))
        .isInstanceOf(GoogleGeocoding.BusyException.class)
        .hasMessageNotContaining(KEY)
        .hasNoCause();
  }

  @Test
  void refusalsAndUnknownAnswers_areNotRetried() {
    given(client.geocode("a", KEY))
        .willReturn(new Answer("REQUEST_DENIED", null, "The key %s is invalid".formatted(KEY)));
    given(client.geocode("b", KEY)).willThrow(new HttpClientErrorException(HttpStatus.FORBIDDEN));
    given(client.geocode("c", KEY)).willReturn(new Answer(null, null, null));

    for (String address : List.of("a", "b", "c")) {
      assertThatThrownBy(() -> google.lookUp(address))
          .isExactlyInstanceOf(GoogleGeocoding.MapsUnavailableException.class)
          .hasMessageNotContaining(KEY);
    }
  }

  @ParameterizedTest
  @NullAndEmptySource
  void refusal_withoutServerKey_isStillReported(String key) {
    GoogleGeocoding keyless =
        new GoogleGeocoding(
            client, new MapsProperties(key, null, Duration.ofDays(30), 1000, 10000, 100));
    given(client.geocode("a", key)).willReturn(new Answer("REQUEST_DENIED", null, "No key"));

    assertThatThrownBy(() -> keyless.lookUp("a"))
        .isExactlyInstanceOf(GoogleGeocoding.MapsUnavailableException.class);
  }

  @Test
  void settings_hideTheServerKeyAndSayWhetherLookupsWork() {
    MapsProperties set = new MapsProperties(KEY, "browser", Duration.ofDays(30), 1000, 10000, 100);

    assertThat(set.toString()).doesNotContain(KEY).contains("canGeocode=true");
    assertThat(new MapsProperties(null, null, Duration.ofDays(1), 1000, 10000, 100).canGeocode())
        .isFalse();
    assertThat(new MapsProperties("", null, Duration.ofDays(1), 1000, 10000, 100).canGeocode())
        .isFalse();
  }
}
