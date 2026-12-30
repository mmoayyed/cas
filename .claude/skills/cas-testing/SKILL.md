---
name: cas-testing
description: "Run and write tests: testcas.sh categories, JUnit tags and module test tasks, fast compile checks, parallel-execution safety (shared registries, ports, negative assertions), test authentications, ticket-granting cookies in MockMvc. Use when running tests, writing or fixing a *Tests.java class, or chasing a flaky test."
---

# Running and writing CAS tests

## Running tests

- List supported test buckets:
  ```bash
  ./gradlew -q testCategories
  ```
- Run repository test categories through the project script, not `gradle test`:
  ```bash
  ./testcas.sh --category authentication
  ./testcas.sh --category tickets --with-coverage
  ./testcas.sh --category oidc --debug
  ```
- `./testcas.sh --category changed` reads tags only from changed or untracked `*/src/test/java/*Tests.java` files.
  It does not infer test categories from production-source changes; select the relevant categories explicitly for those.
- Run one module or one class directly when narrowing a change:
  ```bash
  ./gradlew :core:cas-server-core-authentication:testAuthenticationHandler --tests "*AcceptUsersAuthenticationHandlerTests"
  ```
- A `--tests '*FooTests'` filter does not match the `@Nested` classes of `FooTests` (`FooTests$BarTests`): a class
  whose tests all sit in nested classes (`CasMcpServerTests`) then runs nothing and the task still passes. Filter with
  `'*FooTests*'` and check the log lists the nested tests as PASSED.
- Compile production sources without assembling archives or compiling tests when you only need a fast validation pass:
  ```bash
  ./gradlew classes --parallel
  ./gradlew :support:cas-server-support-json-service-registry:classes
  ```
  Use `assemble` for artifacts and `testClasses` explicitly for test compilation. Ordinary `assemble` does not depend on
  `testJar`; non-minimal publishing and consumers of the `tests` configuration still build it on demand.
- Many `./testcas.sh` categories shell out to `ci/tests/**/run-*.sh` and require Docker on Linux; the script will refuse those categories when that prerequisite is missing.

## Parallel test execution and shared registries

- A stand-in repository or store that a test context registers is as safe for concurrent use as the real ones
  (`ConcurrentHashMap.newKeySet()`, not `LinkedHashSet`): CAS listeners write to them from other threads while the
  test reads, and a plain collection fails with `ConcurrentModificationException` (`DelegatingAuditEventRepositoryTests`).

- Initialize shared pac4j clients with `DelegatedIdentityProviders.initialize(client)`, never a bare `client.init()`: pac4j returns immediately, uninitialized, while another thread is initializing the same instance. The helper waits lock-free on `isInitializing()`.
- Most categories in `buildSrc/.../TestCategories.groovy` are declared parallel, and JUnit's default mode there is `concurrent` for classes *and* methods, so sibling `@Test` methods in one class run at the same time against the same Spring context. A test that clears a shared registry wholesale -- `servicesManager.getAllServicesOfType(...).forEach(servicesManager::delete)` in a setup step, say -- deletes what its siblings just saved, and the failure surfaces in whichever method lost the race rather than in the one that did the clearing.
- Tickets a test adds to the shared registry need ids of their own: a helper that mocks every refresh token as `ABCD` let a sibling method overwrite it with another client's token (`OAuth20RefreshTokenAuthenticatorTests`, `Invalid token: ABCD`). Build ids with `UUID.randomUUID()`, as `BaseOAuth20AuthenticatorTests.getRefreshToken` now does.
- The symptom to recognize: a test asserting on a service it saved itself gets the value that belongs to the "service was missing" code path. `OpenIdFederationAuthorizationCodeResponseTypeAuthorizationRequestValidatorTests` failed exactly that way, reporting `expected: <old-service> but was: <new-service>`, because another method's clear removed the saved service and the validator then resolved a fresh one.
- Never add `@Execution(ExecutionMode.SAME_THREAD)` to a test class; rework the test to isolate its own state instead.
- A `@Nested` class given a context of its own (a different `@TestPropertySource`) inherits the enclosing class's test annotations but not its `@Import`: repeat the `@Import` on the nested class, or its context lacks those beans. Spring also injects the enclosing instance with the nested context, so the failure names the outer class's field (`ThrottledSubmissionHandlerEndpointTests$ClearTests`).
- A cleanup or release that removes expired records is shared work: sibling tests of the same context run it too (the
  throttle tests' `verifyThrottle` releases), so a test must not assert how many records its own call removed. Assert
  that its records are gone or kept, and read a counter before storing the record it expects to be counted
  (`JdbcThrottledSubmissionHandlerInterceptorAdapterTests`). Tests against a database container give time windows room
  for a slow database: the throttle tests use a 10-second range on Postgres and MySQL.
- Throttle base tests log in from an address of their own (`newAddress()`): every login that names a username also
  reserves the shared `unconfirmed;<address>` key, which holds attempts in progress at the threshold times the address
  concurrency factor (five by default); a burst test (`verifyParallelAttemptsAreCountedUpFront`, four times the
  threshold on eight threads) fills it on its own, so sibling tests sharing its address got 429 at random (JDBC
  `LockWindowTests`, threshold 1).
- The Log4j logger context is shared by every test class of a JVM, and another class may be starting it: until then it
  runs on its default configuration, without the appenders of `log4j2-test.xml` (and their files). Tests that read an
  appender or its file wait for `LoggerContext.getContext(false).isStarted()` first (`CasAppenderTests`,
  `ExceptionOnlyFilterTests`).
- Spring contexts of other classes closing and starting reinitialize Log4j and replace its configuration, dropping an
  appender a test added to the old one; loggers are asynchronous too. A test that captures log events attaches its
  appender to the configuration in force for each attempt and retries with a fresh marker, waiting a few seconds per
  attempt (`OidcDefaultWebFingerDiscoveryServiceTests.verifyResourceIsLoggedOnOneLine`).
- Files and directories are shared state too. A fixed path in `@TestPropertySource` (`/tmp/idp-metadata55`) used by two test classes lets one context read a file the other is still writing; keep such paths unique (`EduPersonTargetedIdAttributeReleasePolicyTests` and `PseudonymousAccessAttributeReleasePolicyTests` collided). A test that reads a store's file directly must own that file: sibling methods write it concurrently and a truncating write can be read half done. Move it to its own `@Nested` class, and make the location string differ (`StoredTenants-${random.uuid}.json`), since identical property text, `${random.uuid}` included, is the same cached context and so the same file (`DefaultTenantsManagerTests`).
- Isolate by identifier, not by emptying the registry: give each test a UUID-bearing client id and assert only on that id. `@Execution(ExecutionMode.SAME_THREAD)` fixes the within-class case but not another class sharing the context, so prefer removing the global mutation.
- In the OIDC test context, `getOidcRegisteredService("client")` collides across classes: the `OidcResponseMode*JwtBuilderTests` register `client` with an empty `jwks`, so a request object verified with the keys of whichever `client` the index returns failed (`DefaultOidcRequestParameterResolverTests.verifySignedJwtWithClientId`). Use `UUID.randomUUID().toString()` as the client id. Tests that need a TLS server use `MockWebServer(true)` (self-signed, expired `localhost.keystore`), not public sites such as badssl.com, whose resets fail the test (`CasSSLContextTests`). To trust that server, add the `cas` certificate of `localhost.keystore` to the truststore the test loads (`FileTrustStoreSslSocketFactoryTests`); a trusted leaf certificate is accepted as is, though it has expired. A test that needs log output in its failure message attaches an in-memory log4j appender to the logger (`HttpUtilsTests.verifyBadSSLLogging`, `WebApplicationServiceFactoryTests`): CI prints only the assertion of a failed test, never its output.
- The same holds for the ticket registry: `ticketRegistry.deleteAll()` in a `@BeforeEach` removes tickets a concurrent
  method just created. `CasSessionStorePac4jAdapterTests.verifySerializableValues` failed that way, a value it had set a
  moment earlier coming back as `Optional.empty()`; each test already had its own session ticket, so the clear was dropped.
  MFA device repositories too: `MongoDbGoogleAuthenticatorTokenCredentialRepositoryTests` emptied its collection before
  each method, so devices other methods had just saved were gone by `get(username, id)`; every test uses a UUID username.
- Write registry predicates as `expected.equals(service.getClientId())` rather than the reverse: once the registry is no longer cleared, entries from other tests flow through the same stream.
- The mirror image of that symptom is a test asserting a *negative* that only holds while the registry
  happens to contain no match for its service id. `servicesManager.findServiceBy(<random id>)` returning
  null is a property of the shared registry, not of the test's own fixture, and it stops holding the
  moment a sibling saves a catch-all definition. `SamlIdPServicesManagerRegisteredServiceLocatorTests`
  saves several (`.+`, `callbackUrl + ".*"`) into the registry shared by every `@Tag("SAML2")` class and
  calls `servicesManager.deleteAll()` in its `@BeforeEach`, so it is both halves of this hazard at once.
  `SamlIdPDelegatedClientAuthenticationRequestCustomizerTests.verifyAuthorization` failed on it,
  reporting `expected: <false> but was: <true>` only in a full run.
- Two facts make that failure mode sharper than it looks. `SamlRegisteredService.getEvaluationPriority()`
  returns `0` while `RegisteredService`'s default is `Ordered.LOWEST_PRECEDENCE`, and priority is the
  *first* key in `BaseRegisteredService`'s comparator, so one leftover catch-all `SamlRegisteredService`
  outranks every non-SAML definition for every lookup in that context no matter what evaluation order
  the other test sets. And `BaseRegisteredServiceAccessStrategy` initialises a non-null
  `DefaultRegisteredServiceDelegatedAuthenticationPolicy` whose `permitUndefined` defaults to `true`
  with empty `allowedProviders`, so `isProviderAllowed` answers true for *any* service that resolves.
  Together: "some service matched" is the same as "delegated authentication is permitted", and no
  evaluation order a test can set will win the race.
- So a negative assertion that depends on a registry lookup cannot be made deterministic by registering
  a better-ranked service of its own. Isolate the lookup instead -- construct the component under test
  with a stubbed `ServicesManager` for exactly the assertions that reach it, and leave the wired bean
  for the assertions that do not. That is what the customizer test now does, and it gained the
  policy-permits branch as a second assertion in the process.
- A clear can sit in an abstract base class, out of sight of the class that fails. `BaseThemeTests` emptied
  the services registry in a `@BeforeEach`, which ran before every method of every subclass, and two subclasses
  in different files (`RegisteredServiceThemeResolverTests.ExampleThemeTests`,
  `ChainingThemeResolverTests.ThemeDefinitionTests`) share one context. The symptom is the resolver's fallback
  (`expected: <some-theme> but was: <example>`, the default theme) instead of the value on the test's own
  service. A test that empties the registry to prove a result is remembered (`verifyThemeIsResolvedOncePerRequest`)
  proves the same thing by deleting only its own service.
- Ports are shared state too, and the trap has a specific shape. `MockWebServer.getRandomPort()`
  now draws from **21000-24999**, a band nothing else in the repository binds, and a Checkstyle rule
  (`reservedMockWebServerPorts`) keeps it that way. It used to draw from 4000-9999, which overlapped
  about 150 ports the tests and CI containers already use -- 5432, 6379, 8080, 8443, 9042 and 9092
  among them -- as well as the `${random.int[3000,9000]}` convention test property sources use for
  their own servers. A test that hardcodes a port inside the mock range and depends on nothing
  listening there is racing every mock server in its category: `HttpUtilsTests.verifyExec` and
  `verifyBearerToken` did exactly that on 8080 and 8081, asserting that an unreachable proxy yields
  an error response, and a sibling test's mock server landing on 8080 turned "connection refused"
  into `200 OK` and inverted the assertion. The symptom is one of two identical tests failing, which
  is the giveaway that it is timing rather than logic. Moving the band fixed that class of failure
  wholesale; hardcoded 8080/8081 elsewhere in the tree is mostly harmless string-building and
  serialization anyway, and only tests that actually open a connection were ever exposed.

- `ClientInfoHolder` is an `InheritableThreadLocal`, and many tests set a `ClientInfo` (`MockRequestContext.setClientInfo()`,
  `ClientInfo.from(request)` on a `/tenants/...` path) without clearing it, so a worker thread can carry another test's tenant.
  A test whose outcome depends on the request tenant (SSO participation, authentication handler selection, the `tenant`
  authentication attribute) sets or clears `ClientInfoHolder` itself, as `DefaultSingleSignOnParticipationStrategyTests`
  does in a `@BeforeEach`.
- Tests of a Redis-backed module share one Redis across Spring contexts and runs: anything a context encrypts with
  random crypto keys and another context reads (the SAML IdP global metadata document, for one) needs fixed keys in
  the shared base test class, and tests that create search indexes drop them.

- A request pinned with `resolvedAddresses` refuses any proxy the default `ProxySelector` returns, and sandboxes set
  `https.proxyHost` through `JAVA_TOOL_OPTIONS`; a test of pinned requests to a host other than `localhost` replaces
  the selector with `mockStatic(ProxySelector.class)`, building `ProxySelector.of(null)` before opening the static mock
  (inside it, `ProxySelector.of` is mocked too). `MockWebServer` counts a connection whose TLS handshake failed as a
  request, so assert on the response, not on `getRequestCount()` (`HttpUtilsTests.verifyPinnedAddressOverTls`).

- Time-based throttles and caches (once-a-minute refetches, key cache expiry, secret refreshes) get a `@Setter Clock
  clock = Clock.systemUTC()` field that tests move forward (`DefaultOAuth20TrustedIssuers`, `CasMcpSharedCounters`); never
  `Thread.sleep`.
- `MockWebServer`'s `requestLineConsumer` runs on the worker thread before each response, so it can set the status and
  body per path (a 404 for one well-known location, a document for another; `DefaultOAuth20TrustedIssuersTests`). To make
  `MockWebServer(true)` trusted through the CAS HTTP client, register a `SimpleHttpClientFactoryBean`-built client as
  `noRedirectHttpClient` in a `StaticApplicationContext` (`OidcJsonWebKeyStoreUtilsTests`).

## Test authentications and principal attributes

- `CoreAuthenticationTestUtils.getAuthentication(name, attributes)` puts the attributes on the authentication; its principal
  keeps the default test attributes (`cn=TEST`, `givenName=test`, ...). Anything that merges the two with the principal last
  (JWT claims of token authentication, released attributes) sees the principal's values, and a service from
  `RegisteredServiceTestUtils.getRegisteredService` requires `uid=uid`, `givenName=CASUser` and the `memberOf` values on the
  principal. Pass them with `getAuthentication(getPrincipal(name, attributes))`.
- A test whose outcome depends on its own registered service's properties (secrets, policies) must register a URL nobody
  else uses (`"https://token.example.org/" + UUID.randomUUID()`), not `RegisteredServiceTestUtils.CONST_TEST_URL`: other
  services in the shared context match that URL too, and which one `findServiceBy` returns depends on test order.

## Ticket-granting cookies in MockMvc tests

- A TGC is pinned to the client address and user agent read from `ClientInfoHolder` and the request when it is built.
  MockMvc's filters clear `ClientInfoHolder` after every request, so a cookie built afterwards in the test thread carries no
  address, fails validation silently (`retrieveCookieValue` returns `null`) and the request behaves as if no one signed in.
  Call `ClientInfoHolder.setClientInfo(ClientInfo.from(request))` right before `addCookie`, and send the same `User-Agent`
  with the MockMvc request. A test that expects SSO but sees the login page has usually hit this; do not "fix" it by
  asserting the login redirect.

## Mocks, test servers and compilation

- A context that applies Spring Boot's `DataMongoAutoConfiguration` builds `mappingMongoConverter` from the
  `MongoDatabaseFactory` bean, which must answer `getExceptionTranslator()`: a Mockito mock answers `null` and the context
  fails (`ExceptionTranslator must not be null`). Use a real factory or javers' `UnavailableMongoDatabaseFactory`.
- `MockWebServer` answers one connection at a time on a single thread; a socket error on one connection (a client that
  refused the TLS handshake often leaves the server a broken pipe) must not end it, or the port keeps listening unanswered
  and later requests fail with "Read timed out" after 5 s (`HttpUtilsTests.verifyBadSSLLogging`). Only closing the
  server socket stops it. `DefaultCasSSLContextTests` reached badssl.com, whose resets failed it; it uses `MockWebServer(true)`.

- Test classes of a `configuration: "tests"` dependency do not bring that module's own test dependencies. A module
  whose tests extend `AbstractCasEndpointTests` (reports tests) also needs
  `testImplementation project(path: ":core:cas-server-core-audit-api", configuration: "tests")`, or every context
  fails with `NoClassDefFoundError: MockAuditTrailManager`. A test that calls a webflow helper reading the servlet
  request builds its context with `MockRequestContext.create(applicationContext)`, never `new MockRequestContext()`.

- The Code Analysis check `ci/checks/CheckDuplicateTestConfiguration.java` reads the first `@SpringBootTest(classes =
  {...})`, the first `@ImportAutoConfiguration({...})` and the first `@Import({...})` of each `*Tests.java` file as one
  list and fails on any class named twice, even when they belong to an outer test and a nested one. When a nested test
  needs the outer test's auto-configurations, declare them once on a nested `@SpringBootConfiguration` application and
  start both tests from it (`@SpringBootTest(classes = Outer.Application.class)`), as
  `CasHazelcastThrottlingConfigurationTests` does.

- `DependenciesEndpoint` reports the number of distinct vulnerable dependencies, not the number of findings; two OSV
  findings for one dependency still give `vulnerabilitiesCount=1`. OSV `querybatch` pages each query on its own
  (`next_page_token` per result, `page_token` per query in the follow-up, only for those queries); mock responses must
  follow that shape. Its MockMvc tests use a static `HttpUtils` mock, which is thread-local and works because MockMvc
  runs the request on the test thread, so OSV responses and failures need no external network.
- Change-stream watcher tests can use a cursor backed by a blocking queue for `tryNext`, avoiding a busy loop and
  allowing `stop()` to interrupt the worker. Always stop the watcher before verifying cursor cleanup. Debounce tests
  set a real quiet period and assert with `await().during(...)` that only one reload happens.
- Client-attestation rejection tests should re-sign modified claims with the trusted fixture key and then accept the
  valid attestation with the same unconsumed proof, proving the rejection was not caused by replay or invalid setup.
- Mockito: never call another mock inside `thenReturn(...)` (`thenReturn(accessToken.getAuthentication())` with a mocked
  token is an UnfinishedStubbingException); read the values into locals first.
- MariaDB runs on host port 3307 (`ci/tests/mariadb/run-mariadb-server.sh` maps `3307:3306`), MySQL on 3306, so `testJDBC`
  can run both. Every MariaDB test class uses `jdbc:mariadb://localhost:3307` with `@EnabledIfListeningOnPort(port = 3307)`,
  as do the `mfa-gauth-login-encrypted`, `mfa-webauthn-register-logout-login` and `mfa-yubikey-storage` scenarios (their
  `dockerExec` calls run inside the container and are unaffected). A MariaDB test pointed at 3306 reaches MySQL and fails
  with `caching_sha2_password ... sslMode=trust`.
- `MockWebServer.requestLineConsumer` exposes the request line, for asserting the HTTP method a client sends.
- Log4j hands a thread that asks for the logging context while another thread is still starting it (`tryLock` in
  `LoggerContext.start`) the context as it was, still on the default configuration, instead of making it wait. Tests
  that read appenders from their module's `log4j2-test.xml` and run concurrently must wait for the configuration
  first, as `SQSAppenderTests` does in a `@BeforeAll` (`await().until(() -> context.getConfiguration().getAppender(...)
  != null)`); an appender that does network work in `start()` widens the window. A test that reads appenders off a
  logger waits for `context::isStarted` instead (`CasAppenderTests`): the configuration is assigned before the loggers
  are updated, and the context is marked started only after both. A VM run must put the module's own
  `build/resources/test` first on the class path, or another module's `log4j2-test.xml` wins.
- `cas-server-core-logging-api` ships `log4j2.component.properties` with `AsyncLoggerContextSelector`, so in any module
  that has it on the test class path a test appender receives events on another thread. Assert on captured messages
  only after awaiting the expected one; a `noneMatch` checked right after the call proves nothing. Events arrive in
  order, so log the event that must not appear first, then await the one that must, then assert on both
  (`StatelessTicketManagementTests.verifyTicketsLongerThanMaximumLengthAreReported`).
- `MockWebServer` stops serving for good after a `SocketException` in its worker (`running = false`), while its port
  keeps accepting connections: later requests then hang until the client times out and retries (four 5 s attempts
  through `HttpUtils`). A response the client is entitled to abandon, such as a `304` the server still sends a body with,
  can raise that exception on macOS but not on Linux. Answer `304` with an empty body (`responseBody("")` from the
  `headersConsumer`) and make it the last request a test sends to that server.
- `MockRequestContext.create(...)` throws `Exception`; a test method that calls it must declare `throws Throwable`.
- The Gradle build runs Error Prone with warnings as errors on main and test sources (e.g. `CanonicalDuration`: `Duration.ofMinutes(-1)`, not `ofSeconds(-60)`); compile-check tests with Error Prone too, not only main. NullAway reports the same pre-existing errors on `HazelcastTicketRegistry` before and after a change, so compare against the old sources rather than expecting zero.
- `Set.of(...)`/`Map.of(...)` iterate in an order that changes from one JVM run to the next. When the code under test
  keeps that order (MFA providers of a service are collected into a `LinkedHashSet`, and the ranked selector picks the last
  of equally ranked ones), give the test a `LinkedHashSet`/`LinkedHashMap`, or it passes and fails at random.
