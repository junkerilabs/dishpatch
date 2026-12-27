package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What printer traffic may cost the application (KAN-272), on a clock the test moves. */
class PrinterMessageGateTest {

  private static final Set<String> CLAIMED = Set.of("PRINTER1", "PRINTER2");

  private final AtomicLong nanos = new AtomicLong();
  private final AtomicInteger lookups = new AtomicInteger();
  private PrinterMessageGate gate;

  @BeforeEach
  void setUp() {
    nanos.set(Duration.ofDays(1).toNanos());
    gate = gate(CLAIMED::contains);
  }

  private PrinterMessageGate gate(Predicate<String> claimed) {
    TimeMeter time =
        new TimeMeter() {
          @Override
          public long currentTimeNanos() {
            return nanos.get();
          }

          @Override
          public boolean isWallClockBased() {
            return false;
          }
        };
    Ticker ticker = nanos::get;
    return new PrinterMessageGate(
        id -> {
          lookups.incrementAndGet();
          return claimed.test(id);
        },
        time,
        ticker);
  }

  private void advance(Duration duration) {
    nanos.addAndGet(duration.toNanos());
  }

  @Test
  void admit_stopsAtThePlatformBudget_andRefillsOverTheNextSecond() {
    int admitted = 0;
    for (int i = 0; i < PrinterMessageGate.MESSAGES_PER_SECOND + 100; i++) {
      admitted += gate.admit() ? 1 : 0;
    }
    assertThat(admitted).isEqualTo(PrinterMessageGate.MESSAGES_PER_SECOND);

    advance(Duration.ofSeconds(1));
    assertThat(gate.admit()).isTrue();
  }

  @Test
  void record_aClaimedPrinter_isRecorded_andTheLookupIsCached() {
    assertThat(gate.record("PRINTER1", false)).isTrue();
    assertThat(gate.record("PRINTER1", false)).isTrue();

    assertThat(lookups).hasValue(1);
  }

  @Test
  void sender_aPrinterThatMovedToItsOwnTopics_staysThereWithoutAnotherLookup() {
    assertThat(gate.sender("PRINTER1")).isEqualTo(PrinterSenders.Sender.SHARED_TOPICS);

    gate.movedToOwnTopics("PRINTER1");

    assertThat(gate.sender("PRINTER1")).isEqualTo(PrinterSenders.Sender.OWN_TOPICS);
    assertThat(gate.isClaimed("PRINTER1")).isTrue();
    assertThat(lookups).hasValue(1);
  }

  @Test
  void record_anUnknownId_isDropped_andAskedAgainOnlyAfterSeconds() {
    assertThat(gate.record("STRANGER", false)).isFalse();
    assertThat(gate.record("STRANGER", false)).isFalse();
    assertThat(lookups).hasValue(1);

    advance(PrinterMessageGate.UNKNOWN_TTL.plusSeconds(1));
    assertThat(gate.record("STRANGER", false)).isFalse();
    assertThat(lookups).hasValue(2);
  }

  @Test
  void record_aPrinterClaimedAfterItsFirstMessage_isSeenOnceTheUnknownAnswerExpires() {
    Set<String> claimed = new java.util.concurrent.CopyOnWriteArraySet<>();
    gate = gate(claimed::contains);
    assertThat(gate.record("NEWPRINTER", false)).isFalse();

    claimed.add("NEWPRINTER");
    advance(PrinterMessageGate.UNKNOWN_TTL.plusSeconds(1));

    assertThat(gate.record("NEWPRINTER", false)).isTrue();
  }

  @Test
  void record_manyMadeUpIds_spendOnlyTheLookupBudget() {
    for (int i = 0; i < 1_000; i++) {
      gate.record("MADEUP" + i, false);
    }

    assertThat(lookups).hasValue((int) PrinterMessageGate.LOOKUPS_PER_SECOND);
  }

  @Test
  void record_aClaimedPrinterAlreadyKnown_isNotHeldBackBySpentLookups() {
    gate.record("PRINTER1", false);
    for (int i = 0; i < 1_000; i++) {
      gate.record("MADEUP" + i, false);
    }

    assertThat(gate.record("PRINTER1", false)).isTrue();
  }

  @Test
  void record_oneChattyPrinter_isCappedPerMinute_withoutHoldingBackAnother() {
    int recorded = 0;
    for (int i = 0; i < PrinterMessageGate.SIGHTINGS_PER_MINUTE + 40; i++) {
      recorded += gate.record("PRINTER1", false) ? 1 : 0;
    }

    assertThat(recorded).isEqualTo((int) PrinterMessageGate.SIGHTINGS_PER_MINUTE);
    assertThat(gate.record("PRINTER2", false)).isTrue();
  }

  @Test
  void record_aSignOff_isAlwaysRecorded_evenPastTheBudget() {
    for (int i = 0; i < PrinterMessageGate.SIGHTINGS_PER_MINUTE + 1; i++) {
      gate.record("PRINTER1", false);
    }

    assertThat(gate.record("PRINTER1", false)).isFalse();
    assertThat(gate.record("PRINTER1", true)).isTrue();
  }

  @Test
  void record_aSignOffFromAnUnknownId_isStillDropped() {
    assertThat(gate.record("STRANGER", true)).isFalse();
  }

  @Test
  void record_oneMinuteLater_theBudgetRefills() {
    for (int i = 0; i < PrinterMessageGate.SIGHTINGS_PER_MINUTE; i++) {
      gate.record("PRINTER1", false);
    }
    advance(Duration.ofMinutes(1));

    assertThat(gate.record("PRINTER1", false)).isTrue();
  }

  @Test
  void defaultConstructor_usesTheSystemClock() {
    PrinterMessageGate real = new PrinterMessageGate(PrinterSenders.claimedOnly(CLAIMED::contains));

    assertThat(real.admit()).isTrue();
    assertThat(real.record("PRINTER1", false)).isTrue();
  }
}
