---
layout: default
title: CAS - Redis Ticket Registry
category: Ticketing
---

{% include variables.html %}

# Redis Ticket Registry

Redis integration is enabled by including the following dependency in the WAR overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-redis-ticket-registry" %}

This registry stores tickets in one or more [Redis](https://redis.io/) instances. CAS presents and uses Redis as a
key/value store that accepts `String` keys and CAS ticket documents as values. Each key starts with `CAS_TICKET:`, followed
by the ticket type and the URL-safe Base64 SHA-256 digest of the ticket identifier, so that keys stay short and ticket
identifiers do not appear in Redis, whether tickets are encrypted or not.

Each ticket is a hash whose `body` field holds the ticket as bytes: the compressed JSON of the ticket, with its class in
the `type` field, or, when tickets are encrypted, the signed and encrypted ticket, which is compressed before it is encrypted.
The `prefix`, `service` and `attributes` fields are only written when the [search index](Redis-Ticket-Registry-RediSearch.html)
is available, and `attributes` only for ticket-granting tickets that carry a session identifier of a delegated single
logout. Reading a ticket fetches only its `body` and `type`.

The Redis ticket registry supports Redis Sentinel, which provides high availability for Redis. In 
practical terms this means that using Sentinel you can create a Redis deployment that resists 
without human intervention to certain kind of failures. Redis Sentinel also provides other 
collateral tasks such as monitoring, notifications and acts as a configuration provider for clients.

## Configuration

{% include_cached casproperties.html properties="cas.ticket.registry.redis" %}
  
## Indexing & Search

See [this guide](Redis-Ticket-Registry-RediSearch.html) for more information.

## Caching & Messaging

The Redis ticket registry layers an in-memory cache on top of Redis to assist with performance, particularly
when it comes to fetching ticket objects from Redis using `SCAN` or `KEYS` operations that execute pattern matching.
This cache is specific and isolated to the CAS server node's memory, and is able to clean up after itself with a dedicated
expiration policy that is constructed off of the ticket's expiration policy. A ticket is kept in the cache for no longer
than 30 seconds, or less if the ticket expires sooner. Each cache inside an individual CAS server node is told about ticket
changes made by other CAS server nodes via a message-based mechanism backed by Redis itself, and drops its copy of a ticket
that has changed. Note that you can always entirely disable the caching mechanism by forcing its maximum capacity to be at zero
via dedicated CAS settings.

{% include_cached casproperties.html properties="cas.ticket.registry.redis.cache" %}

### Actuator Endpoints

The following endpoints are provided by CAS:

{% include_cached actuators.html endpoints="redisTicketsCache" %}
  
### Design & Performance

The Redis ticket registry treats Redis as the shared source of truth for CAS tickets, while each 
CAS node may keep a local in-memory cache as a first-level optimization. The local cache is per-node 
and is intended to reduce Redis reads and ticket deserialization for hot tickets. It should not be 
treated as authoritative. Ticket lookups may be served from the local cache, but ticket lifecycle 
operations still need to keep Redis and all node-local caches coherent.

Cache keys are derived from the Redis ticket key format, not from the clear ticket id. Ticket
identifiers are always digested before being used in Redis keys, and principal identifiers are digested as well when
registry cryptography is enabled, so the local cache key for a ticket is also the digested form. Any cache invalidation mechanism must use the same canonical 
cache key that the registry uses for reads and writes. Invalidating by the clear ticket id will miss 
encrypted/digested cache entries and can leave stale tickets alive on other nodes.

Cluster cache coherence is handled through Redis-backed pub/sub messages. When one CAS node adds, 
updates, deletes, or clears tickets, it publishes a notification. Other CAS nodes receive that 
notification and invalidate their local cache; the ticket is read from Redis again when it is next needed. 
Nodes ignore their own messages because the local registry operation has already updated the local cache 
directly. Notifications never carry the ticket object; they only carry enough information to identify the 
local cache entry, such as the Redis key or derived cache key. Tickets therefore do not travel over the 
pub/sub channel, unencrypted or otherwise, and a change does not cost every node a deserialization.

Pub/sub messages are not delivered again to a node that missed them while disconnected, which is why 
cached tickets are only kept for a short time. A ticket read from Redis while another node announces a 
change to it is not kept either, so a session ended on one node is not kept alive by the cache of another.

From a performance perspective, the important distinction is between operations that need 
the ticket body and operations that only need to remove state. Delete messages should avoid 
materializing the ticket when the registry already knows the Redis key being removed. Bulk user/session 
deletion paths are especially sensitive: scanning Redis, fetching each ticket, deserializing it, 
and decrypting it just to publish a cache invalidation can be very expensive. For this reason, the registry 
keeps a per-user index of ticket keys, a sorted set under `CAS_PRINCIPAL_TICKETS:` scored by each ticket's 
expiration and updated in the same batch that writes the ticket. Removing all tickets of a user 
reads that index, unlinks the listed keys in batches, invalidates the local cache by canonical key and 
announces each batch to other nodes in a single notification, so its cost depends on that user's tickets and not on the size of 
the registry. The index expires with the user's longest-lived ticket, and entries of expired tickets are 
dropped as new tickets are written. The user's single sign-on sessions are kept the same way, in a sorted set of the user's
ticket-granting tickets under `CAS_PRINCIPAL:`: every active session is listed, whatever the service tracking policy, the set
lasts as long as the user's longest session, and counting the user's sessions reads it without changing it. Ticket keys
are kept short so that both sets stay in the compact encoding Redis uses only while every member is at most 64 bytes long;
in a measurement, a user's set with a single entry took about 930 bytes in the larger encoding and about 120 in the
compact one.

There are several operational caveats. Redis pub/sub is not durable; a node that is down, 
disconnected, or misconfigured when a message is published can miss the notification and retain 
stale local cache entries until expiration or manual cache clearing. CAS node queue identifiers 
must be unique per node, or left unset so they are generated uniquely; if multiple nodes share 
the same identifier, they may incorrectly treat each other’s notifications as self-published messages and 
ignore them. Administrative logout cannot remove a user’s browser cookie directly, so correctness depends 
on the server-side ticket deletion being authoritative across Redis and all local caches. For highly 
conservative deployments, disabling the local cache or setting its size to zero trades performance 
for simpler consistency semantics.

## Eviction Policy

Redis manages the internal eviction policy of cached objects via its time-alive settings.
A ticket whose expiration policy expires idle tickets is removed by Redis at its idle expiration; any other ticket
is removed once its `timeToLive` has passed since it was last written. Either way, Redis removes the ticket no later
than the maximum expiration time its policy allows, such as the hard limit of a ticket-granting ticket, so that tickets
of users who stay active or tickets that keep being updated do not outlive their policy. Policies that delegate by ticket,
such as remember-me, apply the policy chosen for each ticket.

Each ticket write, removal and logout is sent to Redis as one batch of commands that costs a single round trip,
together with the notification that tells other CAS nodes to drop their cached copy; a newly added ticket needs no
such notification. When native connection sharing is on, which is the default when the connection pool is disabled,
these batches use the shared connection and do not take connections from the pool.

Operations that go over many tickets read them a thousand at a time: listing tickets, as the ticket registry cleaner
and the ticket registry endpoints do, fetching a user's sessions, and decoded ticket queries each fetch a thousand tickets
per round trip over a dedicated connection, so that requests sharing the connection are not held up behind large replies,
take copies from the local cache when it has them, and do not add what they read to the cache. Removing all tickets of a
user reads that user's index a thousand entries at a time, and removing all tickets of the registry unlinks them a thousand
keys at a time.
Ticket queries for one type of ticket, such as listing all access tokens, take the keys of that type from the search
index when it is available, and otherwise scan the keyspace for them.
Counting sessions and service tickets, as the health indicator does, and counting the tickets of a service, as limits on
the number of access and refresh tokens do for each token issued, go through the search index when it is available;
without it, the first two walk the keyspace ten thousand keys per scan call and the last reads every ticket. Counting all
tickets reads the number of documents the search index keeps, which takes constant time however many tickets the registry
holds.

Since Redis removes tickets once they expire, the [ticket registry cleaner](Ticket-Registry-Cleaner.html) finds no ticket
whose expiration has passed and reads nothing on most of its runs; only its periodic pass over every ticket, which catches
tickets that expire for other reasons, reads the whole registry. Deployments that do not need the cleaner to signal the
expiration of sessions may turn its schedule off to avoid that pass.

Redis removes expired keys in two ways. Passive expiration happens when CAS accesses a 
key and Redis notices that its TTL has elapsed; the key is deleted before the command proceeds. 
Active expiration runs periodically in the background: Redis samples keys that have TTLs, deletes 
the ones that are already expired, and repeats this work within a CPU-time budget. This means 
expired keys are usually removed quickly, but deletion is not a continuous full scan of the keyspace.

## Ticket Registry Locking

This ticket registry implementation automatically supports [distributed locking](../ticketing/Ticket-Registry-Locking.html).
The schemas and structures that track locking operations should be automatically created by CAS using
[Spring Integration](https://spring.io/projects/spring-integration) Redis support.
