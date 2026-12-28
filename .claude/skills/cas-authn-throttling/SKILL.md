---
name: cas-authn-throttling
description: "Authentication throttling (support/cas-server-support-throttle*): the default throttle, failure and capacity throttling, Bucket4j, ThrottledSubmissionsStore backends (in-memory, Hazelcast, JDBC, MongoDB, Redis), records, locks and unlocking, the store contract tests. Use when touching throttling, a throttle store or code that counts failed logins."
---

# Authentication throttling

Where throttling meets other areas: admin logins and the `throttles` actuator endpoint (`cas-actuators`), Heimdall's
throttled request filter (`cas-heimdall-authzen`), the SAML2 IdP ECP endpoint (`cas-saml`), the LDAP lock receiver
(`cas-ldap`), the MCP throttle tools (`cas-mcp-server`), Palantir's throttle views (`cas-palantir`), scenarios that vary
the client address (`cas-puppeteer-scenarios`) and the Hazelcast instance it shares with the ticket registry
(`cas-ticket-registries`). How CAS resolves the client address is in AGENTS.md.

## Throttle and stores

- Authentication throttling: failure throttling needs both the threshold and its range (a half configuration fails
  startup), capacity throttling runs without it, and side effects of a throttle (receivers such as the LDAP lock) run
  after the throttle is stored, once per failure that turns into a throttle. Bucket4j buckets are thread-safe; never
  wrap consumption in a shared lock, and keep a bucket at least as long as a blocking wait can owe it tokens. Every
  throttle backend (in-memory, Hazelcast, JDBC, MongoDB, Redis) is a `ThrottledSubmissionsStore` behind the one default
  throttle, so locks, unlocking and the LDAP receiver work the same everywhere; add a store, never a throttle subclass,
  and never read the audit trail to throttle. A store's auto-configuration runs `before = CasThrottlingAutoConfiguration`
  and steps aside with `@ConditionalOnMissingBean(name = ThrottledSubmissionsStore.BEAN_NAME)`, and its tests extend
  `BaseThrottledSubmissionHandlerInterceptorAdapterTests`, whose `verifyStoreContract` holds it to the same results
  as every other store. The throttle asks a store to lock only a record whose expiration is null
  (never locked since its last failure): a closed lock is not renewed while its failure window keeps refusing, and a
  zero lock window then costs one write per window, not one per refused request. Records of a client address alone
  (`admin;`, `mcp;`) carry the attempted user in `attemptedUsername`, never `username`, which stores index for unlocking. A
  throttle that keys a request by a username must not trust a `username` parameter on later steps of a sign-in: the
  login-flow interceptor keys those steps by the account of the flow execution the request resumes
  (`InProgressLoginFlowAuthentication`), and an execution that does not restore keeps the parameter, since the flow
  refuses it before checking any credential. The account is, in order: what a `LoginFlowStepUsernameResolver` of the
  throttling plan names for the paused state (a feature whose user names an account before proving anything registers
  one; passwordless names its selected account at the token form only), else the id of the `UsernamePasswordCredential`
  of the conversation's authentication, normalized and run through the plan's username resolvers exactly like the
  parameter (so MFA failures land on the password's keys when the principal id differs from what was typed), else the
  principal id. A step keyed by the typed username also reserves, counts and is refused under the principal's keys
  (`<addr>;principal`, `account;principal`; `getStepPrincipalUsername`, only when the folded names differ), or aliases
  mapped to one principal by a directory each get a threshold of second-factor guesses. That principal is the one the
  handler result of the submitted password credential established (matched by the credential or its metadata, since
  handlers check a transformed copy), never `authentication.getPrincipal()`: surrogate authentication replaces that with
  the impersonated user, whose keys an impersonator would otherwise lock and clear. No matching result, no principal keys. A step's success clears its keys when the authenticated usernames include that key or the flow's
  principal (MFA events name the principal, not the typed username). Test authentications from
  `CoreAuthenticationTestUtils.getAuthentication` always carry a `casuser` password credential, so step tests build
  their authentication with `DefaultAuthenticationBuilder`. Password reset security questions are such a step: their
  resolver names the reset account at `STATE_ID_SECURITY_QUESTIONS_VIEW`, and `VerifySecurityQuestionsAction` marks wrong
  answers with `markFailedUsernames` plus `markAuthenticationFailure` (the error view answers 200) and right ones with
  `markAuthenticationSuccess`; an account without questions (none of none answered) is refused with neither mark, since
  the chaining password management service turns a backend failure into no questions. The login flow executor also
  serves the reset flow at `/pswdreset`, so the throttle treats `ThrottledRequestFilter.isLoginFlowExecutorRequest` paths
  (login and pswdreset) as login flow; `isLoginFlowRequest`
  stays login-only because HTTP Basic credentials start only the login flow. Delegated discovery and GUA prove nothing at
  CAS before the login form, which binds the `username` parameter it is keyed on.
- The throttle and `CasWebflowSecurityContextRepository` (login executor first, with the request set as
  `ExternalContextHolder`) restore client-side executions through `ClientFlowExecutionRepository#getFlowExecutionAheadOfFlow`,
  which keeps the decoded state in a per-repository request attribute: other readers ahead of the flow reuse it, and
  the flow's own `getFlowExecution` of the same key string and tenant takes it once (any `getFlowExecution` removes it).
  The flow then mutates the objects the readers saw, so they must only read the execution. Session-bound executions
  (Spring's `DefaultFlowExecutionRepository`) are still restored by each reader.

## Store implementations

- The Redis throttle store indexes records by username and by address in sorted sets (`CasThrottleRecordIndex:*`; plain
  sets under the former `CasThrottleIndex:` prefix are left to expire) scored by the longest time a record written now
  can live: only records that failed or were locked are indexed (reserving an attempt is not; successful sign-ins give
  their reservation back), each write drops members whose score passed, `remove`, `removeAll` and a give-back that
  deletes the record `ZREM` the key, and `find` drops members whose record expired. An index set that is only `SADD`ed
  and re-`EXPIRE`d on every write never shrinks while its address keeps failing.
- Every throttle store counts attempts in progress in two buckets of the reservation timeout
  (`cas.authn.throttle.failure.reservation-timeout`, PT1M; buckets are epoch-aligned multiples of it, so every node and
  store agrees on them by arithmetic): `pending` is the total, `previousPending` the part counted in the bucket before
  `reservationBucket` (the start of the current one). A reservation first rolls the buckets to its own time (one bucket
  on: the current part becomes the previous part and the old previous part is dropped; further on: both dropped) and
  counts in the current bucket; a give-back or a failure settles the attempt in the bucket of its reservation time (the
  reserved attempt's `value`, passed as `recordFailure(failure, reservedAt)`), or nowhere once that bucket is gone; pending
  at time t is `ThrottledSubmissionsStore.getPending` (whole total in the current bucket, total minus previous one bucket
  on, 0 later). So a leaked count stops counting within two timeouts even while the key keeps getting attempts, and an
  attempt in flight counts for at least one. The Redis Lua scripts (`PENDING_FUNCTIONS`) and the Mongo update pipelines
  (`rolled`/`settled` expressions, `$floor($toLong(date) / timeout)` for bucket indexes) repeat the same rules; records
  live at least until `reservationBucket + 2 * timeout` while `pending > 0` (TTL, Caffeine expiry, JPA/Mongo `release`).
  Reserve and record-failure compare against the attempt's own time (tests date attempts ahead), give-back against the
  clock only to decide whether to remove the record. A new store must do the same; the shared store contract
  (`StoreContract.verifyAbandonedReservations`) checks it, including steady traffic past a leaked count and a failure
  settled in the bucket before.
