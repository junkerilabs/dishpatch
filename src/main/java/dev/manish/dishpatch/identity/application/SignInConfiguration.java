package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.PaidDevices;
import dev.manish.dishpatch.identity.infrastructure.DeviceLimitRows;
import dev.manish.dishpatch.identity.infrastructure.DevicePairingCodeRows;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorPasswordStepRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRefreshTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.StaffApprovalRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffPinRepository;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.util.Map;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AccountStatusUserDetailsChecker;
import org.springframework.security.authentication.DefaultAuthenticationEventPublisher;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Wires sign-in to Spring Security's {@link DaoAuthenticationProvider}.
 *
 * <p>The provider's authentication manager is private to {@link SignInService}, not a bean, so it
 * does not become the application's default authentication manager. It publishes Spring Security's
 * authentication events, which {@link FailedSignIns} counts. The account checks (locked, disabled)
 * run after the password check rather than before, so a locked account takes as long to refuse as
 * any other and a wrong password still extends the lock.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
  SignInProperties.class,
  OperatorSignInProperties.class,
  DeviceProperties.class
})
public class SignInConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * Sign-up and sign-in.
   *
   * @param users the user table
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder checks and hashes passwords
   * @param accessTokens issues access tokens
   * @param refreshTokens starts, refreshes and ends sessions
   * @param events receives the authentication events
   * @param transactions runs password upgrades
   * @param verifications sends the verification link at sign-up
   * @param authenticators checks the staff's second step
   * @param passkeys checks a sign-in with a passkey
   * @return the service
   */
  @Bean
  SignInService signInService(
      UserRepository users,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      AccessTokenIssuer accessTokens,
      RefreshTokens refreshTokens,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      EmailVerifications verifications,
      StaffAuthenticators authenticators,
      Passkeys passkeys) {
    SignInAccounts accounts = new SignInAccounts(users, CLOCK, transactions);
    DaoAuthenticationProvider provider =
        new SecondFactorAuthenticationProvider(accounts, authenticators);
    provider.setPasswordEncoder(passwordEncoder);
    provider.setUserDetailsPasswordService(accounts);
    provider.setPreAuthenticationChecks(user -> {});
    provider.setPostAuthenticationChecks(new AccountStatusUserDetailsChecker());
    ProviderManager manager = new ProviderManager(provider);
    DefaultAuthenticationEventPublisher publisher = new DefaultAuthenticationEventPublisher(events);
    // A wrong code counts like a wrong password. A missing one publishes nothing: the person is
    // halfway through signing in, which neither counts nor clears the count.
    publisher.setAdditionalExceptionMappings(
        Map.of(
            SecondFactorAuthenticationProvider.CodeWrongException.class,
            AuthenticationFailureBadCredentialsEvent.class));
    manager.setAuthenticationEventPublisher(publisher);
    return new SignInService(
        users,
        accounts,
        passwordPolicy,
        passwordEncoder,
        manager,
        accessTokens,
        refreshTokens,
        verifications,
        authenticators,
        passkeys,
        transactions);
  }

  /**
   * Rechecks access tokens against their accounts (KAN-249).
   *
   * @param users the user table
   * @param operators the operator table
   * @param accessSessions operators' sessions inside a restaurant
   * @param devices paired devices
   * @return the recheck
   */
  @Bean
  TokenVersions tokenVersions(
      UserRepository users,
      OperatorRepository operators,
      OperatorAccessSessionRepository accessSessions,
      DeviceRepository devices) {
    return new TokenVersions(users, operators, accessSessions, devices, CLOCK);
  }

  /**
   * How many tills and kitchen screens a location may have (KAN-362).
   *
   * @param rows the limits and the paired devices
   * @param properties the limit of a location that has none of its own
   * @param events where audit events are published
   * @param branding the platform's name
   * @return the use cases
   */
  @Bean
  DeviceLimits deviceLimits(
      DeviceLimitRows rows,
      DeviceProperties properties,
      ApplicationEventPublisher events,
      Branding branding) {
    return new DeviceLimits(rows, properties, events, branding);
  }

  /**
   * Tills and kitchen screens that sign in as themselves (KAN-362).
   *
   * @param devices the device table
   * @param codes the codes that pair a device
   * @param limits how many devices a location may have
   * @param paid whether a location has the till or the kitchen screen
   * @param users reads who pairs a device
   * @param jdbc checks that a location exists
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  Devices devices(
      DeviceRepository devices,
      DevicePairingCodeRows codes,
      DeviceLimits limits,
      PaidDevices paid,
      UserRepository users,
      TenantJdbc jdbc,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events) {
    return new Devices(devices, codes, limits, paid, users, jdbc, accessTokens, events, CLOCK);
  }

  /**
   * Operators working inside a restaurant (KAN-349).
   *
   * @param sessions the session table
   * @param operators the operator table
   * @param signIns checks an operator's authenticator code
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param transactions runs each restaurant's writes
   * @return the use cases
   */
  @Bean
  OperatorAccess operatorAccess(
      OperatorAccessSessionRepository sessions,
      OperatorRepository operators,
      OperatorSignInService signIns,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new OperatorAccess(
        sessions, operators, signIns, accessTokens, events, transactions, CLOCK);
  }

  /**
   * PINs that staff enter on a paired till (KAN-363).
   *
   * @param pins the PIN table
   * @param approvals the approval table
   * @param devices the device table
   * @param users the user table
   * @param settings where each restaurant's PIN key is kept
   * @param managedLocations where each person works
   * @param cipher encrypts the PIN keys
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param transactions saves a PIN
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  StaffPins staffPins(
      StaffPinRepository pins,
      StaffApprovalRepository approvals,
      DeviceRepository devices,
      UserRepository users,
      StaffSignInSettingsRepository settings,
      ManagedLocations managedLocations,
      SecretCipher cipher,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new StaffPins(
        pins,
        approvals,
        devices,
        users,
        managedLocations,
        new PinHasher(settings, cipher),
        accessTokens,
        events,
        transactions,
        CLOCK);
  }

  /**
   * Counts wrong passwords and locks accounts.
   *
   * @param lockouts writes the counts and locks
   * @param properties the lockout settings
   * @param events records each lock in the audit log
   * @return the event listener
   */
  @Bean
  FailedSignIns failedSignIns(
      SignInLockouts lockouts, SignInProperties properties, ApplicationEventPublisher events) {
    return new FailedSignIns(lockouts, properties, CLOCK, events);
  }

  /**
   * Issues refresh tokens.
   *
   * @param tokens the refresh token table
   * @param events receives reports of reused tokens
   * @param properties how long a refresh token lasts and the reuse grace window
   * @return the sessions
   */
  @Bean
  RefreshTokens refreshTokens(
      RefreshTokenRepository tokens,
      ApplicationEventPublisher events,
      SignInProperties properties) {
    return new RefreshTokens(tokens, events, properties, CLOCK);
  }

  /**
   * Platform operators' sign-in (KAN-155). Its authentication manager is separate from the tenant
   * users' one and publishes no Spring Security events: the service audits each attempt itself, in
   * the platform log, and the tenant listeners never see an operator.
   *
   * @param operators the operator table
   * @param lockouts counts operators' wrong passwords
   * @param properties the operators' lockout limits
   * @param passwordEncoder checks and upgrades password hashes
   * @param accessTokens signs operator access tokens
   * @param sessions operator refresh tokens
   * @param authenticators operators' authenticator apps and recovery codes
   * @param steps password-step attempts
   * @param accessTokenProperties how long a password-step token lasts
   * @param events where audit events are published
   * @param transactions runs the writes after a sign-in
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  OperatorSignInService operatorSignInService(
      OperatorRepository operators,
      OperatorLockouts lockouts,
      OperatorSignInProperties properties,
      PasswordEncoder passwordEncoder,
      AccessTokenIssuer accessTokens,
      OperatorRefreshTokens sessions,
      OperatorAuthenticators authenticators,
      OperatorPasswordStepRepository steps,
      AccessTokenProperties accessTokenProperties,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    OperatorAccounts accounts = new OperatorAccounts(operators, CLOCK, transactions);
    DaoAuthenticationProvider provider = new DaoAuthenticationProvider(accounts);
    provider.setPasswordEncoder(passwordEncoder);
    provider.setUserDetailsPasswordService(accounts);
    // As for tenant users, the account checks run after the password check, so a locked or
    // disabled operator takes as long to refuse as an unknown email or a wrong password and timing
    // shows nothing about the account (KAN-240). A wrong password during a lock is not counted:
    // OperatorLockouts skips an operator who is still locked.
    provider.setPreAuthenticationChecks(user -> {});
    provider.setPostAuthenticationChecks(new AccountStatusUserDetailsChecker());
    return new OperatorSignInService(
        new ProviderManager(provider),
        accounts,
        operators,
        lockouts,
        properties,
        accessTokens,
        sessions,
        authenticators,
        steps,
        accessTokenProperties,
        events,
        transactions,
        CLOCK);
  }

  /**
   * Operator lifecycle controls and recovery-code regeneration (KAN-247, KAN-248).
   *
   * @param operators the operator table
   * @param authenticators operators' authenticator apps and recovery codes
   * @param sessions operator refresh tokens
   * @param steps operators' password-step attempts
   * @param lockouts counts wrong codes
   * @param properties the operators' lockout limits
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder checks and hashes passwords
   * @param events where audit events are published
   * @param transactions runs each action's writes
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  OperatorLifecycle operatorLifecycle(
      OperatorRepository operators,
      OperatorAuthenticators authenticators,
      OperatorRefreshTokens sessions,
      OperatorPasswordStepRepository steps,
      OperatorLockouts lockouts,
      OperatorSignInProperties properties,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new OperatorLifecycle(
        operators,
        authenticators,
        sessions,
        steps,
        lockouts,
        properties,
        passwordPolicy,
        passwordEncoder,
        events,
        transactions,
        CLOCK);
  }

  /**
   * Reads the platform's operators for the console (KAN-321).
   *
   * @param operators the operator table
   * @param enrolments says who has an authenticator
   * @param refreshTokens says who is signed in
   * @return the reader
   */
  @Bean
  OperatorDirectory operatorDirectory(
      OperatorRepository operators,
      OperatorTotpEnrolmentRepository enrolments,
      OperatorRefreshTokenRepository refreshTokens) {
    return new OperatorDirectory(operators, enrolments, refreshTokens, CLOCK);
  }

  /**
   * Operators' authenticator apps and recovery codes (KAN-199).
   *
   * @param enrolments the authenticator table
   * @param recoveryCodes the recovery code table
   * @param cipher encrypts the shared secrets
   * @param passwordEncoder hashes the recovery codes
   * @param branding the name an authenticator app shows above the code
   * @return the store
   */
  @Bean
  OperatorAuthenticators operatorAuthenticators(
      OperatorTotpEnrolmentRepository enrolments,
      OperatorRecoveryCodeRepository recoveryCodes,
      SecretCipher cipher,
      PasswordEncoder passwordEncoder,
      Branding branding) {
    return new OperatorAuthenticators(
        enrolments, recoveryCodes, cipher, passwordEncoder, CLOCK, branding);
  }

  /**
   * Platform operators' sessions.
   *
   * @param tokens the operator refresh token table
   * @param events where a reused token is reported
   * @param properties how long an operator session lasts
   * @param signIn the reuse grace window
   * @return the sessions
   */
  @Bean
  OperatorRefreshTokens operatorRefreshTokens(
      OperatorRefreshTokenRepository tokens,
      ApplicationEventPublisher events,
      OperatorSignInProperties properties,
      SignInProperties signIn) {
    return new OperatorRefreshTokens(tokens, events, properties, signIn, CLOCK);
  }
}
