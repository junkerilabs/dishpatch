package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Standing;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.DoubleStream;
import org.junit.jupiter.api.Test;

class BoardPlacesTest {

  private static final UUID MOVED = UUID.randomUUID();
  private static final double NOW = 1_798_761_600_000.0;

  @Test
  void onlyTicket_staysWhereItIs() {
    assertThat(BoardPlaces.moved(MOVED, List.of(), 0)).isEmpty();
  }

  @Test
  void ticket_goesToTheFront_betweenTwo_andToTheEnd() {
    List<Standing> others = at(NOW, NOW + 60_000);

    assertThat(order(others, 0)).startsWith(MOVED);
    assertThat(BoardPlaces.moved(MOVED, others, 1)).isEqualTo(Map.of(MOVED, NOW + 1));
    // An order that comes in now still goes behind it.
    assertThat(BoardPlaces.moved(MOVED, others, 2).get(MOVED))
        .isBetween(NOW + 60_000, NOW + 61_000);
  }

  @Test
  void ticketBeforeOneForTonight_staysBeforeWhatComesInNow() {
    List<Standing> others = at(NOW, NOW + 21_600_000);

    assertThat(BoardPlaces.moved(MOVED, others, 1).get(MOVED)).isLessThan(NOW + 1_000);
  }

  @Test
  void ticketBetweenTwoOfOneTime_pushesOnlyWhatIsInItsWay() {
    List<Standing> others = at(NOW, NOW, NOW, NOW + 60_000);

    Map<UUID, Double> places = BoardPlaces.moved(MOVED, others, 1);

    assertThat(places.keySet())
        .containsExactly(MOVED, others.get(1).orderId(), others.get(2).orderId());
    assertThat(order(others, 1))
        .containsExactly(
            others.get(0).orderId(),
            MOVED,
            others.get(1).orderId(),
            others.get(2).orderId(),
            others.get(3).orderId());
  }

  @Test
  void manyMovesIntoOneGap_keepTheOrder() {
    List<Standing> board = new ArrayList<>(at(NOW, NOW + 1, NOW + 2));
    for (int i = 0; i < 200; i++) {
      UUID next = UUID.randomUUID();
      List<UUID> expected = new ArrayList<>(board.stream().map(Standing::orderId).toList());
      expected.add(1, next);
      board = placed(next, board, 1);
      assertThat(board).extracting(Standing::orderId).isEqualTo(expected);
      assertThat(board).extracting(Standing::place).doesNotHaveDuplicates();
    }
  }

  private static List<Standing> at(double... places) {
    return DoubleStream.of(places)
        .mapToObj(place -> new Standing(UUID.randomUUID(), false, place))
        .toList();
  }

  private static List<UUID> order(List<Standing> others, int index) {
    return placed(MOVED, others, index).stream().map(Standing::orderId).toList();
  }

  /** The board once the places are written. */
  private static List<Standing> placed(UUID moved, List<Standing> others, int index) {
    Map<UUID, Double> places = BoardPlaces.moved(moved, others, index);
    List<Standing> board = new ArrayList<>(others);
    board.add(new Standing(moved, false, 0));
    return board.stream()
        .map(old ->
            new Standing(old.orderId(), false, places.getOrDefault(old.orderId(), old.place())))
        .sorted(Comparator.comparingDouble(Standing::place))
        .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
  }
}
