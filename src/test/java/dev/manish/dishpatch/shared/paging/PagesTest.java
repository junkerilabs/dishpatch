package dev.manish.dishpatch.shared.paging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PagesTest {

  private static Cursor positionOf(Integer item) {
    return Cursor.of(String.valueOf(item));
  }

  @Test
  void cursorPage_extraRowFetched_dropsItAndPointsAfterLastKept() {
    CursorPageRequest request = CursorPageRequest.first(3);

    CursorPage<Integer> page = CursorPage.of(List.of(1, 2, 3, 4), request, PagesTest::positionOf);

    assertThat(page.items()).containsExactly(1, 2, 3);
    assertThat(page.next()).map(Cursor::decode).contains(Cursor.of("3"));
  }

  @Test
  void cursorPage_noExtraRow_isLastPage() {
    CursorPage<Integer> page =
        CursorPage.of(List.of(1, 2, 3), CursorPageRequest.first(3), PagesTest::positionOf);

    assertThat(page.items()).containsExactly(1, 2, 3);
    assertThat(page.nextCursor()).isNull();
    assertThat(page.next()).isEmpty();
  }

  @Test
  void cursorPage_emptyResult_isLastPage() {
    CursorPage<Integer> page =
        CursorPage.of(List.of(), CursorPageRequest.first(3), PagesTest::positionOf);

    assertThat(page.items()).isEmpty();
    assertThat(page.next()).isEmpty();
  }

  @Test
  void cursorPage_moreRowsThanFetchSize_isRejected() {
    CursorPageRequest request = CursorPageRequest.first(2);

    assertThatThrownBy(() -> CursorPage.of(List.of(1, 2, 3, 4), request, PagesTest::positionOf))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void cursorPage_itemsCannotChangeAfterBuilding() {
    List<Integer> fetched = new ArrayList<>(List.of(1, 2));
    CursorPage<Integer> page =
        CursorPage.of(fetched, CursorPageRequest.first(5), PagesTest::positionOf);

    fetched.add(3);

    assertThat(page.items()).containsExactly(1, 2);
  }

  @Test
  void cursorPageRequest_fetchesOneMoreThanLimit() {
    assertThat(CursorPageRequest.first(50).fetchSize()).isEqualTo(51);
  }

  @Test
  void cursorPageRequest_equalityAndToString() {
    Cursor cursor = Cursor.of("position-value");
    CursorPageRequest request = CursorPageRequest.after(cursor, 5);

    assertThat(request).isEqualTo(CursorPageRequest.after(cursor, 5));
    assertThat(request).hasSameHashCodeAs(CursorPageRequest.after(cursor, 5));
    assertThat(CursorPageRequest.first(5)).isNotEqualTo(request);
    assertThat(request.toString()).doesNotContain("position-value");
  }

  @Test
  void cursorPageRequest_limitBelowOne_isRejected() {
    assertThatThrownBy(() -> CursorPageRequest.first(0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void offsetPageRequest_offset_doesNotOverflow() {
    assertThat(new OffsetPageRequest(Integer.MAX_VALUE, 100).offset())
        .isEqualTo(Integer.MAX_VALUE * 100L);
  }

  @Test
  void offsetPageRequest_invalidValues_areRejected() {
    assertThatThrownBy(() -> new OffsetPageRequest(-1, 10))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OffsetPageRequest(0, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void offsetPage_of_copiesRequestValues() {
    OffsetPage<String> page = OffsetPage.of(List.of("a"), new OffsetPageRequest(2, 10), 21);

    assertThat(page).isEqualTo(new OffsetPage<>(List.of("a"), 2, 10, 21));
  }

  @Test
  void offsetPage_negativeTotal_isRejected() {
    assertThatThrownBy(() -> new OffsetPage<>(List.of(), 0, 10, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
