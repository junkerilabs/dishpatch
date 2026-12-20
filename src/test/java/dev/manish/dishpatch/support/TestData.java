package dev.manish.dishpatch.support;

import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import net.datafaker.Faker;

/**
 * Made-up values for tests: emails, names, IP addresses and fake keys and tokens, drawn from
 * Datafaker so no test holds a literal that looks like a secret or someone's address. Every value
 * is new within a run, and the sequence comes from a fixed seed, so a failing run can be repeated.
 * Set {@code -Dtest.data.seed=<number>} to try another sequence.
 *
 * <p>Use this class rather than writing values by hand or making another Faker. Its methods are
 * synchronized because a Faker is not safe to share between threads.
 */
// skipcq: JAVA-W1088 A test-data helper, not a test class; the Test prefix names what it holds.
public final class TestData {

  /** The seed used unless {@code test.data.seed} names another. */
  public static final long DEFAULT_SEED = 20_261_220L;

  private static final Random RANDOM = new Random(Long.getLong("test.data.seed", DEFAULT_SEED));
  private static final Faker FAKER = new Faker(Locale.ENGLISH, RANDOM);
  private static final AtomicLong COUNTER = new AtomicLong();

  private TestData() {}

  /**
   * An email address on the reserved {@code example.com} domain, different from every other one
   * this class has given in the run.
   *
   * @return the address in lower case
   */
  public static synchronized String email() {
    String name = FAKER.name().firstName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    return "%s.%d@example.com".formatted(name, COUNTER.incrementAndGet());
  }

  /**
   * A person's full name.
   *
   * @return the name
   */
  public static synchronized String fullName() {
    return FAKER.name().fullName();
  }

  /**
   * A password long enough for the sign-up rules and too random to be on a common-password list.
   *
   * @return twenty letters and digits
   */
  public static synchronized String password() {
    return FAKER.regexify("[A-Za-z0-9]{20}");
  }

  /**
   * An IPv4 address, such as a client address in a request.
   *
   * @return the address in dotted form
   */
  public static synchronized String ipv4() {
    return FAKER.internet().ipV4Address();
  }

  /**
   * An IPv6 address.
   *
   * @return the address
   */
  public static synchronized String ipv6() {
    return FAKER.internet().ipV6Address();
  }

  /**
   * A random lower-case hexadecimal string, such as a token or a hash.
   *
   * @param length how many hex digits
   * @return the string
   */
  public static synchronized String hex(int length) {
    return FAKER.regexify("[0-9a-f]{%d}".formatted(length));
  }

  /**
   * A fake key or secret of letters and digits after a prefix, such as {@code sk_test_}, for checks
   * that a value of the right shape is stored, masked or refused.
   *
   * @param prefix what the value starts with, possibly empty
   * @param length how many characters follow the prefix
   * @return the value
   */
  public static synchronized String secret(String prefix, int length) {
    return prefix.concat(FAKER.regexify("[A-Za-z0-9]{%d}".formatted(length)));
  }
}
