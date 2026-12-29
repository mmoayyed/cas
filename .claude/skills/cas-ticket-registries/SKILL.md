---
name: cas-ticket-registries
description: "Review and change ticket registries: stateless (compact tickets), queue-backed (Kafka, AMQP, Pulsar, GCP Pub/Sub), JPA (locking, MySQL/Postgres specifics, streams), Hazelcast, Redis (per-principal index, batches, storage format, search index), and multi-node scenario checks. Use when touching support/cas-server-support-*-ticket-registry or ticket compactors."
---

# Ticket registries

## Reference files

Read the file for the area you touch before changing or reviewing it; its rules are as binding as the ones here.

- [`references/stateless.md`](references/stateless.md): the stateless ticket registry: ticket ids, `CompactTicketCodec`
  and the ticket compactors.
- [`references/queue-backed.md`](references/queue-backed.md): queue-backed registries (Kafka, AMQP, Pulsar, GCP
  Pub/Sub).
- [`references/jpa.md`](references/jpa.md): the JPA ticket registry.
- [`references/hazelcast.md`](references/hazelcast.md): the Hazelcast ticket registry and the instance it shares with
  other modules.
- [`references/redis.md`](references/redis.md): the Redis ticket registry.

## What a ticket-granting ticket carries

- `AuthenticationAwareTicket.getAuthentication()` is `@Nullable` (a service ticket read back without its ticket-granting
  ticket, for instance): registry-wide filters check `aat.getAuthentication() != null` before reading its principal, as
  `AbstractTicketRegistry.deleteTicketsFor` and `isTicketIssuedTo` do. Never null-check it with `instanceof
  Authentication`: Error Prone flags an `instanceof` of the declared type (`BadInstanceof`), and `-Werror` fails the
  build of every module.

- The ticket's authentication keeps its credentials, and registries that store tickets with Java serialization or Kryo
  ignore JSON annotations, so `DefaultTicketGrantingTicketFactory` clears every credential's secret
  (`Credential.clearSecrets()`: passwords, one-time codes, login tokens, SPNEGO tokens) before it builds the ticket. A
  registry or compactor that rebuilds a ticket (`TicketGrantingTicketCompactor.expand`) goes through the factory too;
  never build a `TicketGrantingTicketImpl` from an authentication elsewhere. In a ticket-granting ticket the ClearPass
  `credential` authentication attribute is the one place a password stays, by design; a transient ticket that stores a
  sign-in in progress (the Duo Security universal prompt kept in the ticket registry) still carries the flow state with
  the submitted password until the callback (see AGENTS.md, security-sensitive change discipline).

## Registry tests and two-node scenarios

- Tests in classes extending `BaseTicketRegistryTests` must be `@RepeatedTest`, never `@Test`: its `@BeforeEach` takes
  a `RepetitionInfo`.
- Two-node scenarios for any ticket registry call `cas.verifyTicketRegistryAcrossNodes()` (in `cas.js`): ST from node 1
  validates once on node 2, SSO is honored across nodes, and logout on node 2 ends the session on node 1 even when the old
  TGC is replayed. `pulsar-ticket-registry`, `kafka-ticket-registry`, `jpa-ticket-registry-loadbalanced` and
  `mongodb-ticket-registry-loadbalanced` are only that call plus `script.json` (`amqp-ticket-registry` adds its SAML2 login after it);
  the helper needs `cas.service-registry.core.init-from-json=true`, httpbin from the `bootstrapScript`, and a per-instance
  `cas.server.name`; give a new registry the same shape rather than a bespoke script.
