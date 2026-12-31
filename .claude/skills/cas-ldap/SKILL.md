---
name: cas-ldap
description: "Review and change LDAP integration: LdapUtils, connection factories and pools, search result handling, password transport, fail-open authorization, logging of directory data. Use when touching LDAP authentication, attribute repositories, password management or any LDAP-backed module."
---

# LDAP

## LDAP review discipline

- Start at the shared seam. `LdapUtils` builds connection configs, filters, authenticators, DN/entry resolvers
  and person-attribute DAOs for every LDAP-backed feature; `LdapConnectionFactory` wraps every search, modify,
  add, delete and password-modify. Findings there generalize; findings in one feature module usually do not.
- Follow the whole flow: property model -> `LdapUtils` construction -> auto-configuration bean -> the calling
  repository or handler -> the webflow/endpoint boundary that consumes the result. Most real defects live in
  the mismatch between two of those layers, not inside one class.
- Search results are a trust boundary. Check the LDAP result code, not just whether an entry came back, and
  check what happens on truncation (server size/time/admin limits), on referral or continuation references,
  and on multi-valued attributes that directories return in ranges.
- Connection factories are pooled and stateful. Confirm they are created once as beans, that a pool used for
  user binds is passivated back to its original bind state, and that maps of factories are keyed by something
  that actually distinguishes two configurations.
- For any code that reads or writes a password, verify the transport requirement against the current RFC text
  and confirm the guard is enforcement rather than a log line; read the boolean carefully for inverted sense.
- Treat a fail-open authorization branch as critical regardless of how it is reached. Trace the default value
  of every property the branch depends on, including Spring Boot defaults CAS does not override.
- Watch for values that are written by one path and compared by another, and for filter/template parameters
  that are silently ignored when the operator's template does not reference them.
- A pooled connection is reset by the passivator after each use, and those the pool opens ahead of time also right after
  they open, so it must bind the way the connection was opened (the SASL mechanism, not a simple bind). A refused reset
  closes the connection: a fail-fast pool with a minimum size does not start, any other silently opens a new connection
  each time, logged only at `DEBUG`; count connections on the server. The exception is a reset to anonymous: a server makes
  the session anonymous as soon as a bind arrives, even one it refuses, so any answer counts as success. Only
  authentication pools (`AbstractLdapAuthenticationProperties`) carry user binds; do not repeat a SASL bind on the others,
  since Samba refuses one on a signed or sealed connection. Direct bind and Active Directory without bind credentials and SASL read
  the user's entry on the connection the user signed in on (ldaptive's `SearchEntryResolver` without a connection factory
  does that too, but skips the entry and search result handlers, and refuses a null factory). OpenLDAP
  (`slapd` with `libsasl2-modules`, `password-hash {CLEARTEXT}`) accepts SCRAM, DIGEST-MD5 and CRAM-MD5 for such checks;
  UnboundID's in-memory server does not offer SCRAM.
- Secrets and directory internals must not reach logs or released attributes: password-reset answers, bind
  credentials, diagnostic messages and matched DNs all deserve a second look.
- Anything that writes a lock into the directory can be triggered by an anonymous caller who knows a username (the
  throttle's LDAP receiver locks once failures turn into a throttle). Default to a lock the directory lifts by itself
  (`pwdAccountLockedTime` set to the current generalized time, lifted after the policy's lockout duration), never to a
  permanent value such as `000001010000Z`, which stays opt-in.
- Active Directory times such as `accountExpires` count 100-nanosecond intervals from 1601-01-01 **UTC**: compare
  `Instant`s and never involve the server's time zone. Test such code with JUnit Pioneer's `@DefaultTimeZone` on
  both sides of UTC, since build machines run in UTC and hide the difference. Its lock only keeps out tests that declare
  the zone too: a test in the same run whose result depends on the default zone needs `@ReadsDefaultTimeZone`.
- Active Directory `logonHours` is 21 bytes, one bit per hour of the week from Sunday midnight UTC, lowest bit of each
  byte first, which is what `BitSet.valueOf(bytes)` reads. Never log an `LdapEntry` itself: it prints every attribute value;
  log its DN.
