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
  login-flow interceptor keys those steps by the principal of the flow execution the request resumes
  (`InProgressLoginFlowAuthentication`), and an execution that does not restore keeps the parameter, since the flow
  refuses it before checking any credential.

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
