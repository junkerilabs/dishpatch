package dev.manish.dishpatch.coupon.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import tools.jackson.databind.json.JsonMapper;

/** Coupon bodies read with the API's JSON settings, which refuse nulls for primitives. */
@JsonTest
class CouponRequestJsonTest {

  @Autowired private JsonMapper mapper;

  @Test
  void bodyWithoutFirstOrderOnly_isNotLimitedToFirstOrders() {
    CouponController.CouponRequest request =
        mapper.readValue(
            """
            {"code":"SAVE10","type":"PERCENTAGE","percentOff":"10","validFrom":"2027-01-01T00:00:00Z"}
            """,
            CouponController.CouponRequest.class);

    assertThat(request.draft().terms().firstOrderOnly()).isFalse();
  }

  @Test
  void bodyWithFirstOrderOnly_keepsIt() {
    CouponController.CouponRequest request =
        mapper.readValue(
            """
            {"code":"WELCOME","type":"PERCENTAGE","percentOff":"10",
             "validFrom":"2027-01-01T00:00:00Z","firstOrderOnly":true}
            """,
            CouponController.CouponRequest.class);

    assertThat(request.draft().terms().firstOrderOnly()).isTrue();
  }
}
