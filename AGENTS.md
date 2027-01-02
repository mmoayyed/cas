# AGENTS.md

Guidance for AI coding agents working in the Apereo CAS source tree.

> This repository is for CAS contributors. If the task is deployment/configuration, prefer the WAR overlay approach instead of editing this repo.

## Skills: read the one that matches the work

Subsystem review discipline, scenario know-how and procedures live in skills under `.claude/skills/<name>/SKILL.md`.
Claude Code loads them on demand; other agents should open the file listed below before working in that area. The
rules in a skill are as binding as the ones in this file; some skills keep detail in `references/*.md` next to their
`SKILL.md` and say when to read each. Before reporting any change as done, follow `cas-handoff`.
When you learn something new, record it in the skill that owns the area, or here when no skill fits.

Subagents in `.claude/agents/`. Each returns one JSON object (see its "Output format" section) that includes the
obstacles it met and what it could not check; a hook (`.claude/hooks/read-only-bash.py`) limits their shell to
read-only commands, plus the build for `cas-verifier`:

- `cas-reviewer`: one independent review round of the hand-off.
- `cas-security-reviewer`: traces attacker-controlled input through security-sensitive changes.
- `cas-spec-checker`: checks protocol claims against the latest published specification text.
- `cas-scenario-scout`: finds the puppeteer scenarios a change affects.
- `cas-verifier`: compiles, runs Checkstyle, the `ci/checks` codebase checks and the targeted tests, lists the
  scenarios CI would select, and reports only failures (writes build outputs, never sources).
- `cas-failure-triage`: explains failed builds, tests and CI jobs (logs, reports, a run or a pull request) and proposes
  the fixes.
- `cas-backport-scout`: decides whether a fix goes to the maintained lines and what the port takes.
- `cas-pr-triage`: flags apereo/cas pull requests that no person seems to have verified and drafts the response.

`.claude/settings.json` adds guard rails for Claude Code sessions: hooks in `.claude/hooks/` refuse `git status`/`diff`
without `--no-optional-locks`, any `git push`, and a `git commit` that is signed, amends, skips hooks, sets another
author or carries attribution trailers (commits are local, unsigned and only on the maintainer's request, see
`cas-handoff`), run Checkstyle on each edited Java file (Java 21+; the jar is fetched once into `build/tools/`), flag in
Java lines an edit adds the CAS rules Checkstyle does not cover (`synchronized`, caught `RuntimeException`/`Error`,
`Objects.hash` of one value, `equalsIgnoreCase` and `StringUtils` comparisons, `Thread.sleep` in tests, field-assigning
constructors, a test class without `@Tag`, and more), and stop a session from ending on a stale `.git/index.lock`. Its
permissions pre-approve the build and read-only git commands; `git commit` and other git commands ask first. The
subagents' shell is limited as described above. Hooks run with `python3`.

| Skill | Read when the work touches |
|---|---|
| [`cas-actuators`](.claude/skills/cas-actuators/SKILL.md) | Actuator endpoints, management security |
| [`cas-attribute-consent`](.claude/skills/cas-attribute-consent/SKILL.md) | `support/cas-server-support-consent*` |
| [`cas-authn-throttling`](.claude/skills/cas-authn-throttling/SKILL.md) | `support/cas-server-support-throttle*`, throttle stores, failed-login counting, locks |
| [`cas-backport`](.claude/skills/cas-backport/SKILL.md) | Run by the maintainer as `/cas-backport`: backport verdicts and cherry-pick commands |
| [`cas-build-ci`](.claude/skills/cas-build-ci/SKILL.md) | Gradle build logic, `.github/workflows` (incl. PR triage), `ci/` scripts |
| [`cas-dependencies`](.claude/skills/cas-dependencies/SKILL.md) | `gradle/dependencies.gradle`, `gradle/libs.versions.toml`, bundles, war contents and size |
| [`cas-docs-site`](.claude/skills/cas-docs-site/SKILL.md) | `docs/**`, release notes, `ci/docs/**` |
| [`cas-google-authenticator`](.claude/skills/cas-google-authenticator/SKILL.md) | `support/cas-server-support-gauth*` |
| [`cas-groovy-scripting`](.claude/skills/cas-groovy-scripting/SKILL.md) | `core/cas-server-core-scripting`, Groovy scripts |
| [`cas-guidance-pass`](.claude/skills/cas-guidance-pass/SKILL.md) | Run by the maintainer as `/cas-guidance-pass`: re-examine and regroup AGENTS.md and the skills |
| [`cas-handoff`](.claude/skills/cas-handoff/SKILL.md) | Finishing any task that changed files |
| [`cas-heimdall-authzen`](.claude/skills/cas-heimdall-authzen/SKILL.md) | `support/cas-server-support-heimdall*` |
| [`cas-import-pr`](.claude/skills/cas-import-pr/SKILL.md) | Bringing a contributor PR onto a local branch |
| [`cas-interrupt-notifications`](.claude/skills/cas-interrupt-notifications/SKILL.md) | `support/cas-server-support-interrupt*` |
| [`cas-java-style`](.claude/skills/cas-java-style/SKILL.md) | Writing or reviewing any Java: Lombok constructions, Checkstyle rules |
| [`cas-jwt`](.claude/skills/cas-jwt/SKILL.md) | Issuing, reading, signing or encrypting JWTs in any module |
| [`cas-ldap`](.claude/skills/cas-ldap/SKILL.md) | LDAP modules |
| [`cas-mcp-server`](.claude/skills/cas-mcp-server/SKILL.md) | `support/cas-server-support-mcp` |
| [`cas-multitenancy`](.claude/skills/cas-multitenancy/SKILL.md) | Tenants: tickets, services, `ClientInfo`, tenant definitions, tenant-scoped records |
| [`cas-oauth-oidc-authentication`](.claude/skills/cas-oauth-oidc-authentication/SKILL.md) | OAuth/OIDC/UMA client authentication, access-token-protected endpoints, `OAuth20UserProfile`, login callback |
| [`cas-oauth-oidc`](.claude/skills/cas-oauth-oidc/SKILL.md) | `support/cas-server-support-oauth*`, `support/cas-server-support-oidc*` |
| [`cas-oauth-token-exchange`](.claude/skills/cas-oauth-token-exchange/SKILL.md) | OAuth token exchange (RFC 8693), native SSO |
| [`cas-oid4vc`](.claude/skills/cas-oid4vc/SKILL.md) | `support/cas-server-support-oidc-vc*`, wallets, SD-JWT/mdoc |
| [`cas-oidc-federation`](.claude/skills/cas-oidc-federation/SKILL.md) | `support/cas-server-support-oidc-federation`, OpenID Federation |
| [`cas-palantir-applications`](.claude/skills/cas-palantir-applications/SKILL.md) | Palantir applications table, service wizard, JSON editor (`palantir-services*.js`) |
| [`cas-palantir`](.claude/skills/cas-palantir/SKILL.md) | Palantir admin dashboard (`palantir/**` templates, `palantir-*.js`, Home overview, metrics) |
| [`cas-passwordless-webauthn`](.claude/skills/cas-passwordless-webauthn/SKILL.md) | `support/cas-server-support-passwordless*`, `support/cas-server-support-webauthn*` |
| [`cas-protocol`](.claude/skills/cas-protocol/SKILL.md) | Service/proxy validation, SAML 1.1 |
| [`cas-puppeteer-runner`](.claude/skills/cas-puppeteer-runner/SKILL.md) | `ci/tests/puppeteer/run.sh`, init scripts, scenario CI jobs, `ci/tests/**/run-*.sh` test servers |
| [`cas-puppeteer-scenarios`](.claude/skills/cas-puppeteer-scenarios/SKILL.md) | `ci/tests/puppeteer/scenarios/**`, scenario cross-checks |
| [`cas-release-notes`](.claude/skills/cas-release-notes/SKILL.md) | Run by the maintainer as `/cas-release-notes`: tidy the active RC page, screenshots, start a new line |
| [`cas-saml`](.claude/skills/cas-saml/SKILL.md) | `support/cas-server-support-saml*` metadata, SAML2 IdP session store |
| [`cas-sandbox-verification`](.claude/skills/cas-sandbox-verification/SKILL.md) | Gradle, JDK 25 or Maven Central unavailable; the device VM test runner |
| [`cas-security-advisory`](.claude/skills/cas-security-advisory/SKILL.md) | Run by the maintainer as `/cas-security-advisory`: the initial vulnerability post in apereo.github.io, then its public details |
| [`cas-service-registries`](.claude/skills/cas-service-registries/SKILL.md) | `ServicesManager`, service loading at startup and refresh, `support/cas-server-support-*-service-registry*` |
| [`cas-session-stores`](.claude/skills/cas-session-stores/SKILL.md) | `CasSessionStore`, browser storage, the `BROWSER_STORAGE` cookie fallback |
| [`cas-startup-performance`](.claude/skills/cas-startup-performance/SKILL.md) | Startup time, eager beans, classpath scanning |
| [`cas-storage-backends`](.claude/skills/cas-storage-backends/SKILL.md) | MongoDB, Redis, JPA/Hibernate, DynamoDB modules |
| [`cas-testing`](.claude/skills/cas-testing/SKILL.md) | Running tests, writing tests, flaky tests |
| [`cas-ticket-registries`](.claude/skills/cas-ticket-registries/SKILL.md) | `support/cas-server-support-*-ticket-registry`, ticket compactors |
| [`cas-ui`](.claude/skills/cas-ui/SKILL.md) | Templates, `static/**`, themes, theme builder |
| [`cas-web-security`](.claude/skills/cas-web-security/SKILL.md) | `CasWebSecurityConfigurer`, CSRF, authentication entry points |
| [`cas-worktree`](.claude/skills/cas-worktree/SKILL.md) | Starting a task: its own worktree, reached from Cowork too; `/cas-worktree <task>` |

## Big picture

- CAS is a very large Gradle monorepo. `settings.gradle` shows the main layering: `api/` defines contracts and config models, `core/` implements platform behavior, `support/` adds protocols/backends/features, and `webapp/` assembles runnable apps.
- The servlet app starts in `webapp/cas-server-webapp-init/src/main/java/org/apereo/cas/web/CasWebApplication.java`; startup is extensible through `ApplicationUtils.getApplicationEntrypointInitializers()`.
- Feature wiring is annotation-driven. Example: `core/cas-server-core-authentication/.../CasCoreAuthenticationAutoConfiguration.java` imports authentication sub-configurations behind `@ConditionalOnFeatureEnabled`.
- Support modules usually follow a family split such as `*-core`, storage variants (`*-jdbc`, `*-mongo`, `*-redis`), protocol/webflow modules, and a thin webapp assembly. OIDC, SAML, tickets, services, and MFA all follow this pattern in `settings.gradle`.
- `api/cas-server-core-api-configuration-model/.../CasConfigurationProperties.java` is the root of the `cas.*` config tree. Property classes are not passive POJOs: `ConfigurationMetadataGenerator` fails if a config model class is missing `@RequiresModule`.

## Conventions you should match

- Java 25 is required (`gradle.properties`); many sources use `import module java.base;`, Lombok `val`, and package-level `@NullMarked` via `package-info.java`.
- `import module java.base` makes `Signature` ambiguous (`java.security.Signature` vs `java.lang.classfile.Signature`); write `java.security.Signature`. Mapping to a `@SuperBuilder` result (`IntStream.mapToObj(i -> X.builder()...build())`) infers a capture type; give the stream a type witness (`.<X>mapToObj(...)`).
- `assertThrows(cond ? A.class : B.class, ...)` does not compile: the conditional infers two conflicting `T`s, and the lambda is then reported as throwing an unreported `Throwable`. Use an `if`/`else` with one `assertThrows` per branch.
- Lombok `val` cannot infer generic poly expressions: `val x = Objects.requireNonNullElse(list, List.of())` (or `...ElseGet(list, List::of)`) becomes `Object`. Assign the plain call to `val` and null-check separately, or declare the type.
- Spring config classes generally use `@AutoConfiguration` or `@Configuration(proxyBeanMethods = false)`, `@EnableConfigurationProperties(CasConfigurationProperties.class)`, `@ConditionalOnFeatureEnabled`, and bean methods with `@RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)` plus `@ConditionalOnMissingBean`. See `support/cas-server-support-token-core/.../TokenCoreConfiguration.java`.
- Configuration classes belong to an auto-configuration: prefer a static inner
  `@Configuration(value = "...", proxyBeanMethods = false)` class nested in the module's main auto-configuration. A
  configuration class kept outside it must follow the structure the sibling modules of that family already use; do not
  introduce a new standalone `@Configuration` plus `@Import` where the family has none.
- Multifactor trigger event resolvers are `@Bean` methods tagged `@MultifactorAuthenticationWebflowEventResolver`; the
  initial authentication event resolver collects them with `getBeansWithAnnotation` (as MFA bypass evaluators are), skips
  `BeanSupplier` proxies and sorts them with `AnnotationAwareOrderComparator`. Never inject the initial resolver into a
  resolver bean to `addDelegate` it (that creates a cycle), and do not tag the per-provider final-transaction resolvers.
- Configuration model classes usually live under `api/.../configuration/model/**`, use Lombok accessors, and carry `@RequiresModule(name = "...")`; example: `LdapAuthorizationProperties`.
- Tests are organized by JUnit tags, not by the plain Gradle `test` task. The shared `buildSrc` test conventions disable `test` and register tasks like `testAuthentication` and `testTickets` for the tags discovered by `TestCategoryTagsValueSource` in `*Tests.java`. Both root category selectors and module-qualified category tasks execute tests; the plain `test` task never does.
- Related test scenarios are often grouped with `@Nested`; example: `support/cas-server-support-token-core/.../JwtBuilderTests.java`.
- Electrofence (risk-based authentication) takes the weighted average of the enabled calculators' scores (each
  calculator's `getWeight()`, 1 by default, 0 = reported but not counted), so one calculator alone rarely crosses the
  threshold; a calculator whose finding must decide on its own (impossible travel) marks its `AuthenticationRiskScore` as
  decisive and the evaluator then returns the highest risk. Every evaluated score carries each calculator's name, score,
  weight and verdict (`getCalculators()`), recorded on the risky-login `CasEvent` (`riskScore`, `riskThreshold`,
  `riskCalculators` JSON) for Palantir and MCP; a new calculator must override `getName()` and `getWeight()`. Event
  locations may lack accuracy and timestamp (IP-derived ones do), so do not use `GeoLocationRequest.isValid()` to find
  located events.
- Unalias Linux/macOS commands before you run them, especially `tree`, `find`, `grep`, `cat`, etc.
- From a sandbox that cannot delete files, run read-only git commands with `GIT_OPTIONAL_LOCKS=0` (for example `GIT_OPTIONAL_LOCKS=0 git status`); otherwise git can leave a stale `.git/index.lock` that blocks the user's git.
- Parse untrusted or configured numbers with Guava's `Longs.tryParse`/`Ints.tryParse` (null when the value is not a plain
  integer that fits), never `NumberUtils.isCreatable`/`isParsable`/`isDigits` followed by `Long.parseLong`/`Integer.parseInt`:
  those checks accept `1.5`, `1e3`, `0x1F` or overflowing values and the parse then throws. `tryParse` rejects null, so
  guard nullable inputs first.
- Consider using StringUtils.EMPTY instead of "" for empty strings, and StringUtils.isNotBlank() instead of != null && !isEmpty() for string checks.
- Compare and trim case-insensitively through commons-lang `Strings.CI` (and `Strings.CS` for case-sensitive):
  `Strings.CI.equals`, `Strings.CI.startsWith`, `Strings.CI.removeStart`, never `String.equalsIgnoreCase` or the
  `StringUtils.*IgnoreCase` methods.
- Name unused lambda parameters and caught exceptions `_`; prefer method references and `Function.identity()`,
  `Predicate.not(...)`, `BinaryOperator.maxBy(...)` over the equivalent lambdas; use `computeIfAbsent` rather than
  `putIfAbsent` with an eagerly built value; use Lombok `@RequiredArgsConstructor` instead of hand-written constructors (and Lombok
  for every other generated construction, see the `cas-java-style` skill);
  close executors with try-with-resources. Passed together to `Collectors.toMap`, `Function.identity()` and
  `BinaryOperator.maxBy(Comparator.naturalOrder())` cannot be inferred: write `Function.<String>identity()` and
  `BinaryOperator.<String>maxBy(...)`.
- Never cache an expensive object in a `ThreadLocal`: each request runs on a new virtual thread, so nothing is ever
  reused. Share a thread-safe object, or build one per call.
- `FunctionUtils.doIf`, `doIfNotNull` and `doIfNull` with two suppliers are not an `if`: when the first one throws, they log
  a warning and run the second. Use them only where that fallback is wanted, never where the second is weaker (a no-op
  cipher, memory storage, a plain id); write an `if` or a conditional expression otherwise.
- Never call another system, or read `ClientInfoHolder` or `AuthenticationHolder`, in a parallel stream: it runs on the JVM's
  common pool, whose threads the whole application shares and which see neither holder (access rules then refuse).
  Use `.gather(Gatherers.mapConcurrent(limit, ...))`: its virtual threads inherit both. Other thread-locals, such as
  Spring's `RequestContextHolder`, reach neither; pass the request along.
- Keep overloaded methods (same name, any parameters or visibility) next to each other, with no other method between
  them; Checkstyle's `OverloadMethodsDeclarationOrder` fails the build otherwise. Check this when adding a method whose
  name already exists in the class or interface, including private helpers.
- Group `&&` inside `||` with parentheses (`(a && b) || (c && d)`); Error Prone's `OperatorPrecedence` warns otherwise and
  `-Werror` fails `compileJava`. Run Error Prone over every module you changed, new code included, before handing off.
- Never `catch (RuntimeException e)` or `catch (Error e)`; Checkstyle's `IllegalCatch` fails the build. Catch the specific
  exception, or `Exception` when any failure of the call must be handled the same way.
- Do not add unnecessary javadoc. Add javadoc only where a public contract or a non-obvious reason genuinely needs it; record rationale for a change in PLANS.md instead.
- Explanation belongs in the javadoc of the method it explains, with its parameters. Do not write inline block comments inside method bodies.
- Turning attribute text into numbers: `NumberUtils.createNumber` decodes a leading zero as octal. Only convert when the
  `createBigDecimal(text).toPlainString()` round trip returns the same text; no hand-written regular expressions for this.
- A Lombok `val` holding `Optional.or(...)` over pac4j's `Optional<Object>` request attribute is inferred as `Optional<Object>`; declare such locals with an explicit type.
- NullAway (JSpecify mode) does not carry a `containsKey` check over to `get`. Once a package is `@NullMarked`, a map
  whose values are `@Nullable` (Spring Boot's `AuditEvent.getData()`) fails `compileJava` on `map.get(key).toString()`.
  Read the value once and handle null, e.g. `Objects.toString(map.get(key), null)`; null-marking a package surfaces these
  in code nobody touched, so compile the module after adding a `package-info.java`. The mark counts for the
  whole package in every module that has the `package-info` on its compile classpath, including classes of that package that
  come from unmarked modules, so compile the dependent modules too.

## Security-sensitive change discipline

- Verify a security report against the complete execution path before changing code. Identify the attacker-controlled input, the trust decision, and the exact point where validation or isolation is bypassed.
- Keep security fixes at the narrowest shared enforcement point. Preserve unrelated protocol behavior and avoid adding parallel validation, crypto, or metadata abstractions.
- Treat caller-supplied protocol values as untrusted even if CAS later signs the containing message. Internal signing proves CAS produced the final message; it does not authenticate the caller's original value.
- A presented signature must be cryptographically and algorithmically validated whenever it is used as proof, independently of whether metadata requires requests to be signed. Apply the same resolved security parameters to every binding before raw cryptographic validation.
- For unsolicited SAML flows, accept ACS destinations only from the applicable registered-service metadata. For solicited flows, a request-supplied ACS outside metadata requires an actually authenticated request signature. An ACS location the metadata lists only under another binding than the response's (HTTP-Redirect-only SP metadata) is still the SP's own: `SamlIdPUtils` uses it with the response binding and a WARN; never widen that to locations the metadata does not list.
- Build credentials from matching certificate/private-key material belonging to the message recipient. Never combine a peer's public key with CAS's private key.
- `SubjectConfirmationData.Address` identifies the presenter, not the ACS server. Use trusted proxy-aware client information or omit it; never perform a synchronous DNS lookup of the ACS host while building assertions.
- Scope caches that contain service-specific metadata, keys, validation filters, or trust policy to the registered-service boundary. Address entries by their complete key; do not scan unrelated cached values for a matching entity.
- When replacing a library that verifies tokens, check what it does when nothing is configured: pac4j's `JwtAuthenticator` with no signature configuration skipped verification and accepted unsigned tokens, which let any `sub` log in through JWT authentication. Token validation in CAS refuses everything when the service defines no signing secret (`TokenAuthenticationSecurity`); keep it that way.
- Never copy the claims of a JWT the client signs itself (a DPoP proof above all) onto an authenticated profile or principal: grant validators trust the profile's `client_id` and attributes, so such a claim stands in for whatever the client wants it to be. Keep only what CAS verified, such as the key thumbprint.
- Audit resource resolvers record a service by its id (`DigestUtils.abbreviate(service.getId(), ...)`), never the `Service` object: its attributes hold the headers, cookies and parameters of the request (client credentials, `code_verifier`), and serializing it puts them in the audit trail in clear text. For the same reason `AbstractWebApplicationService` leaves its attributes out of `toString()`, so logging a service does not log the request; keep them out, and log attribute names rather than the attribute map.
- A credential that carries a secret or bearer value (QR and JWT login tokens, one-time codes, WebAuthn session tokens,
  the Duo Security code, one-time passwords, the Inwebo OTP, the password of `UsernamePasswordCredential` and its
  subclasses, the OAuth client secret among them, the SPNEGO tokens) keeps it in a field of its own, excluded from
  `toString()` and never written out as JSON (`@JsonProperty(access = WRITE_ONLY)` or `@JsonIgnore`), and forgets it in
  `Credential.clearSecrets()`, which `DefaultTicketGrantingTicketFactory` calls for the credentials of the
  authentication it builds the ticket from: the ticket keeps the credentials themselves, and registries that store
  tickets with Java serialization ignore JSON annotations. Do not clear earlier (the authentication manager is too
  early: the passwordless flow authenticates the same credential twice), and never make such a field `transient`; the
  Java-serialized flow state needs it until the handler runs. The flow's credentials are usually the very objects the
  ticket keeps, so before it builds the ticket `CreateTicketGrantingTicketAction` replaces every credential in the
  request, flash, flow and conversation scopes whose type overrides `clearSecrets()` (the login form's, a credential a
  multifactor action put in the request) with a serialization clone, one per object, keeping the original when it cannot
  be copied: actions that run after the ticket in the same flow (principal provisioning, the password change offered
  right after signing in) read those copies whole, while a credential kept anywhere else (inside the authentication
  result builder, in another flow session) loses its secret with the ticket. Anything that needs the password once the
  ticket exists captures it while the user authenticates (ClearPass's `CacheCredentialsMetaDataPopulator` keeps it as
  the `credential` authentication attribute), and work handed to another thread reads it on the calling thread first
  (the asynchronous REST password synchronization), since the ticket is built milliseconds later. Clearing must not
  change a comparison that matters: `DefaultSingleSignOnBuildingStrategy` compares the ticket's credentials with those
  of a new attempt, so `UsernamePasswordCredential` leaves the password out of `equals` and `hashCode` (a cleared
  credential still equals a new attempt of the same user) and `SpnegoCredential` compares its principal only. One-time
  token credentials keep comparing their token on purpose: a new code is a new attempt (a step-up must issue a new
  ticket, not merely update the old one), and before the handler runs their id is `unknown` for every code. Tickets
  other than the ticket-granting ticket that hold a sign-in in progress may still carry the secret (the Duo Security
  universal prompt with `session-storage-type=TICKET_REGISTRY` stores the flow state in a transient ticket). The
  credential id is a non-secret identifier (device id, first-factor principal, `Credential.UNKNOWN_ID`, blank without a
  value) until the handler sets it to the principal id, and handlers read the secret through its accessor (`getToken()`,
  `TokenCredential.tokenOf`). The id feeds the authentication log, the audit principal, throttling and the credential
  metadata. Audit resources record credentials by `toString()` only (`CredentialsAsFirstParameterResourceResolver`, JSON
  format too), because properties such as the pac4j credentials and profile of `ClientCredential`, which the ticket JSON
  still needs, hold identity-provider tokens. Log a principal or account id, never the code, token, scratch code,
  security answer or signed JWT itself.
- A password change acts only on the account that just authenticated or that the reset link (or the single sign-on
  session) verified. The conversation keeps the credential of a failed sign-in (`ClearWebflowCredentialAction`, key
  `Credential.class.getName()`) for the must-change-password and unlock views only: `CreateTicketGrantingTicketAction`
  removes it, the password change after signing in (`doChangePassword`, the warnings view) names the account from the
  flow's authentication and is only offered when a password was typed in this flow
  (`PasswordManagementWebflowUtils.getPasswordSignInCredential`: the flow-scope `credential` carries a password and
  names an account whose password credential is part of the authentication; `doChangePassword` must read true, as at the
  start state). An authentication that merely contains a cleared password credential proves nothing: a single sign-on
  session or a multifactor step-up reuses the stored one, and X.509, SPNEGO or delegated sign-ins have none, so offering
  the change there would set a password with no proof of the current one, the reset flow never takes it, and
  `PasswordChangeAction` passes the flow credential's password as the current one only when the credential names that
  account. The flow marks a change as following a sign-in (`pswdChangePostLogin`) only when that sign-in asked for one
  or showed its warnings, forgets the mark and `doChangePassword` on entering failure handling or the login form, and
  `InitPasswordChangeAction` treats a change as following a sign-in only while the conversation holds no failed
  credential, so a later sign-in of the same flow never acts on the authentication an earlier one left in the flow. A
  stale failed credential let anyone who signed in to their own account with `doChangePassword` change the password of
  the account that had failed (JSON and JDBC password management never check the current password). A single sign-on
  session that impersonates another account (surrogate authentication:
  `AuthenticationManager.AUTHENTICATION_IMPERSONATION_ATTRIBUTE`, or a principal whose `getOwner()` is another account)
  never resets or changes a password or the security questions that guard its reset (`VerifyPasswordResetRequestAction`,
  `AccountProfilePasswordChangeRequestAction`, `AccountProfileUpdateSecurityQuestionsAction`): its principal is the
  impersonated account, whose password the impersonator never proved; `PasswordManagementWebflowUtils.isImpersonation`
  is the check, since password management cannot depend on the surrogate modules.
- Multitenancy: tickets, SSO, webflow resumes and tenant-scoped records are isolated per tenant, and per-tenant resources are
  built once per tenant definition; read the `cas-multitenancy` skill before touching tickets, services, `ClientInfo`,
  tenant definitions or repositories that store tenant-scoped records.
- A default-typed `ObjectMapper` (`defaultTypingEnabled(true)`) writes a JDK immutable list (`List.of`, `Stream.toList()`,
  `List.copyOf`) as a plain array with no type id, which the same mapper then cannot read back as a `List`; copy into an
  `ArrayList` before writing a root list to a file such as `tenants.json`.
- A string cipher executor (`BaseStringCipherExecutor`) refuses a value whose signature cannot be verified by returning
  null from `decode` rather than throwing. Callers that turn the decoded value into an identity must reject a null or
  blank result themselves; `SimplePrincipal` accepts a null id, so a handler that relied on the exception
  (`RemoteCookieAuthenticationHandler`) authenticated any cookie. `JwtBuilder.unpack` likewise returns null for a JWT
  whose signature cannot be verified. Refuse the null explicitly with the exception the caller already uses for a bad
  input (`Optional.ofNullable(...).orElseThrow(...)`) instead of letting it fail later through a dereference.
- A security component that cannot be built from its configuration (a custom password encoder class, a script that
  cannot run in a native image) must fail rather than fall back to a weaker default. `PasswordEncoderUtils` used to
  return a no-op encoder, so stored hashes matched as literal passwords and JDBC password management stored new
  passwords in plain text; a blank type or `NONE` is the only way to turn password encoding off. The cipher executors
  likewise used the location of an unreadable key file as the key itself: a value that names a location
  (`AbstractCipherExecutor.isKeyLocation`) yields the key stored there or an exception. Work handed to an executor
  during construction must be joined (`CompletableFuture.allOf(...).join()`), since `execute` loses its exceptions, and
  a new cipher bean is built with a plain condition, not inside `FunctionUtils.doIf(...)`, which turns any failure into its
  fallback, `CipherExecutor.noOp()` (three beans in `OidcConfiguration` still do). The web application initializes beans
  lazily, so such a failure can appear at the first use of the key rather than at startup.

## Test, concurrency, and hand-off expectations

- Work on each task in its own git worktree (`cas-worktree` skill), unless the maintainer says to use the main
  checkout; parallel sessions in one checkout mix their changes and block each other's git commands.
- Reuse the nearest existing test class whenever practical. A security regression should fail on the vulnerable implementation and exercise the actual trust boundary, not merely assert an implementation detail.
- Test web endpoints through `MockMvc` or the existing web-test infrastructure. Never instantiate controller classes directly in tests.
- Prefer real protocol artifacts for crypto tests: sign/encrypt with matching test credentials, serialize and unmarshal when validating embedded XML, and include negative cases for tampering, blocked algorithms, or mismatched destinations.
- Keep tests deterministic and independent of external DNS or network availability. Use loopback addresses, local mock servers, classpath resources, and uniquely named temporary files; clean up local resources in `finally` or try-with-resources blocks.
- Changes and tests must tolerate Gradle parallel mode. Avoid shared mutable static state, fixed temporary filenames, cross-test cache assumptions, and mutation of shared application state when a local fixture will work.
- In-memory registries whose stored objects other threads may read or serialize at the same time (the JSON-backed ones
  write the whole map after every change) must replace a stored object with a changed copy, never mutate it in place:
  `PermissiveYubiKeyAccountRegistry` removed a device from the stored account's list and failed a concurrent JSON write
  with `ConcurrentModificationException`.
- File-backed repositories that write a snapshot after each change and refresh from the file on reads must run the change,
  the write and the refreshing read under one `CasReentrantLock`: two snapshots written out of order lose a change, and
  the next refresh drops it from memory too (`JsonResourceQRAuthenticationDeviceRepository`).
- Tests that set a tenant or other state on the thread's `ClientInfo` restore the previous `ClientInfo` in `finally`;
  `CasTestExtension` sets a tenant-less one once per class, and later tests on the same thread rely on it.
- Never add the Java `synchronized` keyword. When mutual exclusion is genuinely required, use `CasReentrantLock` and its execution helpers consistently with nearby CAS code.
- Before implementation work, write the steps at the top of `PLANS.md` (git-ignored) and check each one off as it is
  completed.
- When code cannot be compiled locally, check overridden and called signatures for checked exceptions (for example `ByteArrayResource.getInputStream()` declares `IOException`) and reuse helpers' existing filtering instead of repeating it.
- Honor explicit verification boundaries. If the user asks not to run tests, do not invoke tests or Gradle tasks; perform static review such as `git diff --check` and clearly report what was not run.
- Every change gets a brief, user-facing entry in the release notes of the release candidate in development once the
  implementation is complete (`cas-handoff`); a security fix goes to the appropriate security or protocol section.
- For all changes, cross check with puppeteer scenarios and make sure they continue to pass and are adjusted correctly.
- Test sources compile with Error Prone and `-Werror`, so a warning such as `JdkObsolete` fails `compileTestJava`. When a test needs the flagged type on purpose (an unmodifiable `LinkedList` to get the non-`RandomAccess` wrapper), put `@SuppressWarnings("JdkObsolete")` on that test method. `DirectInvocationOnMock` fails a test that calls a stubbed
  method on a mock outside `when(...)`/`verify(...)`: keep the object the stub returns in a local and assert on that.
- `WebUtils.getCredential(context, SomeCredential.class)` throws `ClassCastException` when the flow holds another
  credential type; an action that runs on every login (an entry action of `createTicketGrantingTicket`, say) tests
  `WebUtils.getCredential(context) instanceof SomeCredential` instead, or it breaks X.509, delegated and MFA logins.
- `WebApplicationServiceFactory` validates HTTP service URLs (a host, no user information, no backslash), so never hand a registered service's regex `serviceId` such as `https://oauth\.example\.org.*` to `RegisteredServiceTestUtils.getService`; use a concrete URL that the pattern matches.
- A fixed cipher key in a test must have the size the cipher expects: stringable encryption keys default to 512 bits (86 base64url characters) for `A256CBC-HS512`, and a shorter key fails with `DecryptionException`.
- `DefaultServiceMatchingStrategy` compares service URLs verbatim up to the query and decodes only the query, so `+` and `%20` in parameters still match while an encoded `#` or `/` before the query never does.

## Pull requests written by agents

- When you open a pull request against `apereo/cas`, or write or fill in its description, keep the template's checklist
  and put this block in the description, with the agent filled in:

  ```markdown
  # AI Disclosure

  - AI-Generated: yes
  - Agent: <tool and model, e.g. Claude Code with Claude Opus>
  - Human-Verified: no
  ```

- Never tick the "I am a human reviewer, not an AI agent: I built and tested this change locally and reviewed every
  line of it" box and never write `Human-Verified: yes`, even when the build and tests pass: those lines are the
  person's statement that they built, tested and read the change, and only that person edits them. Unverified pull
  requests may be closed automatically without review, so an agent's pull request is only worth opening once a person
  will build, test and read it.
- The `PR Triage` workflow labels pull requests that look unverified; its signals and the accounts it skips are in
  the `cas-build-ci` skill.
- This applies to pull request descriptions only; hand-off commit messages for the maintainer (`cas-handoff`) need no
  disclosure.

## Practical boundaries

- Put new behavior in the narrowest module that already owns that concern; do not skip from `webapp/` straight into backend-specific code when an `api/` or `core/` seam already exists.
- When adding configuration, update the config model class first; otherwise metadata/docs generation will not understand the new property.
- When a registered service model changes in a way a deployer would configure, make it configurable in Palantir as well
  (wizard and JSON editor, `cas-palantir-applications` skill).
- For service-aware logic, look for `ServicesManager.findServiceBy(...)`; for ticket-aware logic, look for `ticketRegistry.getTicket(...)`. Those seams are used repeatedly across `core/` and `support/` and are usually the right integration points.
- SCIM group members are identified by `value` (the user id, RFC 7643); `$ref` is the user's URI. When merging a group update, match members on `value`, keep the stored member as the server returned it and add each new `value` once: member sub-attributes are immutable, so a PUT that rewrites them (dropping `display` or `$ref`) can be refused with `mutability` (RFC 7644).
- Authentication throttling (the throttle, its stores and records, locks): read the `cas-authn-throttling` skill.
- The client address is the request's remote address unless a deployment names a header for it; never default to a
  header such as `X-Forwarded-For`, which any client can send. New code takes the address from `ClientInfo` rather than
  reading headers again, so throttling, IP restrictions and audits agree. Match a client address against a configured
  pattern only with `RegexUtils.matchesIpAddress` (IP address, CIDR range, or a regex that must match the whole
  address), never with `find()`, which lets `127.+` match `10.127.0.1`.
- Treat authentication, tickets, webflow, logout, MFA, and crypto as security-sensitive areas. Match existing CAS utilities and flows instead of introducing parallel mechanisms.
- Keep diffs surgical: this codebase already has strong patterns, so the fastest path is usually “copy the nearest module family pattern and adapt it” rather than inventing a new abstraction.
