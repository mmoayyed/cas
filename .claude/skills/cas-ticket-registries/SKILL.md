---
name: cas-ticket-registries
description: "Review and change ticket registries: stateless (compact tickets), queue-backed (Kafka, AMQP, Pulsar, GCP Pub/Sub), JPA (locking, MySQL/Postgres specifics, streams), Hazelcast, Redis (per-principal index, batches, storage format, search index), and multi-node scenario checks. Use when touching support/cas-server-support-*-ticket-registry or ticket compactors."
---

# Ticket registries

## Stateless ticket registry review discipline

- The ticket id is the ticket: prefix + base64url(AES-GCM(header + compact string)). The header is one byte for raw or
  raw-deflated (whichever is smaller), then the length and bytes of the prefix the ticket was issued under; reads reject
  a prefix mismatch, since the prefix outside the ciphertext picks the compactor and some layouts have the same field
  count (AT/RT, PT/PGT). The compact string is `CompactTicketCodec`: `1;` then `<length>:<value>` per
  field, lists nested the same way, so values are never escaped. Store enums by `name()`, never by ordinal, through `CompactTicketCodec.encodeEnum`/`decodeEnum`: the default (OAuth `CODE`, `AUTHORIZATION_CODE`) is an empty field, which saves ~35 characters per code or token; old tickets with the name still read. Measured and rejected (8.2): expiry as an offset from creation saves ~1 character (deflate already shares the epoch prefix); the authentication date as an offset saves ~5 for changes in six compactors. Compactors add fields in `compactFields` and read them
  with `parse(value, exactCount)`; bump `CompactTicketCodec.VERSION` when a layout changes, and say in the release notes
  that tickets issued before the upgrade are unreadable. A field only some tickets need can instead be appended after
  the others only when present, read with `parse(value, exactCount, optionalCount)`: tickets without it keep the old
  layout, and tickets issued before the field existed still expand (the OAuth access token's `act` field does this).
- Module layout: `TicketCompactor`, `CompactTicketCodec`, `CompactTicketAuthentication` and the core compactors live in
  `org.apereo.cas.ticket.registry.compact`, with `StatelessTicketRegistry` and `ShortenedServiceMatchingStrategy`, in
  `support/cas-server-support-stateless-ticket-registry-api`; the `stateless-ticket-registry` module keeps the
  auto-configuration. Modules that ship their own compactors (OAuth core, Simple MFA core) depend on the API module
  `compileOnly`, so their stateless bean configurations carry `@ConditionalOnClass(StatelessTicketRegistry.class)` next to
  the feature condition (the feature is enabled by default, so without the class check every deployment without the
  stateless module fails to start). Native hints for compactors: `CasStatelessTicketRegistryRuntimeHints` in the API module.
- Authentication in ST, PT, PGT and OAuth tickets is `CompactTicketAuthentication`: principal id, authentication date,
  handlers, credential types, remember-me and the retained authentication attributes (`clientName`, MFA context,
  trusted device) as text. Other attributes are not kept (documented caveat). OAuth access tokens add the token
  exchange actor (`act`, a nested map) as JSON in an optional field after the authentication
  (`OAuth20Utils.toCompactActor`/`fromCompactActor`); without it a delegated token expands as a plain token for its
  subject, and the token response, built from the expanded ticket (`resolveToken`), would already have lost it.
- `expand` creates tickets through the ticket factories, then sets the creation time and a
  `FixedInstantExpirationPolicy`; the registry then sets the id it was looked up by.
- The TGT compact form is its authentication only, as typed JSON with principal attributes stripped; updates of
  `services`, `proxyGrantingTickets` or `descendantTickets` never reach the TGC, and single logout is documented as unsupported.
- No local decode cache: expanded tickets are mutable per request, the crypto and inflate cost is small next to the JSON
  parse, and a cache is server-side state.
- There is no delete: `deleteSingleTicket` is the base no-op, so `deleteTicket(...)` returns 0 and nothing is ever
  consumed. Code that treats `delete > 0` as the single-use decision fails closed here; code that uses a deterministic
  TST id as a replay marker (`TransientSessionTicketFactory.normalizeTicketId`: DPoP, client assertions, Heimdall)
  never finds it and fails open. Callers must use the ticket `addTicket` returns: the stored id is re-encoded. Index
  records under a deterministic id (token exchange `EXCHANGED_TOKENS`, code replay) are skipped for stateless tokens:
  reading one back logs a decryption warning and finds nothing.
- `TransientSessionTicketCompactor` stringifies properties, so only flat string properties survive, and a one-element list
  comes back as a plain string (read list properties with `CollectionUtils.toCollection`); object-valued TSTs
  (VP transactions and results) do not. It keeps the whole service as typed JSON (class, original URL, source, format,
  tenant, attributes): flows resume with that service (delegation back to the SAML2 IdP callback with
  `srid`/`entityId`; a SAML1 `SamlService` must come back as one, or the application gets `ticket=` instead of
  `SAMLart`). A bare id (tickets compacted before) is rebuilt with the service factory. `getShortenedId` is only for
  tickets that are validated against a presented service (ST, PT, PGT, OAuth).
- Maintainer decision: the stateless registry stays 100% stateless, in the spirit of the Shibboleth IdP client-side
  storage. Never propose a server-side replay, nonce or single-use store as the fix for anything here; fixes must be
  expressible in the ticket or client storage itself (encoding, binding, lifetimes, key versioning).
- Service, proxy and proxy-granting tickets store the service tenant right after the service
  (`ServiceTicketCompactor.compactService`/`expandService`, `TENANT_INDEX`), so tenant checks still hold after expansion. The
  TGT compactor writes the ticket's tenant into the compacted authentication's `tenant` attribute, from which the TGT factory
  restores it, since a TGT's tenant may come from the service rather than that attribute. These fields were added to
  format version 2 before it shipped in 8.1.0-RC4, so they did not bump it. `BaseTicketRegistryTests.verifyTicketsKeepTheirTenant`
  checks that every registry keeps the tenant of TGTs and STs.
- `getMaximumTicketLength` only drives a warning in `TicketCompactor.validate`. Compactors of tickets that travel in URLs
  or headers (ST, PT, OAuth code, AT, RT, device code, device user code) all use `TicketCompactor.MAXIMUM_TICKET_LENGTH`
  (512, maintainer choice); give new ones the same constant. `validate` warns with the prefix and length only (the id is a bearer credential; it goes to DEBUG). PAR (2048) and CIBA (1024) carry whole requests; TGT and TST
  have no limit (they travel in cookies, bounded by the 4096-byte cookie limit).
- `CompactTicketCodecTests`, `StatelessTicketRegistryTests.verifyServiceTicketFieldsCannotBeInjectedThroughService`,
  `verifyServiceTicketForDistinguishedNamePrincipal` and `verifyExpandedTicketsCarryTheirStatelessIds` guard the format.
- The stateless TGT is carried by the TGC exactly as with any other registry: `SendTicketGrantingTicketAction` sets the
  TGC with the (compacted, encrypted) TGT id, and the TGC value manager signs and encrypts it as usual. Maintainer rule:
  use the existing TGC behavior unchanged; no parallel cookies, bindings, digests or browser-storage copies of the TGT,
  and no stateless-only webflow wiring for the SSO session. Browser storage remains for Duo and the SAML IdP only.
- Browsers drop cookies over 4096 bytes, and a Duo TGT makes the default (encrypted and signed) TGC about 4.3 KB. The
  documented remedy is `cas.tgc.crypto.signing-enabled=false` (TGC crypto uses
  `EncryptionOptionalSigningOptionalJwtCryptographyProperties`): the JWE is `dir` + `A256CBC-HS512`, already authenticated,
  and dropping the JWS layer saves about a quarter. A defined `cas.tgc.crypto.signing.key` keeps signing on
  (`BaseStringCipherExecutor`). Scenario `mfa-duo-universal-login-stateless` runs with it.
- `TicketGrantingTicketCompactor` keeps only the TGT's authentication (typed JSON via `BaseJacksonSerializer.forType`),
  with principal attributes removed from the principal and the handler-result principals. On expand it always re-resolves
  them through `defaultPrincipalResolver` with a `BasicIdentifiableCredential` of the principal id, keeping that id (like
  `DefaultCentralAuthenticationService.rebuildStatelessTicketPrincipal`; attribute repository results are cached), and
  creates the TGT through the `TicketGrantingTicketFactory`, then sets the creation time and a `FixedInstantExpirationPolicy`
  from the compact fields. Maintainer: no ticket impl classes and no hand-built tickets in compactors; use the factories.
  Every compactor (core and OAuth) takes an `ObjectProvider<TicketFactory>` (the OAuth factories depend on the ticket
  registry) and creates the ticket through its factory with a null parent ticket, then sets the creation time and a
  `FixedInstantExpirationPolicy`. Proxy-granting and proxy tickets go through a service ticket created by the service
  ticket factory. Factories look up registered services on every expansion; expected.
  SSO-time decisions only see attribute-repository attributes; handler-only attributes (Duo, delegated claims) are gone.
- VC issuance works statelessly (maintainer decision): `OAuth20CodeCompactor` keeps `authorizationDetails` and
  `OAuth20AccessTokenCompactor` keeps `credentialConfigurationIds` and `authorizationDetails`, both as untyped JSON that
  expands to maps (`OidcVerifiableCredentialEndpointController` reads `credential_configuration_id` from either form). The
  pre-authorized code and the c_nonce are not single use there: `consumePreAuthorizationCode` returns a stateless code
  without deleting it, and the nonce service accepts a valid stateless nonce when the delete finds nothing. Offer
  transactions reference the stored code id, the nonce endpoint returns the stored id, the offer service reads a stateless
  transaction back by id, and the token response customizer reads a stateless access token back for `authorization_details`.
  VP is unsupported there. `OidcVerifiableCredentialIssuanceTests.StatelessTicketRegistryTests` covers the issuance.
- `getTicket(id).getId()` must equal `id`, as with every other registry: callers such as `InitialFlowSetupAction` put
  `ticket.getId()` into scope and look it up again. The stateless registry sets every expanded ticket's id to the id it was
  looked up by, unless the compactor's `isTicketIdRetained()` is true (device user codes, whose id is the user code). No
  compact layout may contain the ticket's own id, or updates nest the previous id.
- Expanded TGTs get a `FixedInstantExpirationPolicy` at the original policy's maximum expiration time, so an idle
  timeout is not enforced. Maintainer: no idle timeout, no single use and no revocation, by design (deployment trade-offs,
  as with the Shibboleth IdP); keys are created or copied by hand, as with any registry. A sliding idle timeout was built and
  rejected, do not reintroduce it. Non-happy paths are reviewed last.
- Scenarios `stateless-ticket-registry`, `stateless-ticket-registry-saml2-idp`, `oauth2-login-stateless`,
  `oidc-login-stateless`, `mfa-duo-universal-login-stateless`, `ticket-validation-casv3-pgt-stateless` cover happy
  paths only; none covers VC/VP, DPoP, private_key_jwt, replay or delimiter input.
- Scenario `rest-protocol-tickets-stateless`: REST TGT and ST, ticket status, p3 validation with a stub attribute,
  reuse of the ST, tampered tickets rejected (404 / validation failure), DELETE does not revoke the TGT.
- Scenario `delegated-login-stateless`: delegation to an external CAS (`CasClient`) and SimpleSAMLphp (`SAML2Client`),
  SSO afterwards, `clientName` plus a stub repository attribute released (identity provider attributes are not kept),
  SAML1 validation, cookie sizes under 4096. The SAML2 `RelayState` is the stateless TST id, so it is far longer than
  the 80 bytes the SAML binding allows; the scenario logs its length. Identity providers that enforce the limit will
  reject delegation with this registry.
- Scenario `stateless-ticket-registry-load` combines interrupt notifications, the SAML2 identity provider, OIDC, proxy
  tickets and delegation to the simplesamlphp SAML2 IdP, checks unhappy paths (tampered or forged tickets and cookies,
  expired and reused service tickets, cookie replay after logout, attribute-based access at single sign-on) and runs a load
  over plain HTTP (`STATELESS_LOAD_ITERATIONS`, `STATELESS_LOAD_CONCURRENCY`, `STATELESS_LOAD_BROWSERS`). It also runs
  Simple MFA by email (mockmock mail server from `init.sh`): a code typed in another user's flow and a wrong code fail,
  the right code passes, single sign-on does not ask again; replicated sessions are on for OAuth and pac4j.
- Simple MFA with the stateless registry (maintainer: short code typed, stateless id held by the flow).
  `CasSimpleMultifactorAuthenticationService.store` returns the stored ticket; the send-token and verify-email actions
  put its id on the flow credential (`CasSimpleMultifactorTokenCredential.ticketId`; the view binds `token` only). Read the
  credential from the flow scope, not `WebUtils.getCredential`, which returns null while the token is still blank.
  Lookup loads the ticket by that id and compares the typed code in constant time with
  `CasSimpleMultifactorAuthenticationTicket.getCode` (`code` property, else the id); with no id, or on mismatch, the code
  is looked up as a ticket id, which keeps the stateful behavior (another principal submitting a code burns it, as
  `simple-mfa-login` expects). `CasSimpleMultifactorAuthenticationTicketCompactor` keeps service, code and principal id.
  The token endpoint answers with the stored id. Tokens are not single-use with the stateless registry; the collision
  check in `generate` and the wrong-code fallback each log a warning from the stateless registry's failed decode.
- Maintainer: callers that hand a ticket id to a browser or another party read it from the ticket `addTicket` returns;
  the registry does not change the ticket passed in, and reading the ticket back after adding it was rejected (cost,
  type-specific code). Fix call sites as scenarios need them, not all at once. Delegation: the webflow manager keeps the
  built transient ticket in the flow (it carries the request properties) and hands the stored ticket to
  `DelegatedClientSessionManager.trackIdentifier(WebContext, Ticket, Client)` and the CAS client session key. Still
  open: UMA permission tickets and WS-Federation (no compactors; not listed as supported). Password reset
  (`DefaultPasswordResetUrlBuilder` puts the stored TST id in the link; scenario `forgot-password-stateless`), account
  registration (`SubmitAccountRegistrationAction` puts the stored TST id in the activation link; scenario
  `account-mgmt-registration-stateless`) and dynamic client registration
  (`OidcDynamicClientRegistrationEndpointController.generateRegistrationAccessToken` returns the stored token, resolved
  through `resolveAccessToken`; scenario `oidc-client-registration-stateless`) are done. Reset and activation links are
  not single-use.
- CIBA on the stateless registry is push only (maintainer decision; poll and ping documented as unsupported: readiness
  is server-side state and `consumeCibaRequest` needs `deleteTicket` to return 1). `OidcCibaRequestCompactor`
  (oidc-core-api) keeps client id, scopes, resources, principal id, notification token, user code, binding message and
  tenant, rebuilds through the CIBA factory, and keeps the principal id with attributes from the principal resolver (as the TGT compactor does; a `NullPrincipal` from the resolver must not replace the id). A stateless request's
  `getEncodedId()` is its own (already encrypted) id, so `auth_req_id` is the stored id with no second encoding;
  `OidcCibaController.recordCibaRequest` reads the stored request back, and `fetchOidcCibaRequest` looks up `CIBA-` ids
  as is (the encoded-id equality check still rejects raw stateful ids). The ID token `auth_req_id` claim comes from
  `IdTokenGenerationContext.cibaRequestId` (set from the response result), since the stateless access token does not
  keep that attribute. Scenario `oidc-login-ciba-stateless`, which signs in before it opens the tampered link (the
  link asks for a CAS login first, so an anonymous tampered link redirects instead of answering `400`).
- SAML IdP SSO path (`buildResponseBasedSingleSignOnSession`): the service ticket id is only the assertion's
  `SessionIndex` and is never read back (SAML2 SLO is unsupported here), so the raw id is fine.
- Duo `TICKET_REGISTRY` session storage is unsupported with the stateless registry (maintainer decision: document only,
  no code). The TST holds the whole flow (authentication, result builder, all webflow scopes) as objects, Duo's SDK
  rejects a `state` over 1024 characters, and the Duo webflow is wired at startup by storage type, so a runtime fallback
  onto browser storage does not work (no `restore` transition, no storage write). Users must set `BROWSER_STORAGE`.
- Session stores on the ticket registry (`TicketRegistryCasSessionStore`, also behind pac4j through
  `CasSessionStorePac4jAdapter`; Spring Session
  `TicketRegistrySessionRepository`) keep only text properties, since the transient ticket compactor stringifies values:
  other values go in as base64 Java serialization text, times as ISO-8601. `TicketRegistryCasSessionStore` tags every
  value it writes (`text:` or `java:` + base64) and deserializes only `java:` values, never text by what it starts with
  (it used to deserialize any text starting with `rO0AB`); it creates sessions under a new random id with the
  `casSessionStore` marker, and reads, updates and deletes only marked tickets. The default in-memory registry hands the
  same ticket instance to concurrent requests, so never add or remove keys of a stored ticket's properties map while
  saving a session: Spring Session keeps a fixed set of properties (all attributes under one `attributes` property)
  and only replaces their values. The session cookie (and the Spring Session id)
  follow the id of the ticket the registry returns on add and update. With the stateless registry the whole session
  rides in that cookie, so keep sessions small; the session ticket expires at a fixed instant from its creation.
  pac4j saves the request to resume as a `FoundAction`/`OkAction` (exceptions); the pac4j store serializes exceptions
  without their stack trace, which otherwise pushes the session cookie past 4096 bytes and the browser drops it (the
  OAuth callback then lands on the redirect URI without a code). The load scenario fails on any oversized cookie.
- PAR on the stateless registry: `OidcPushedAuthorizationRequestCompactor` (oidc-core-api) keeps a slim form of the
  request context (maintainer choice over the serialized request); the PAR authentication keeps its principal id, date
  and all attributes as text, since the authorize step merges those attributes into the user's authentication. The
  registered service is looked up again by client id; client credentials are dropped from the parameters; the client's
  pac4j profile is not kept. `request_uri` is read from the ticket `addTicket` returns.
  The parameter map is kept whole although nothing reads it after expansion and most entries repeat dedicated fields
  (measured: typical request_uri 452 -> 350 chars without them, ~1.1 KB with a request object); maintainer decision
  (2026-12-05) to keep it for now, so do not propose trimming it again without a new reason.
- The OAuth replicated session cookie path is configured in `OAuth20HandlerInterceptorAdapter.preHandle`
  (`OAuth20ConfigurationContext.configureSessionReplicationCookiePath`) before the pac4j security interceptor can write
  the cookie; configuring it only in the controllers left a `Path=/` cookie from the first request after startup.
- Scenarios that start an external SAML2 IdP from `readyScript` (after CAS is up) must call `/cas/sp/idp/metadata`
  before the first delegated login: the pac4j client failed to load the IdP metadata at startup, and redirecting to it
  fails with a `NullPointerException` in `ChainingMetadataResolver.setResolvers` until that endpoint forces a reload.
- `addTicket` and `createTicketGrantingTicket` hand back a `DefaultEncodedTicket` here, which has no creation time and cannot be compacted again: `updateTicket` on it fails with a `NullPointerException` in `TicketCompactor.compact`. Guard updates of tickets that came back from the registry with `isStateless()`, as `OAuth20DefaultTokenGenerator` does for codes, refresh tokens and the parent ticket-granting ticket.
- Test fixtures such as `AbstractOidcTests.getAccessToken` return Mockito mocks: `markTicketStateless()` does nothing on them, so stub `isStateless()` instead, and make the resolved ticket a different object than the stored one so the test can tell them apart.

## Queue-backed ticket registries (Kafka, AMQP, Pulsar, GCP Pub/Sub)

- Each node keeps its own copy of the registry and broadcasts every change, so the consuming side must be
  one consumer group, queue or subscription *per node*, named from the node's `PublisherIdentifier`
  (`cas.ticket.registry.core.queue-identifier`, random when unset). A name shared by the nodes turns the
  broadcast into load balancing: each change reaches one node. The AMQP registry (a queue per identifier) and
  the Kafka service registry stream (`groupId` = identifier) do it right, and the Kafka ticket registry now
  consumes in `<group-id>-<queue-identifier>`. Pulsar subscribes as `<subscription-name>-<queue-identifier>`
  (`CasPulsarTicketRegistryAutoConfiguration.subscriptionNameFor`, covered by the two-instance `pulsar-ticket-registry`
  scenario). Pulsar subscriptions are durable, so nodes need a stable queue identifier or every restart leaves an abandoned
  subscription accumulating backlog. GCP Pub/Sub subscribes as `<topic>Subscription-<queue-identifier>`
  (`CasGoogleCloudPubSubTicketRegistryAutoConfiguration.subscriptionNameFor`, matched by exact name, never by
  prefix, since every node's name shares the prefix). Its topic is found by exact name too (`findTopicByName`), because
  the dead-letter topic's name contains the topic name. The two-instance `gcp-pubsub-ticket-registry` scenario runs the
  emulator from `ci/tests/gcp/run-gcp-server.sh` and needs `enable-message-ordering=true`.
- Pulsar commands travel as `String` (`SchemaType.STRING`) written and read with `PulsarTicketRegistryPublisher.MAPPER`
  (default typing on, as the Kafka registry's mapper), received by `PulsarTicketRegistryMessageListener`. Pulsar's
  `SchemaType.JSON` derives a schema from the declared class, which cannot describe `BaseMessageQueueCommand` subclasses
  carrying a `Ticket` known only at runtime. Any new broker-backed registry should ship its own JSON the same way.
- The Pulsar listener is constructed inside `ticketRegistryPulsarListenerConfigurer`, not registered as a Spring bean.
  Its `receive(String)` method therefore needs explicit invocation metadata in `PulsarTicketRegistryRuntimeHints`:
  native startup otherwise returns null from `ReflectionUtils.findMethod` and fails before registering the endpoint.
- Spring Pulsar 2.0.8 also reads the inherited `ConsumerBase.conf` field through `ConsumerImpl` to determine the
  subscription type when starting its listener container. Register field access on the declaring class; preserving
  the CAS listener method alone gets past endpoint registration but still fails native consumer startup.

## JPA ticket registry

- The generic `JpaTicketEntity` (any database other than Oracle, MySQL/MariaDB, PostgreSQL and SQL Server, so HSQLDB too) declares `attributes` with `columnDefinition = "json"`, which HSQLDB does not support; the table is never created, and the DDL warning is hidden because CAS logs `org.hibernate` at `error` (`--logging.level.org.hibernate=warn` shows it). Scenarios that exercise the JPA ticket registry use the PostgreSQL container (`ci/tests/postgres/run-postgres-server.sh`, database `tickets`) and read rows with `cas.dockerExec("postgres-server", ["psql", ...])` (`x509-login`).
- JPA ticket registry locking needs Spring Integration's `INT_LOCK` tables, which Spring only creates for embedded
  databases. Scenarios on MySQL/PostgreSQL with `cas.ticket.registry.core.enable-locking=true` must set
  `spring.integration.jdbc.initialize-schema=always`, or every lock fails ("Failed to lock for: TGT-...") and no service
  ticket is issued; a scenario that never asks for a service ticket will not notice.
- Never call `afterPropertiesSet()` on an object a `@Bean` method returns; the container calls it again. Spring
  Integration's JDBC `DefaultLockRepository` appends `ON CONFLICT DO NOTHING` to its insert query there on PostgreSQL,
  so a second call breaks every lock ("Failed to lock for: TGT-..."). Refresh-scoped beans do not get
  `afterSingletonsInstantiated()`, so that one is still called by hand.
- `JpaTicketRegistry` never leaves a managed entity behind: `updateTicket` is a bulk JPQL `UPDATE` (falling back to
  `persist` when no row matched), which bypasses the persistence context, so every read detaches what it loaded when a
  transaction is bound (`toDetachedTicket`) and adding flushes and detaches (`persistDetached`). A new read path must do
  the same, or a later read in the same transaction gets the copy from before the update. Reads also carry
  `HibernateHints.HINT_READ_ONLY`. `BaseJpaTicketRegistryTests` asserts zero managed entities after such sequences.
- MySQL caps index keys at 3072 bytes (768 `utf8mb4` characters) and `ddl-auto=update` only logs a refused index, so a
  ticket column that is indexed on MySQL must stay within that (`MySQLJpaTicketEntity` overrides the lengths;
  `MySQLJpaTicketRegistryTests` checks the indexes exist). MariaDB (10.11, generic entity) shortens a single-column index to
  a 768-character prefix on its own but refuses the `type,principalId` index.
- JPA `expirationTime` is the earliest expiry (`AbstractTicketRegistry.getEarliestExpirationTime`, which DynamoDB's
  `expiration` attribute uses too): now when `isExpired()` at write
  time (marked expired, out of uses), else the earlier of `toMaximumExpirationTime` and `IdleExpirationPolicy` idle time,
  looking through `BaseDelegatingExpirationPolicy.getExpirationPolicyFor` (public for this). Do not make the delegating
  policy implement `IdleExpirationPolicy`: Redis calls `getIdleExpirationTime(...).toInstant()` assuming non-null.
  `TicketRegistryStreamCriteria.expiringBefore` asks for candidates; only JPA honors it. `DefaultTicketRegistryCleaner`
  full-scans on run 0 and every 60th run (`FULL_SCAN_INTERVAL`), so tests that need a candidate run call `clean()` once
  on a fresh cleaner first; mocks must stub `stream(any(TicketRegistryStreamCriteria.class))`, not `stream()`.
- MySQL ticket registry: `JpaTicketEntityFactory.withDialectDefaults` copies the settings, sets fetch size 0 for the
  persistence unit and adds `useCursorFetch`/`cachePrepStmts`/`prepStmtCacheSize`/`prepStmtCacheSqlLimit` unless set in
  `properties` or the URL; streaming queries set the fetch size as a hint (`streaming(...)`). New streaming queries in
  `JpaTicketRegistry` must use `streaming(...)`, lookups must not.
- Postgres ticket attributes are `jsonb` (`PostgresJpaTicketEntity`); the attribute lookup is
  `t.attributes @> jsonb_build_object(CAST(:k AS text), jsonb_build_array(CAST(:v AS text)))`, served by the GIN index
  `idx_ticket_attributes` (`jsonb_path_ops`). JPA `@Index` cannot declare GIN and CAS deliberately does not run DDL of
  its own (Misagh removed a startup initializer): the docs make the admin create the index once after the table exists;
  `PostgresJpaTicketRegistryTests` runs the documented statement inside `jpaTicketRegistryTransactionTemplate`: the ticket
  data source has autocommit off and Postgres DDL is transactional, so a bare `JdbcTemplate.execute` is rolled back
  when the pooled connection is returned and the index never appears. Schema migrations like this may move to Liquibase
  later. On an old `json` column `@>` fails; the docs recommend a clean ticket table for every new deployment or upgrade.
- `getSessionsWithAttributes` binds the ticket type and values; attribute names stay in the JSON paths as quoted literals
  (bound on Postgres via `->`, which is matched with `jsonb_exists` rather than the `?` operator Hibernate would read as a
  parameter). `build/jpa-ticket-registry-run.sh` runs the module against MySQL, MariaDB and Postgres in turn.
- JPA `query(criteria)` with encryption on: every row's type column is the encoded-ticket class, so the SQL type filter
  matches every ticket; the decoded tickets are kept by `getPrefix()` and the count is applied after that filter, never
  as `setMaxResults` (callers such as the SSO sessions endpoint, the MCP token tools and the OIDC-VC services rely on
  `query` returning one type only).
- JPA registry streams (`stream`, `getSessionsFor`, `getTicketsFor`, and `getTickets(predicate)` on top of `stream`) read
  lazily only inside a ticket transaction (the ticket `EntityManagerFactory` is bound,
  `JpaTicketRegistry.streamTickets`). Outside one, MySQL fails on the first row with "Operation not allowed after
  ResultSet closed" and PostgreSQL with "This ResultSet is closed", because the connection goes back to the pool, so
  the registry runs the query in its own transaction and returns the collected tickets. Whole-registry scans that must
  not be held in memory open a ticket transaction (`DefaultTicketRegistryCleaner`, `PrepareAccountProfileViewAction`,
  `TicketRegistrySessionRepository`, `SingleSignOnSessionsEndpoint.readInTicketTransaction`,
  `TicketRegistryManagedResource` and `OAuth20TokenManagementEndpoint`, which are given a read-only
  `TransactionTemplate` over `TicketRegistry.TICKET_TRANSACTION_MANAGER` by their configuration). `query` and
  `getSessionsWithAttributes` always collect inside the registry's transaction. `BaseJpaTicketRegistryTests`
  `verifyStreamsOutsideTransaction` and `verifyRegistryQuery` run without `@Transactional` so they catch a read that
  does not.

## Registry tests and two-node scenarios

- Tests in classes extending `BaseTicketRegistryTests` must be `@RepeatedTest`, never `@Test`: its `@BeforeEach` takes
  a `RepetitionInfo`.
- Two-node scenarios for any ticket registry call `cas.verifyTicketRegistryAcrossNodes()` (in `cas.js`): ST from node 1
  validates once on node 2, SSO is honored across nodes, and logout on node 2 ends the session on node 1 even when the old
  TGC is replayed. `pulsar-ticket-registry`, `kafka-ticket-registry`, `jpa-ticket-registry-loadbalanced` and
  `mongodb-ticket-registry-loadbalanced` are only that call plus `script.json` (`amqp-ticket-registry` adds its SAML2 login after it);
  the helper needs `cas.service-registry.core.init-from-json=true`, httpbin from the `bootstrapScript`, and a per-instance
  `cas.server.name`; give a new registry the same shape rather than a bespoke script.
- The symptom is a two-instance puppeteer scenario that fails about half its CI runs, with every in-process
  attempt of a failing run failing alike: partitions are assigned once when the instances start and the
  attempts reuse the running servers. `ci/tests/kafka/docker-compose.yml` sets `KAFKA_NUM_PARTITIONS=1`, so in
  a shared group a single consumer owns each topic, and a ticket never reaches the other node, which then
  rejects the TGC and clears it.

## Hazelcast ticket registry

- Entry lifetime comes from `ExpirationPolicy.getTimeToLive(ticket)`, never the no-argument `getTimeToLive()`: on delegating policies (remember-me) the latter is the default policy's value. The time-to-live is capped by `toMaximumExpirationTime(ticket)` so an update does not restart it. Write with the six-argument `IMap.set(key, value, ttl, unit, maxIdle, unit)`: the four-argument form keeps the map's max-idle, which is the default lifetime of the ticket type (the catalog's storage timeout) and evicts longer-lived tickets.
- The registry does not own `casTicketRegistryHazelcastInstance`; throttling and the Hazelcast monitor share it. Keep public `close()`/`shutdown()` methods and `DisposableBean`/`AutoCloseable` off the registry: Spring infers them as destroy methods of the `@Bean` and a registry refresh would shut the shared instance down. A mocked `HazelcastInstance` returns a `null` config, so a test that verifies `shutdown()` is not called must stub `getConfig()`, or the old code's NPE is swallowed and the test passes anyway.
- No CAS module uses Hazelcast replicated maps; every module opens its maps with `getMap()`. `HazelcastConfigurationFactory.buildMapConfig` always returns a `MapConfig`, and the `cluster.core.replicated`/`async-fillup` settings were removed (they only produced a `ReplicatedMapConfig` nobody opened, leaving the real map on defaults). Replicated maps would not suit the ticket registry or sessions anyway: they have no predicates, indexes, SQL or paging.
- `stream(criteria)` pages over the whole registry (maps in catalog order, keys within a map), not per map. Attribute queries use `Predicates.in("attributes[<digested key>]", values)` combined with `Predicates.or`; never build a `Predicates.sql` string from attribute values (crypto is off by default, so values arrive raw).
- `query` answers from the map of the asked ticket type only: by key for an id (kept only if its document's `principal` matches an asked principal), by the `principal` index for a principal, else the map read a batch at a time.
- Principal lookups (`countSessionsFor`, `getSessionsFor`, `deleteTicketsFor`) go through the `principal` index, which holds the digest of the lower-cased principal id (`digestPrincipalIdentifier`); `getSessionsFor` then keeps the exact principal id. The registry runs no SQL and Hazelcast Jet is off: every query is an `IMap` predicate, aggregation or entry processor, and the `core.enable-jet` setting and the SQL mappings were removed (the `hazelcast-sql` dependency and its native hints are gone too). Bulk removal is `executeOnEntries(new HazelcastTicketDocumentRemovalProcessor(), predicate)` over the maps whose implementation class is authentication-aware, and the count is the processor's `true` results. Counts use `IMap.size()` or `aggregate(Aggregators.count(), predicate)`. Indexes exist only for what is queried: `principal` on authentication-aware ticket maps, `service` on service-aware ones; a new query on another field needs its index added in `CasHazelcastTicketRegistryAutoConfiguration`. Spring's `RuntimeHintsPredicates.reflection().onType(...)` is the check for `registerSerializationHints`, which registers Java serialization as a reflection hint.
- The ticket registry's map configs are part of the `Config` the instance is created with (static config); other modules sharing `casTicketRegistryHazelcastInstance`, such as throttling, still add theirs as dynamic config. A test can tell them apart through `((DynamicConfigurationAwareConfig) instance.getConfig()).getStaticConfig()`. Unbounded `stream()` reads keys and then `getAll` in batches; do not use `IMap.iterator(fetchSize)`, which fetches values one call at a time. A TGT's service tickets are removed with `executeOnKeys` per map (`deleteServiceTickets` override), and a single ticket with `executeOnKey(key, new HazelcastTicketDocumentRemovalProcessor())`: `IMap.remove(key)` returns the whole removed document over the network (for a service ticket that includes its TGT copy), and the processor result is just as atomic for `deleteTicket(...) > 0`. Map proxies are kept per map name by the registry; a test with a mocked `HazelcastInstance` can verify `getMap` runs once per name.
- `HazelcastTicketDocument` is stored with compact serialization (`HazelcastTicketDocumentSerializer`, registered on the ticket registry's `Config` before the instance starts) and is not `Serializable`: fields are `principal` and `service` (both digested like ticket ids when encryption is on), `ticket` (bytes of `SerializationUtils.serialize` of the possibly encoded ticket; read back through `toTicket`) and `attributes`, an array of `HazelcastTicketDocument.toAttributeEntry(name, value)` strings kept only for TGTs and queried with `Predicates.in("attributes[any]", ...)`. Adding a field means changing the serializer; stored entries from older versions are not readable. `hazelcast-sql` is no longer a dependency, so nothing may use Hazelcast SQL or Jet.
- `core.enable-compression` stays: it still compresses what other modules keep with Java serialization (throttling records on the shared ticket registry instance, streamed service definitions); tickets are compact and never compressed.
- Hazelcast map defaults: eviction `NONE` (size eviction silently logs users out), merge `LATEST_UPDATE`. Merge policies that compare per-entry statistics (`LATEST_UPDATE`, `LATEST_ACCESS`, `HIGHER_HITS`, `EXPIRATION_TIME`) need `MapConfig.setPerEntryStatsEnabled(true)`, or the member fails to start; `buildMapConfig` sets it. A config-only test does not catch that; start an instance. Expired TGTs reach `HazelcastTicketRegistry.handleExpiredTicket` through `HazelcastTicketExpirationListener`, a local entry listener with values registered on the TGT map config, so single logout happens once on the owning member; the listener looks the registry up lazily so a refreshed registry is used.
- Hazelcast test members set `tcpip-enabled=false` to stay alone; that only works because `HazelcastConfigurationFactory` turns auto-detection off. With auto-detection on, Hazelcast falls back to multicast and members of different test contexts and Gradle JVMs on a developer machine form one cluster (the VM has no multicast, so it never shows there). A member without a joiner also rejects members that join it ("Incompatible joiners"); a test that needs two members builds both itself with TCP/IP and its own cluster name. Never send a Java lambda as a Hazelcast `Predicate` or processor unless it is `Serializable` and only captures serializable state; evaluate plain `java.util.function.Predicate`s locally.
- `query(criteria)` must honour `principal` (and `id` with it) whatever `decode` says; `decode=false` only changes the form returned. `AbstractMapBasedTicketRegistry` matches the principal on the decoded ticket (stored tickets are `EncodedTicket`s with encryption) and returns the stored one; `BaseTicketRegistryTests.verifyQueryTicketsOfPrincipal` covers it for every registry. `AbstractTicketRegistry.query` (Cassandra, Firestore, Geode, Ignite outside their decoded principal path) runs the interface default on decoded tickets and, for `decode=false` with encryption, returns each re-encoded (`encodeTicket`); `query` must leave out expired tickets in both decode modes, and `EncodedTicket.isExpired()` is always false, so for `decode=false` with encryption a registry filters on its own expiry data, and that data must follow the idle timeout too (a `TimeoutExpirationPolicy` gives no time to live, and the default TGT policy's time to live is its maximum lifetime): map-based registries, Hazelcast and MongoDB decode to check (their entry lifetimes follow the maximum or none), JPA adds `t.expirationTime > :now` and DynamoDB's GSI condition is on `expiration`, both the earliest expiration, Redis relies on its TTL (the idle expiration) and checks keys from the search index or a scan with `EXISTS`. The count is applied after the expiry filter in every registry. `BaseTicketRegistryTests.verifyQueryLeavesOutTicketsThatExpireAfterStoring` (hard timeout) and `verifyQueryLeavesOutTicketsThatExpireWhenIdle` (idle timeout, with counts) hold every registry to it (`DefaultTicketRegistryTests.verifyQueryLeavesOutExpiredTickets` covers tickets stored already expired). DynamoDB's `stream()` keeps items whose `expiration` passed (the cleaner looks for expired tickets there, for single logout), so its GSI queries with and without the expiry condition send only the expression attribute names they use. The `ssoSessions` endpoint removes only the exact user's tickets (per-type `query` by principal plus a `Strings.CS` re-match, `isTicketOf`) and filters what `getSessionsFor` returns too.
- Principal matching, every registry: `countSessionsFor`, `deleteTicketsFor` and `query` by principal match every spelling of the principal id (the unique-principal policy counts and removes through them); `getSessionsFor` hands out TGTs and keeps only the exact principal id (`Strings.CS`, `AbstractTicketRegistry.isTicketIssuedTo`), so the account profile never lists another account's sessions. Registries that index tickets by principal (JPA, MongoDB, DynamoDB, Cassandra, Geode, Ignite, Firestore, Hazelcast, Redis) store and look up `AbstractTicketRegistry.digestPrincipalIdentifier` (digest of the lower-cased id) and re-filter `getSessionsFor` exactly; counting must not go through that re-filter. `BaseTicketRegistryTests.verifyPrincipalSpelledInAnotherCase` holds every registry to it.
- A caller of `query` by principal that hands the tickets or their ids to a user or a client (the OIDC account profile's
  token list) sets `TicketRegistryQueryCriteria.exactPrincipal`, which forces decoding (`isDecode()`) and is checked by
  `criteria.matches(ticket)` (principal, then the criteria `filter`) on the decoded tickets in the default `query` and in
  every registry's override, before the count is applied; without it user `Alice` saw the access and refresh tokens of
  `alice` (security review, 2026-12-25). A registry's principal-index path (folded digest) must still call `matches`.
- `TicketRegistryQueryCriteria.filter` (transient `Predicate`, forces decoding) narrows by what no index holds, such as an
  OAuth token's client: every registry applies it with the principal before `count`, and its query streams, so a caller
  that asks for `count = n` reads only until `n` tickets match (`OAuth20Utils.isActiveTokenLimitReached`). JPA must not
  `setMaxResults` when a filter is given (rows are counted before the filter). A new registry `query` calls `matches`,
  never `matchesPrincipal`, and keeps its read lazy up to the `limit`. A typed query with no id or principal must read
  that type's own storage: falling back to `super.query` streams every table, region or collection of every type
  (Cassandra, Geode, Ignite and Firestore did, one network read per document on Firestore); they now go through
  `AbstractTicketRegistry.isQueryForTicketsOfType`/`queryTicketsOfType` (`GeodeTicketRegistryTests`/`IgniteTicketRegistryTests
  .verifyTypedFilteredQueryReadsOnlyThatType` check with a spy that `stream` is never called). Cassandra, Geode and
  Ignite stream lazily and stop reading at the count; Firestore reads the type's documents with one query (no paging)
  and only decoding stops early. Tickets of other types sharing a table or region are read and dropped by prefix. Callers that only
  count or remove leave it off; admin callers that list (the `ssoSessions` endpoint, the MCP OAuth tools) re-filter with
  `Strings.CS` themselves, and `oauthTokens?username=` sets `exactPrincipal` too.
- A TST whose id a caller can name or compute must not be loaded or deleted by a feature keyed by a client-chosen id unless it carries that feature's marker: the delegated-authentication callback (`delegatedclientid`) accepts only TSTs with `delegatedAuthenticationRequest`, Spring Session on the ticket registry (`SESSION` cookie) only those with `httpSession`, `TicketRegistryCasSessionStore` (distributed session cookie of delegation, OAuth and the SAML2 IdP) only those with `casSessionStore` and never creates a session under the id the cookie names, a delegated SAML2 `LogoutResponse` deletes only the ticket holding its `DelegatedAuthenticationClientLogoutRequest`, and the Duo Universal Prompt accepts a returned `state` only for its own ticket (`DuoSecurityAuthenticationService` and `duoProviderId` properties, id `TST-` + state). `TicketRegistry.getTicket(id, type)` checks only the type. Markers are string properties so the stateless TST compactor keeps them.
- `TicketRegistry.query` reads every ticket of the asked type by default, so no registry answers it with nothing; a registry that can narrow by type (Redis, JPA, MongoDB, DynamoDB, Hazelcast, Cassandra, Geode, Ignite, Firestore,
  in-memory) overrides it. Look up tickets of one type, such as Spring sessions (`TransientSessionTicket`), through `query`, never through `getTickets(predicate)`, which reads every ticket.
- Every registry that encrypts tickets compresses before encrypting: `AbstractTicketRegistry.serializeAndEncodeTicket` deflates (zlib, `Deflater.DEFAULT_COMPRESSION`) the JDK-serialized ticket, and `decodeAndDeserialize` inflates unless the decrypted bytes start with the serialization magic `0xACED` (tickets encrypted by earlier versions). Hot-path compression uses `CompressionUtils.deflate(bytes, level, raw)` with the default level; the two-argument `deflate(bytes, raw)` is level 9.

## Redis ticket registry

- The registry must stay fast and lean with millions of tickets: no whole-keyspace work on a request path, no collection of every key in memory (no `distinct()` over a scan), bulk reads and removals in batches of 1,000, counts without reading tickets.
- Module tests run through `testRedis`; the plain `test` task is disabled and filters never fail on no match. Every test in a `BaseTicketRegistryTests` subclass is a `@RepeatedTest` (its `@BeforeEach` takes a `RepetitionInfo`). The search index only works in database 0; test classes on other databases turn search off.
- Ticket hash `CAS_TICKET:<prefix>:<RedisKeyGenerator.digest(id)>` (URL-safe Base64 SHA-256, 43 chars, always, crypto or not: keys stay <= 61 bytes so the per-principal sorted sets keep members under the 64-byte `zset-max-listpack-value` and stay listpack, ~120 B vs ~930 B for one member; the local cache key is that digest; `digestIdentifier` is overridden to the same digest with crypto and identity without, for principals, services and attribute tags) (`RedisTicketDocument`, Lombok `@Value`): `body` bytes are `deflate(JSON)` with `type` = ticket class, or, with encryption, `serializeAndEncodeTicket(ticket)` as is (no `type`); `prefix`, `service` and `attributes` only when the search index is available, `attributes` only for TGTs. Written with raw `HSET` of `toHash()` (an `IdentityHashMap`: Error Prone rejects array-keyed hash maps) plus, for updates only, `HDEL` of absent fields that can differ (a new ticket sends no `HDEL`); read with `HMGET body type` (`toTicket`, which skips an unreadable ticket with a warning). No `RedisKeyValueAdapter`/`MappingRedisConverter`; tickets written by older versions are not read.
- Writes, removals and logouts go through `executeBatch`: Lettuce async commands on `connection.getNativeConnection()`, awaited together (one round trip). Bulk reads over 100 keys pass `dedicated=true` to borrow a pooled connection so large replies never queue on the shared one. `executePipelined` cannot read `HGETALL`/`HMGET` replies (it decodes them with the template's LZ4/JDK serializers); never nest it.
- Every ticket key goes into `CAS_PRINCIPAL_TICKETS:<principal key>` and every TGT key into the sessions set `CAS_PRINCIPAL:<principal key>`: sorted sets of raw ticket keys scored by expiry, written by `addToExpiringSet` (`ZADD`, prune expired, `EXPIREAT NX` then `GT`; `GT` alone never sets a TTL). The principal key is `toPrincipalKey` = digest of the lower-cased principal (principals match ignoring case). `deleteTicketsFor` pages the index 1,000 at a time; `query` by principal and type, `getSessionsFor` (`ZRANGE BYSCORE LIMIT`) and `countSessionsFor` (`ZCOUNT`, read-only) read these sets. Removing, counting and `query` match every spelling of the principal, but `getSessionsFor` keeps only sessions of the exact principal id (`Strings.CS`), as the default registry does: it hands out TGTs, and the account profile lists them, so a case-insensitive match discloses another account's sessions (security review, 2026-12-05). Every live session is kept whatever the service tracking policy. All removals go through `deleteTickets(toDelete, principalKey)`; only `deleteSingleTicket(String)` (no read) leaves the index entry to expire.
- Cache invalidations for other nodes are one `PUBLISH` inside the batch (`RedisTicketRegistryMessagePublisher.toInvalidationMessage(cacheKeys)`); adding a ticket publishes nothing; when its `HSET` added fewer fields than it wrote (`toCount(replies) < hash.size()`, a re-added id), a second batch sends `HDEL` of the absent fields and the `PUBLISH`.
- Expiry: the policy a delegating policy (remember-me) hands the ticket to is resolved first (`resolveExpirationPolicy`, as `JpaTicketEntityFactory` does; without it a regular session lived 8 h, or 50 years with the timeout policy, and `countSessionsFor` counted it), then idle expiration for `IdleExpirationPolicy`, otherwise `getTimeToLive(ticket)` from now, capped by `toMaximumExpirationTime(ticket)`. Because Redis drops a key at that expiration, `stream(criteria)` returns nothing when `expiringBefore` is not after now (the cleaner's expiry-candidate runs); a later instant falls back to reading every ticket.
- Search index `RedisTicketDocumentTagIndex`: TAG fields only, separator `\u001F` (service ids and DNs contain commas): `prefix` and `service` case-sensitive, `attributes` case-insensitive with one `name=value` tag per value, only for `SEARCHABLE_ATTRIBUTE_NAMES` (`sid`, `sessionindex`: delegated single logout; indexing every attribute measured 3x the session memory), and `getSessionsWithAttributes` searches only when every queried name is one of them, else `super` reads every session; digested with encryption. Query `@field:{a | b}` with every non-alphanumeric escaped (`toTagQuery`). Changing the schema needs a new index name and `dropIndex(<old name>)` at startup. Lookups are `FT.AGGREGATE ... LOAD __key WITHCURSOR COUNT 1000` (one-minute max idle; RediSearch caps cursors per index), then `readTickets`; close the stream. `query` by type without a principal takes its keys from `@prefix:{type}` (`keysOfType`), falling back to `SCAN MATCH` without search. With `decode=false` (the `ticketRegistry` actuator) `query` returns ticket keys: by type from the search index or a scan, `EXISTS` per batch (a key past its TTL counts as gone while the index may still list it), then `count`; by principal from the principal's ticket index (prefix-filtered, `EXISTS` per batch to drop members left by `deleteSingleTicket(String)`, then `count`); with an id and a principal the id's key is returned only if it exists and is a live member of that principal's index (`ZSCORE`).
- Counts: all tickets from `RedisModulesOperations.countDocuments` (`FT.INFO num_docs`, constant time, dispatched through Lettuce since 7.8 has no `ftInfo`; RESP2 list or RESP3 map; implement `ProtocolKeyword` as an anonymous class, not an enum, which trips deprecation lint); per type and per service through `FT.SEARCH ... LIMIT 0 0`; `countTicketsByType` counts each catalog prefix that way. Without search, counts scan with `COUNT 10000`.
- The 2M-ticket benchmark of `deleteTicketsFor` (about 4 ms per user, independent of registry size) is written up in the release notes; it was a temporary test, gated by an environment variable since Gradle does not forward `-D` system properties to test JVMs.
- Locks on tickets (`casTicketRegistryLockRepository`) are taken under `RedisKeyGenerator.digest(lockKey)`: Spring
  Integration's `RedisLockRegistry` stores `cas-RedisLockRegistry:<key>` as given, and every key is a ticket id (TGT, PGT,
  ST, and each ticket the cleaner removes), which would otherwise sit in Redis in clear while held (`RedisTicketRegistryLockRepositoryTests`). Scenarios:
  `redis-ticket-registry-loadbalanced` (two nodes, `plain`/`encrypted` variations, per-user session list and index),
  `redis-ticket-service-registry` (1,100 TGTs of one user, listing and removal past one read batch),
  `redis-ticket-registry-idle-timeout` (idle, remember-me and maximum-lifetime TTLs), `authn-policy-unique` and
  `delegated-login-saml2-slo-idp-backchannel` (each with `default` and `redis` variations).
