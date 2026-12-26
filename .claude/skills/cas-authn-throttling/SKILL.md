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
  (`admin;`, `mcp;`) carry the attempted user in `attemptedUsername`, never `username`, which stores index for unlocking.

## Store implementations

- The Redis throttle store indexes records by username and by address in sorted sets (`CasThrottleRecordIndex:*`; plain
  sets under the former `CasThrottleIndex:` prefix are left to expire) scored by the longest time a record written now
  can live: only records that failed or were locked are indexed (reserving an attempt is not; successful sign-ins give
  their reservation back), each write drops members whose score passed, `remove`, `removeAll` and a give-back that
  deletes the record `ZREM` the key, and `find` drops members whose record expired. An index set that is only `SADD`ed
  and re-`EXPIRE`d on every write never shrinks while its address keeps failing.
- Every throttle store keeps `lastReservation` (when the newest pending attempt was reserved) next to `pending`, and
  treats `pending` as 0 once `lastReservation + failure range <= now` (`ThrottledSubmissionsStore.getPending`; the Redis
  Lua scripts and the Mongo update pipelines repeat that test, a missing `lastReservation` counting as stale), so attempts
  of a crashed request or a lost node stop capping the key. Reserve and record-failure compare against the attempt's own
  time (tests date attempts ahead), give-back against the clock. A new store must do the same; the shared store contract
  (`StoreContract.verifyAbandonedReservations`) checks it, including a window reopened by a later failure.
