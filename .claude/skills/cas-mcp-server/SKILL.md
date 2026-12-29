---
name: cas-mcp-server
description: "Review and extend the CAS MCP server (support/cas-server-support-mcp): @McpTool beans, security and auditing, optional tool groups, typed results and output schemas, secret redaction, resources and completion, tests and the mcp-server-* scenarios. Use when adding or changing MCP tools, resources or prompts."
---

# CAS MCP server module

## MCP server module (`support/cas-server-support-mcp`)

- Tools are plain beans whose methods carry `@McpTool` plus `@PreAuthorize("hasRole('MCP_ADMIN')")`;
  `CasMcpToolsTests.verifyToolsAreSecuredByProxies` asserts every such bean is an AOP proxy. Read tools need `MCP_ADMIN`.
- Tools that change CAS (`AI.mcp-write`, off by default) live in separate `*AdministrationTools` beans so the toggle can drop
  them: core ones in `CasAdministrationTools` (sessions with SLO through `SingleLogoutRequestExecutor`, throttle release via
  `ThrottledSubmissionsStore.removeIf`, `setServiceEnabled` on `DefaultRegisteredServiceAccessStrategy` including chained
  ones, `setLogLevel` through Spring Boot's `LoggingSystem`), optional ones as extra `@Bean` methods in the group's nested
  configuration, or a nested configuration of their own (`CasMcpOAuthAdministrationConfiguration`). Each bean method carries
  `@ConditionalOnFeatureEnabled(module = "mcp-write", enabledByDefault = false)`, each tool `hasRole('MCP_OPERATOR')`,
  `readOnlyHint = false` and `destructiveHint = true` unless harmless. They accept session references and record ids from
  the read tools, never raw TGT or token ids. Tests: `CasMcpToolsTests` turns `mcp-write` on (bean level, `MCP_OPERATOR`
  mock user, Mockito `verify` on the mocked MFA repositories), `CasMcpServerTests.WriteToolsTests` (MockMvc, `mcpoperator`,
  tokens), and `ProtocolTests` asserts they are not listed by default. Checkstyle rejects `public LoggerXxx` and a parameter
  named `logger` (non-static logger rule).
- A tool over an optional feature follows the consent pattern: `compileOnly` (and `testImplementation`) on that module, a
  nested `@Configuration` with `@ConditionalOnClass` and feature module `mcp-<group>`, an `ObjectProvider` for the backing
  bean and a `reason` in the result when it is absent; test activation in `CasMcpAutoConfigurationTests`.
- Never return secrets: device fingerprints, trusted-device record keys, client secrets, key material, setting values.
  Tests assert the secret string is absent from the result.
- A turned-off events repository is a `BeanSupplier` proxy, not null: check `BeanSupplier.isProxy`.
- Every `@McpTool`/`@McpResource`/`@McpPrompt` call is audited by one infrastructure advisor (`CasMcpAuditInterceptor`, ordered before
  method security so denials are recorded) that hands a `CasMcpOperation` (an `AuditableEntity`, principal = the MCP
  user) to the `@Audit`-annotated `CasMcpAuditor`. New tools are covered automatically; never add `@Audit` to tool
  methods (the default audit principal resolver would take the first argument, the person being looked up).
- Tools summarize; they never return serialized CAS objects (tickets, services' secrets) or attribute values outside
  findPerson/previewAttributeRelease/previewSamlResponse/previewOidcClaims. Ticket-granting ticket ids are bearer tokens: return
  `CasMcpSessionReferences.of(id)` and accept references back through `CasMcpSessionReferences.resolve` (with the
  username). Service JSON from findService/matchService goes through `CasMcpRedaction.redact` (secret and credential names,
  every value of a `*headers` map, URL user info and secret query parameters); audit and confirmation arguments go through
  `CasMcpRedaction.redactArgument` (credential-named arguments redacted, `ticketId` recorded as a session reference).
- Never scan the ticket registry (`getTickets(predicate)`) for a person's tickets: use `query` by type and principal
  (`CasOAuthTools.findTokens`, shared by the find and revoke token tools), which Redis answers from its per-user index;
  re-apply exact matching afterwards, since some registries (the default one, Redis, Hazelcast) match the principal ignoring case.
- Spring AI's WebMVC Streamable HTTP transport keeps a standalone `GET` stream open without a status or headers until its
  first event, which never comes in CAS; clients that wait for the headers (Antigravity) hang at initialization.
  `CasMcpEventStreamFilter`, added after `AuthorizationFilter` by `casMcpEndpointConfigurer`, answers authenticated `GET`
  with `405` and `Allow: POST, DELETE` (`ProtocolTests.verifyEventStreamIsNotOffered`). Do not rely on server-initiated
  messages (list-changed notifications, sampling, elicitation) outside a request's own response stream.
- The same transport answers refused messages (no session id, unknown session, wrong `Accept`) with
  `ServerResponse.body(McpError)`; the default Jackson converter would write the whole exception, stack trace included.
  `CasMcpErrorHttpMessageConverter`, added ahead of the defaults by the `casMcpWebMvcConfigurer` bean
  (`configureMessageConverters(ServerBuilder)` with `addCustomConverter`), writes a JSON-RPC error response with a `null`
  id instead (`ProtocolTests.verifyTransportErrorsAreJsonRpcResponses`). Test contexts lack Boot's
  `HttpMessageConvertersAutoConfiguration`, so register converters through `WebMvcConfigurer`, not
  `ServerHttpMessageConvertersCustomizer`.
- MCP capabilities are set in `webapp/cas-server-webapp-resources/src/main/resources/application.properties`
  (`spring.ai.mcp.server.capabilities.*`) and mirrored in `BaseCasMcpTests`; a `@McpResource` or `@McpPrompt` bean is
  silently not advertised while its capability is false. Resources (`org.apereo.cas.mcp.resources`) return JSON built
  with a plain `JsonMapper`: CAS's `JacksonObjectMapperFactory` mappers use `NON_DEFAULT` inclusion and drop `false`/`0`.
- `DefaultAuthenticationRiskEvaluator` is `@Transactional` on `transactionManagerEvents`; test contexts that use a real
  evaluator need that bean (`PseudoPlatformTransactionManager`, as `CasCoreEventsAutoConfiguration` registers it).
- Tools that evaluate a person at an application build their subject with `CasMcpEvaluationContextFactory.build`
  (service, matching registered service, resolved principal, `authentication()`); request-aware components get
  `currentHttpExchange()`, the live request with parameters, headers, cookies and query string hidden. Interrupt
  inquirers take no webflow request context; the REST inquirer reads `Accept-Language` from the request attributes of
  the thread, which during a tool call are the live MCP request. Do not resolve services or principals by hand in a tool. Tools that need client details
  (IP address, user agent, location) take them as parameters and wrap them in `CasMcpClient`: `ClientInfoHolder`
  describes the MCP operator. `currentHttpExchange(client)` exposes them as remote address, `User-Agent` and the
  `geolocation` parameter; `withClientInfo(client, ...)` swaps `ClientInfoHolder` only around components that read it
  (MFA triggers). Do not swap it around audited calls such as the risk evaluator, or the audit trail records the
  supplied address instead of the operator's.
- Groups added in the 2026-11 round (feature module -> bean): `mcp-oauth-tokens` (casOAuthTools), `mcp-history`
  (casServiceHistoryTools, Javers `objectVersionRepository`), `mcp-pm`, `mcp-x509`, `mcp-token` (JWT tickets via
  `tokenTicketJwtBuilder`; token authentication through a nested class so the module stays optional), `mcp-oidc-federation`,
  `mcp-oidc-vc`, `mcp-groups`. Core diagnostics (expiration, webflow, validation preview, geolocation) and core write tools
  (saveServiceDefinition, sendTestNotification) live in nested `CasMcpDiagnosticsConfiguration` and
  `CasMcpCoreAdministrationConfiguration` to keep the outer configuration's class fan-out under the checkstyle limit.
- Optional collaborators of a core tool are MCP interfaces with optional implementations: `CasMcpSaml1ResponseRenderer`
  (SAML1 preview, `CasMcpSaml1Configuration`) and `CasMcpGroupMembershipSource` (Grouper, SCIM, Syncope in `mcp.groups`, each
  returning empty when its system is not configured). CAS ticket expiration overrides of a service (TGT, ST, PT, PGT) are read
  from the service, since only the OAuth builders implement `buildTicketExpirationPolicyFor`.
- Caller-supplied regular expressions are never evaluated without a time limit: Java regex ignores interrupts and the
  deadline interceptor only covers open-world tools. Use `RegexUtils.matchesWithin` (a deadline-checking `CharSequence`)
  for caller patterns or inputs, and `CasServiceManagementTools.isSlowPattern` (`RegexUtils.isCatastrophicRegex` probes,
  200 ms a try) before saving or accepting a service id pattern; `saveServiceDefinition` refuses, `validateServiceDefinition`
  reports and `lintServices` flags (`SLOW_SERVICE_ID`). The probes miss patterns whose literal prefix they cannot read
  (`^x{0}https://...`), so URL checks stay time-limited too. The login path's matching strategies are deliberately not
  time-limited (Misagh, 2026-12-29). Java 25 memoizes failed repetitions, so `(a+)+` is not slow any more: test with
  `(.*a){12}` or several `.*` in a row, and expect `StackOverflowError` (handled as "too costly") from repeated
  alternations such as `(a|aa)+` on long inputs.
- `saveServiceDefinition` restores values carrying `<redacted>`, whole or in part (a URL), from the saved service at the same
  JSON path when they still equal what findService showed (the redacted saved tree), and refuses when none is saved or the
  value was edited around the redaction; `rotateClientSecret` is the only tool that returns a secret, once.
- Locals whose declared type is generic may not be declared `final Type<...> name;` (regex rule); use a helper returning a record.
- A new tool also goes into `CAS_TOOLS` (`CasMcpServerTests`, `mcp-server-tools/script.js` when core), the role-denial
  lists, `FeatureDisabledTests`, and the tables and feature-toggle list in `Admin-MCP-Server.md`. A new optional group also
  goes into `CasDeploymentTools.MCP_TOOL_GROUPS` (feature module to bean name), which `describeDeployment` reports.
- Tools return typed records with `@McpTool(generateOutputSchema = true)` (only findService/matchService return free-form
  JSON strings): tools/list then carries an `outputSchema` and calls return `structuredContent`, which the MCP SDK validates
  against the schema and copies into the text content. Mark optional components `@Nullable` (jspecify) and annotate the
  record `@JsonInclude(NON_NULL)`: non-null components are `required` in the schema and a `null` fails validation. Never
  return `null` from a typed tool; return the record with a `reason`. Keep JSON names stable (puppeteer reads them), use
  `String` for dates, `Object` for nested CAS objects whose shape should not become schema, `@JsonProperty` for Java
  keywords such as `default`, and Lombok `@Builder` for records with many optional components. Bean-level tests use the
  record accessors.
- A tool that combines others (explainLogin) calls the other tool beans and converts their records to maps with a plain
  `JsonMapper`. `CasMcpAuditInterceptor` binds a `ScopedValue` for the outermost call, so nested tool calls are not audited.
- Puppeteer builds CAS with `-DskipNestedConfigMetadataGen=true`, so the settings catalog at runtime holds only third-party
  (Spring) settings and no `cas.*` ones. Scenarios exercise settings tools with a Spring setting such as
  `spring.ai.mcp.server.name`; `cas.*` settings and the `module` filter are covered by unit tests (`McpSettingsMetadata.json`).
- MCP completion (`@McpComplete`) only completes resource-template and prompt arguments, never tool parameters. Completion
  methods carry `@PreAuthorize` like tools and are not audited; `spring.ai.mcp.server.capabilities.completion` must be true.
- Tools that change CAS (`@PreAuthorize` naming `MCP_OPERATOR`) take a trailing `@Nullable McpSyncServerExchange exchange`
  parameter, which Spring AI injects and leaves out of the input schema. `CasMcpConfirmationInterceptor` (advisor ordered
  at `PRE_AUTHORIZE + 2`, so unauthorized and rate-limited calls are never confirmed) asks for confirmation through elicitation on the
  request's own response stream and throws `CasMcpOperationNotConfirmedException` (audited `NOT_CONFIRMED`) unless the
  person accepts with `confirm: true`; without the client capability (or a `null` exchange in bean-level tests) the call
  proceeds with a warning. New write tools must add that parameter, or they run unconfirmed. The audit interceptor drops the
  exchange from recorded arguments. `spring.ai.mcp.server.request-timeout` bounds the wait.
- Set `readOnlyHint` and `openWorldHint` explicitly on every tool (`openWorldHint` defaults to true). Read-only tools with
  `openWorldHint = true` run under `CasMcpDeadlineInterceptor` (advisor at `PRE_AUTHORIZE + 3`) on a virtual thread bounded
  by `cas.mcp.tool-timeout`; it carries the security context, request attributes, `ClientInfo`, locale and the audited call
  (`CasMcpAuditInterceptor.carryAuditedCall`: scoped values never reach executor threads) over, and a tool
  called from another tool under a deadline runs inline. Descriptions of tools that return strings people or applications
  control (usernames, user agents, client names, messages) end with `CasMcpToolDescriptions.UNTRUSTED_DATA`.
- List change notifications stay off (`spring.ai.mcp.server.{tool,resource,prompt}-change-notification=false`): `GET`
  answers 405, so they could never be delivered. `BaseCasMcpTests.initialize` asserts no `listChanged` is advertised.
- The MCP SDK's `McpSchema.ElicitFormRequest` cannot be written by Jackson 3 (its `mode` is both the type id and a
  property); send `CasMcpConfirmationInterceptor.ConfirmationRequest` instead. Long write tools take a trailing
  `McpSchema.CallToolRequest` (Spring AI injects it; it carries the client's progress token) and report through
  `CasMcpProgress.of(exchange, request).report(...)`. Both context arguments are left out of audit records and confirmation
  messages (`CasMcpConfirmationInterceptor.isMcpContext`).
- The MCP endpoint's HTTP Basic authentication shares CAS's one security filter chain; `CasMcpBasicAuthenticationPostProcessor`
  keeps it to the MCP endpoint, or it would refuse OAuth token requests that authenticate clients with HTTP Basic.
- Prompts live in `CasMcpPrompts` (`@McpPrompt`, `@McpArg`, `McpSchema.GetPromptResult`, `@PreAuthorize` MCP_ADMIN,
  audited by prompt name; completions are not audited); the prompt capability is on in the webapp and in `BaseCasMcpTests`. Prompt argument completion is
  `@McpComplete(prompt = NAME)` on a method taking `McpSchema.CompleteRequest.CompleteArgument` (name and value; several
  `String` parameters all receive the same value); a prompt with several completable arguments switches on
  `argument.name()`. Usernames are not completed: the only source would be a scan of sessions or attribute repositories.
- A write tool that combines others (`revokeAccountAccess`) calls the other tool beans through `ObjectProvider`s and lists
  the parts whose bean is absent as skipped. `CasMcpConfirmationInterceptor` binds a `ScopedValue` while a confirmed (or
  unconfirmable) operator call runs, so the tools it calls are not confirmed again and do not log the unconfirmed warning;
  pass them a `null` exchange. Put what the confirmation must show, such as whether MFA devices are removed, in a required
  parameter: the confirmation message lists the arguments.
- Tools and resources that read OAuth properties of any registered service without OAuth on the classpath
  (`lintServices`, prompt completion of client ids) use `PropertyAccessorFactory.forBeanPropertyAccess(service)` with
  `isReadableProperty`, never `instanceof OAuthRegisteredService` in a core bean.
- `previewSamlResponse` builds the real response like the `samlPostProfileResponse` actuator: a copy of the service
  (`BeanUtils.copyProperties`) with encryption off, `SamlRegisteredServiceMetadataAdaptor.get`, an `AuthnRequest` with only
  an issuer, a `MessageContext` whose `ScratchContext` sets `encodeSamlResponse` to false, the released username and
  attributes as `AuthenticatedAssertionContext`, and the `samlProfileSamlResponseBuilder` bean; the builder types live in
  `saml-idp-web` (compileOnly, nested configuration with `@ConditionalOnClass(SamlProfileObjectBuilder.class)`). Bean-level
  tests mock the builder (`McpFederationTestConfiguration` builds an unsigned OpenSAML response from the assertion) and set
  `RequestContextHolder` request attributes, since the tool takes the live request and response.
- Static resources (`cas://oidc/discovery`, `cas://oidc/jwks`, `cas://saml/idp-metadata`) are no-argument `@McpResource`
  methods in the optional group's configuration; they read what CAS publishes and never generate it (the IdP metadata
  locator, not the generator; JWKS as `PUBLIC_ONLY`). Discovery is written with a plain `JsonMapper` with `NON_NULL`
  inclusion so `false` values stay.
- MCP unit tests carry `@Tag("MCP")` (`./testcas.sh --category mcp`, or `testMCP`); the runtime hints test stays `Native`.
  `testcas.sh` starts the SCIM Docker server (port 9666) for the category; the SCIM group source test runs against it
  (`@EnabledIfListeningOnPort(port = 9666)`, skipped without it), seeding its own user and group.
- Claude's shells have no JDK 25 or Maven Central; `build/mcp-run.sh` compiles, runs checkstyle, the `MCP` tests
  and the MCP puppeteer scenarios on the Mac.
- OAuth resource checks use `OAuth20RequestParameterResolver.resolveAllowedResources(service)`, which adds the CAS-wide
  `cas.authn.oauth.core.allowed-resources` (default: the CAS MCP endpoint) to the service's `allowedResources`; never
  match against `getAllowedResources()` alone. `AbstractOAuth20Tests` and `BaseCasMcpTests` allow `https://cas.example.org/cas/mcp`.
- Bearer access tokens (`AI.mcp-oauth`, nested `CasMcpOAuthConfiguration`, needs OIDC for the issuer): the filter
  `CasMcpBearerTokenAuthenticationFilter` is built inside a `CasWebSecurityConfigurer`, never exposed as a bean (Spring Boot
  registers `Filter` beans for every request). It sits before `BasicAuthenticationFilter`, acts only on the MCP path with a
  `Bearer` or `DPoP` authorization header (`OAuth20Utils.extractAccessTokenFromAuthorizationHeader`), checks sender-constrained
  tokens with the OAuth `oauthProofOfPossessionValidator` through `OAuth20Utils.verifyProofOfPossession` (never a copy of its
  checks), answers every refusal with `OAuth20Utils.protectedResourceErrorResponse` plus `resource_metadata`, and sets a `CasMcpBearerTokenAuthentication` (principal id, client id, scopes) without saving it, and grants
  `ROLE_MCP_ADMIN` only from `cas.mcp.oauth.required-attributes` (empty matches nobody), and `ROLE_MCP_OPERATOR` only with the
  `mcp:write` scope plus `cas.mcp.oauth.operator-required-attributes` (`grantRoles`; without the scope a matching person gets
  the `MCP_OPERATOR_STEP_UP` authority, not a role, which only lists operator tools), checked against attributes resolved
  through `defaultPrincipalResolver` (token principal as current principal): a token's principal carries only the attributes
  released to the client, so `memberOf` and the like are usually missing there. A `tools/call` of an operator tool (found
  by `findOperatorTools`: `@McpTool` methods under `org.apereo.cas.mcp.` whose `@PreAuthorize` names `MCP_OPERATOR`) with a
  token lacking `mcp:write`, by a person matching the operator attributes, is refused at HTTP level with `403
  insufficient_scope` and scope `mcp:read mcp:write` (step-up); the filter reads the JSON-RPC body through a re-readable
  `CachedBodyRequest` and hands that wrapper on. The 401 challenge names `mcp:read` only (least privilege).
  The unauthenticated challenge comes from
  `defaultAuthenticationEntryPointFor(..., mcp matcher)`, registered before `httpBasic` initializes so it wins. Being first
  also makes it Spring Security's fallback for requests no entry point claims (browser requests to actuators), so outside
  the MCP path it answers with the Basic challenge alone. A configurer must never set an explicit `authenticationEntryPoint`,
  which replaces every other one; Palantir's CAS login registers its entry point with `defaultAuthenticationEntryPointFor`
  for `/palantir/**` only (`DashboardControllerTests.CasAuthenticationTests`). The security context is saved in a request attribute only (async SSE dispatches need
  it), never in the HTTP session.
- Spring Security's Basic challenge is `Basic realm="Realm", charset="UTF-8"` (MockMvc reports it as more than one value), so
  `CasMcpAuthenticationEntryPoint` delegates to `BasicAuthenticationEntryPoint` rather than writing it, and tests compare with
  that entry point's output (`CasMcpServerTests.basicChallenge`). `jsonPath(...).value(List.of(...))` reads `null` because the
  expected value's class (`List.of`'s immutable type) becomes the target type; assert `[0]` and `length()` instead. Protected resource metadata lives under the CAS
  context (`/cas/.well-known/oauth-protected-resource/mcp`), because the root well-known path is outside the web app; clients
  reach it through `resource_metadata`. Tests build `OAuth20DefaultAccessToken` directly and add it to the registry
  (`CasMcpServerTests.newAccessToken`; DPoP proofs with nimbus `DefaultDPoPProofFactory` per request, certificates as the
  `jakarta.servlet.request.X509Certificate` attribute); `BaseCasMcpTests` contexts lack the OAuth auto-configuration, so
  `McpFederationTestConfiguration` declares the validator. `mcp-server-saml-oidc` gets a JWT token through the password grant,
  plain and DPoP-bound (`jose` keys, `cas.createJwt` proofs with `ath`).
- `CasMcpEvaluationContextFactory` hands the username to the principal resolvers as the current principal. Without attribute repositories the chain holds only `EchoingPrincipalResolver`, which echoes the current principal, so resolving without one yields `NullPrincipal` (`nobody`).
- OAuth/OIDC services serialize their secret as `clientSecrets` (a list of objects with `value`); `getClientSecret()` is `@JsonIgnore`. Redaction of service definitions must cover the plural property, which `SECRET_NAME` in `CasMcpRedaction` does with `secrets?`.
- `CasOidcTools.checkOidcClientResource` reuses `RegisteredServiceOAuthResourceMatcher` (`isValidResource`,
  `findAllowedResource`) so the tool and the protocol endpoints decide resource indicators the same way; new tools are
  added to `CasMcpServerTests.CAS_TOOLS` and to the optional-tool lists of the `mcp-server-*` scenarios.
- `CasMcpAccessFilter` throttles the MCP endpoint per client address with the authentication throttling threshold and
  range, counting failed credentials and refused tokens. `BaseCasMcpTests` sets a threshold of 50 for every MCP context,
  above the number of test methods JUnit runs at once: MockMvc requests share one address, and until one of them
  authenticates, the filter holds that address's requests in progress at the threshold, so a low threshold answers the
  concurrent first requests of a context with `429`. A context that sends several refused credentials or tokens
  (`OAuthTests`) turns the threshold off with its own `@TestPropertySource`; `verifyFailedAuthenticationIsThrottled`
  drives the filter directly with a threshold of its own.
- Tool lists are filtered per caller (`CasMcpToolListFilter`, an SDK `McpSyncListFilter`): operator tools (from
  `CasMcpToolListFilter.findOperatorTools`) need `ROLE_MCP_OPERATOR` or the `MCP_OPERATOR_STEP_UP`
  authority, every other tool `ROLE_MCP_ADMIN`. The tool list configuration is built in every deployment, so nothing it
  calls may live in a class that uses OAuth or OIDC types (`compileOnly` here): a static helper on
  `CasMcpBearerTokenAuthenticationFilter` stopped CAS from starting without OAuth (`NoClassDefFoundError: OAuth20Token`).
  Reading its `static final String` constants is fine, since they are inlined. `CasMcpServerTests` loads the filter
  through a class loader that hides the OAuth classes to check this.
  Spring AI 2.1 wires it through `org.springframework.ai.mcp.customizer.McpServerCustomizer` beans whose type argument must
  match exactly: `McpServerCustomizer<McpServer.SyncSpecification<?>>` adds the filter, and
  `McpServerCustomizer<WebMvcStreamableServerTransportProvider.Builder>` sets the context extractor that puts the request's
  Spring Security `Authentication` in the `McpTransportContext` (empty by default; without it every tool is listed). The
  legacy SDK filters tools only, not prompts or resources. Hidden tools stay callable by name, so `@PreAuthorize` remains the check.
- `mcp:write` includes `mcp:read` (`CasMcpProtectedResource.grantsRead`); the MCP spec asks resource servers to honor
  scope hierarchies. The server version defaults to the CAS version (`CasMcpServerVersionPostProcessor`, only when Spring
  AI's `1.0.0` default is left). The unconfirmed-write warning goes to the client with the arguments and to the CAS log
  with the tool name only.
- Operator tools are listed to `MCP_OPERATOR` and to `MCP_OPERATOR_STEP_UP` (not a role: a token person who matches the
  operator attributes but whose token lacks `mcp:write`), so a normal client calls one and gets the `insufficient_scope`
  step-up; Basic callers without the role never see them.
- `mcp:read`/`mcp:write` need no discovery setting: `OidcServerDiscoverySettingsFactory.resolveScopesSupported` adds them when
  the `AI.mcp-oauth` (and `AI.mcp-write`) features are registered, and `CasMcpProtectedResource` reuses its constants. Tests
  share the static feature registry across contexts, so assert only presence of `mcp:write`, never absence.
- Resources reuse tools through `ObjectProvider` (`CasServiceResources`, `CasDeploymentResources`); keep URI templates on
  distinct prefixes (`cas://service-history/{id}`, not `cas://services/{id}/history`). `cas://health` runs each health
  contributor on a virtual thread with a deadline (`SLOW`), like Palantir's overview. Prompt completions get one
  `@McpComplete(prompt = ...)` per prompt and switch on `argument.name()`.
- `previewOidcClaims` calls the real `OAuth20ProfileScopeToAttributesFilter` with a null token (only userinfo claims read
  it) and per-scope policies from `OidcAttributeReleasePolicyFactory.resolvePolicies`; the MCP tests stub both beans in
  `McpFederationTestConfiguration`, plus `oidcAttributeToScopeClaimMapper`, which scope release policies look up by name.
- The endpoint requires `ROLE_MCP_ADMIN`, `ROLE_MCP_OPERATOR` or `MCP_OPERATOR_STEP_UP` (`casMcpEndpointConfigurer`); tests of
  a role that does not cover a tool use the `mcpoperatoronly` user (`MCP_OPERATOR_ONLY`), since `casuser` is refused with 403.
- `CasMcpAccessFilter` (after `SecurityContextHolderFilter`) checks `Origin` (CAS origin or CORS origins), throttles 401s
  that carried credentials per client address with `cas.authn.throttle.failure` threshold/range/window, and audits refusals
  through `CasMcpAuditor.recordAccess` (`MCP_ACCESS_*`); the bearer filter sets the token's principal and client as request
  attributes for it. `CasMcpSessionBindingFilter` (after `AuthorizationFilter`) binds `Mcp-Session-Id` to name (+ client id)
  and answers other users, or unbound ids, with 404. Session idle timeout and cap are `cas.mcp.session-idle-timeout` and
  `cas.mcp.max-sessions`, applied in `casMcpTransportContextCustomizer`.
- Bindings live in the ticket registry as transient session tickets (`CasMcpSessionRegistry`, id `TST-mcpsession-` + the
  reference digest; properties hold the full session-id digest, user, client, started and last-used millis; idle timeout via
  `TimeoutExpirationPolicy`, else `NeverExpiresExpirationPolicy`). Every request reads the ticket (any node can check and
  list it) and writes last-used back at most once a minute (or half the idle timeout), so a stranger naming a leaked id
  does not keep it alive. If `addTicket` fails the binding falls back to a per-node Caffeine cache. A client's successful
  `DELETE` deletes the ticket. Transport sessions themselves stay in node memory, so clusters still need sticky routing.
  The `mcpSessions` actuator endpoint (`CasMcpSessionsEndpoint`) lists sessions of all nodes by reference (`mcp:` +
  digest, never the id), ends one (`CasMcpAuditor.recordSessionEnded`, `MCP_SESSION_END_SUCCESS`), and its read-only
  `/calls` operation summarizes this node's `cas.mcp.calls` timers per kind and name for Palantir's Slowest Tools chart.
- Ending a binding does not end the transport session: Spring AI 2.1's `WebMvcStreamableServerTransportProvider` counts
  `sessions.size()` against `maxSessions`, its `removeSession` is private, and only its DELETE handler (reached through
  `getRouterFunction()`) or its idle sweep frees a slot. Each `CasMcpSessionRegistry` remembers the session ids its node
  started; `unboundSessions()` hands over those ended on this node at once and, at most once a minute, those whose ticket
  is gone (each read by id through `isKept`, never a `query`; the sweep stops at the first registry error), and `CasMcpSessionBindingFilter` closes them by routing a
  DELETE view of the current request (`SessionDeleteRequest`); a refused close is `retain`ed for the next sweep, and
  `destroy()` removes the node's tickets on shutdown. The owner's request on a node whose transport lacks the session gets
  the transport's 404 (`McpError`, not the filter's `-32001`) and is not ended. `-1`/`INFINITE` idle timeouts map to zero
  (`idleTimeoutOf`): no transport sweep, `NeverExpiresExpirationPolicy` (a `Duration.ofDays(Integer.MAX_VALUE)` would
  overflow the transport's `Flux.interval`). Tests: `CasMcpSessionEndTests`, `CasMcpSessionLimitsTests` (one cap per
  context, so transport-starting tests stay one per class). Scenario `mcp-server-sessions` (no Docker) covers the lifecycle
  end to end with a 10 s idle timeout and a cap of 2: listing by reference, client `DELETE`, idle expiry, the third
  `initialize` refused with 503 (`-32603`), and an actuator `DELETE` freeing the place for the next one. It first ends
  every listed session, so an in-process retry does not start at the cap.
- Cluster-wide counts go through `CasMcpSharedCounters`: one TST per kind and key (`TST-<kind>-` + 32 hex of
  `HMAC-SHA512(secret, key)`, so ids cannot be computed from an address or user name) holding a capped list of epoch
  millis, kept for the counting window. The secret is kept once in the registry as TST `TST-mcpcounters` with its creation
  time and re-read at most once a minute (`agreeOnSecret`): a node that holds a secret writes it back when the ticket is
  gone and never replaces it with a newly created one; when the registry holds another, every node switches to the
  earlier created one (ties: the lesser secret), so crossed copies on queue-backed registries converge. Ticket registries have no atomic increment,
  so the shared count is approximate: callers keep their exact per-node count and refuse when either is over the limit.
  Registry failures are logged at debug and never fail the request.
- `CasMcpObservationInterceptor` hands observation handlers `ObservedFailure` (the original exception's class name only:
  no message, cause or stack trace), so traces never carry messages that name people, DNs or queries; the `error` tag of
  `cas.mcp.calls` is therefore always `ObservedFailure` on failures, and `outcome` tells success from failure.
- `sessions()` (listing, polled by Palantir every 10 s) reuses one decoded TST query per node for `min(15 s, last-use
  precision)`; a generation counter bumped after this node's `register`, `end` and `forget` invalidates it, and failed reads
  are not cached, so other nodes' changes show up to 15 s late. A kept session whose known idle time has run out is read
  again by its ticket id (`find`), not by repeating the query, and is left out only when the re-read session is idle too. No registry-independent filter by id prefix exists before
  decoding (Redis keys and encrypted ids are digests), and a separate ticket type would need tables/collections in every
  registry. A session is bound when the transport sets `Mcp-Session-Id` (`SessionBindingResponse` wraps the response),
  before the `initialize` body is flushed. `updateTicket` is an upsert in most registries, so `end` and `forget` write a
  2-minute tombstone `TST-mcpended-<ref>` before deleting, and `markUsed` re-reads the ticket before writing and undoes its
  write when it then finds a tombstone. On the stateless registry `addTicket` returns a re-encoded stand-in that cannot be
  read back by id, so the session falls back to the per-node cache (`CasMcpSharedCounters` does not, so shared counts are
  per node there). Sessions of a node that crashed with no idle timeout stay listed: host names are not unique, so only a
  heartbeat could tell a dead node from a live sibling.
- `CasMcpToolRateLimitInterceptor` (advisor on every `@McpTool` at `PRE_AUTHORIZE + 1`, so denied calls are not counted and
  limited calls are not confirmed) limits open-world read tools and operator tools to `cas.mcp.tool-calls-per-minute` per
  caller (name + client id) and tool, over a sliding minute, per node and through `CasMcpSharedCounters`; it binds a `ScopedValue` for the outermost tool call
  (carried to deadline threads with `carryToolCall`), so nested tool calls are not counted. The refusal,
  `CasMcpToolRateLimitExceededException`, is audited `THROTTLED`. The access filter does not use these counters: it keeps
  failed authentications as `mcp;<address>` records in the authentication `ThrottledSubmissionsStore` (a lazy local
  in-memory store when none is defined), with the same window, progressive locks and `Retry-After` as login throttling.
  Requests that carry an `Authorization` header reserve their attempt up front (`ClientAddressThrottle.reserve`, capped at
  the threshold until a request of the address authenticated on this node, then at threshold times the address
  concurrency factor while no attempt failed since and the open window counts no failure, since every client behind an
  address shares the key and valid tokens never fail; a first burst of guesses gets no more than the threshold) and settle
  it after the chain, in a `finally`: `recordFailure` on 401 (which also forgets that the address authenticated),
  `giveBack(request, authenticated)` otherwise, `authenticated` read from the security context (an authentication that
  is not anonymous). Which addresses authenticated is a bounded per-node Caffeine cache (`AuthenticatedClientAddresses`, one per
  `ClientAddressThrottle`, an hour after the last success), not a store column, and the cap comes from
  `AbstractThrottledSubmissionsStore.getAddressConcurrencyCap`, which the login-flow interceptor uses too for keys of an
  address alone at endpoints other than `/login` (marked by `markClientAuthenticationSuccess`; `/login` keys of an
  address alone stay at the threshold and `unconfirmed;` keys always get the factor): a node that does not know an address applies the threshold,
  which fails safe. A give-back without a reservation (throttling off, no credentials) never proves an address. The attempted user goes to `ThrottledSubmission.attemptedUsername` (display only), never
  `username`, or unlocking that user would lift the record; every store persists it unindexed (the shared store
  contract checks it) and `findThrottledLogins` returns it as `attemptedUsername`.
- MockMvc requests in `CasMcpServerTests` all come from the client address `CasTestExtension` puts in `ClientInfoHolder`
  (`127.26.152.11`; a request's remote address does not change it). A test that fails credentials at `/mcp` on purpose
  sets a `ClientInfo` with an address of its own around that request and restores the previous one in `finally`:
  one counted failure on the shared address caps the parallel calls of every other test at the threshold, which
  answers them `429` (`verifyProtectedResourceMetadata`).
- `CasMcpObservationInterceptor` (advisor on every `@McpTool`/`@McpResource`/`@McpPrompt` at `HIGHEST_PRECEDENCE + 1`, inside
  the audit advisor) observes the outermost call as `cas.mcp.calls` with low-cardinality `kind`, `name` and `outcome`
  (`CasMcpOperation.Outcome.of(Throwable)`, lowercased); nested calls are skipped through a `ScopedValue` carried to
  deadline threads with `carryObservedCall`. Spans join the HTTP server observation, which reads `traceparent`; the MCP SDK
  does not expose `_meta` trace context, so it is not read.
- `ClientInfoHolder` is an `InheritableThreadLocal`: threads share the `ClientInfo` of the thread that started them (all
  JUnit workers of a run may hold one object). Never change it in place; set a changed copy and restore the previous one,
  as `CasMcpTenantFilter` does. Changing it in place moved parallel requests into another tenant, so sessions failed the
  owner check with 404 and tools filtered by the wrong tenant (`verifyTenantLeavesClientInfoOfThreadUntouched`).
- Multitenancy: the tenant of a request is the client info tenant, set by `CasMcpTenantFilter` (after the event stream
  filter, before session binding) from `X-Tenant-Id` (unknown tenant 400) or the caller's bound tenant (another tenant 403,
  both audited `MCP_ACCESS_DENIED`). `CasMcpTenants` reads it: `currentTenant()`, `scope()` (a predicate captured on the request
  thread: outside a tenant everything; inside, only that tenant's records, never tenant-less ones), `boundTenant()`. Never
  read the client info inside a registry stream: `getSessionsFor` and friends may run in parallel on ForkJoin threads that
  lack it, which once leaked other tenants' sessions. A token caller is bound by
  `CasMcpBearerTokenAuthenticationFilter.resolveAccess`: a token whose ticket carries a tenant, or a person matched only by
  one tenant's `cas.mcp.oauth.*` rules (tenant properties, bound per `TenantDefinition` and cached); the bound tenant lives
  on `CasMcpBearerTokenAuthentication`. Bound callers only see and may call tools/resources marked `@CasMcpTenantAware`
  (`CasMcpToolListFilter` + `CasMcpTenantInterceptor` at `HIGHEST_PRECEDENCE + 2` on tools, resources and completions,
  before method security). Fail-closed:
  a new tool is deployment-wide until it filters by `CasMcpTenants.scope()` (tickets, tokens, events, audit, devices,
  consent) or resolves people/services with the tenant (`CasMcpEvaluationContextFactory.build` sets the service and
  credential metadata tenant) and gets the annotation. Session tickets keep a `tenant` property; `use()` requires the same
  tenant, and `mcpSessions` filters by the request tenant. MockMvc has no `ClientInfoThreadLocalFilter`, so the tenant
  filter creates the client info when missing.
- Advisors that apply to every tool (`CasMcpToolCallConfiguration`) must not sit in a feature-toggled configuration such as
  `mcp-write`: the deadline advisor once lived there and read-only tools ran without a time limit unless write tools were on.
  Integration tests run with `mcp-write` on, so `CasMcpAutoConfigurationTests` checks those advisors without it.
- `CasMcpServerEndpoint` (actuator `mcpServer`, read-only) describes the server for Palantir from `McpSyncServer`
  (`listTools`, `listResources`, `listResourceTemplates`, `listPrompts`, server info and capabilities); a tool that changes
  CAS is one `CasMcpToolListFilter.findOperatorTools` names, and a time limit applies only to read + open-world tools.
  Its `signIn` field is the `CasMcpPalantirClient` bean (`CasMcpOAuthConfiguration`, only with Palantir on the classpath):
  the built-in internal OIDC public client `cas-palantir-mcp` registered through a `ServiceRegistryExecutionPlanConfigurer`
  (`ImmutableInMemoryServiceRegistry`, random id, `tokenEndpointAuthenticationMethod=none`, consent kept, allowed resource =
  the quoted MCP endpoint). The issuer comes from `OidcIssuerService` when present, else the configured issuer. Use
  `ObjectProvider` rather than `@ConditionalOnBean` between beans of the same configuration class.
- CAS builds its webflows lazily (`CasWebflowExecutionPlan.execute()` on the first flow request). Anything that reads
  `FlowDefinitionRegistry` outside a flow request (tools, endpoints) must run the plan first if `!isInitialized()`, or it
  sees empty flows.
