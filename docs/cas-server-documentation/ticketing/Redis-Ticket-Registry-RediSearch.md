---
layout: default
title: CAS - Redis Ticket Registry - Indexing & Search
category: Ticketing
---

{% include variables.html %}

# Redis Ticket Registry - Indexing & Search

For better performance, it's best for the Redis server deployment to turn up and enable [RediSearch](https://github.com/RediSearch/RediSearch).
RediSearch is a Redis module that enables querying, secondary indexing, and full-text search for Redis. These features allow CAS
to build particular indexes for ticket documents for faster querying and search operations. In certain cases, this would
significantly improve the performance of *lookup* operations.

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-redis-modules" %}

The index, `RedisTicketDocumentTagIndex`, covers the ticket keys and holds three fields, each indexed as an exact-match tag:

| Field        | Matched                    | Used by                                                                          |
|--------------|----------------------------|----------------------------------------------------------------------------------|
| `prefix`     | Exactly                    | Counting sessions and service tickets, such as for the health indicator.         |
| `service`    | Exactly                    | Finding and counting the tickets issued for a service, such as for token limits. |
| `attributes` | Whole value, ignoring case | Finding the single sign-on sessions of a delegated single logout request.        |

Each attribute value is a tag of its own, of the form `name=value`, so a lookup matches whole values only. Only
ticket-granting tickets carry attributes, since only single sign-on sessions are looked up by attribute; service tickets
and tokens do not repeat them. Of those, the index holds only the session identifiers that
[delegated authentication](../integration/Delegate-Authentication.html) providers send when they log a user out:
`sid` from OpenID Connect providers and `sessionindex` from SAML2 identity providers. Indexing every attribute made each
session several times larger in Redis for lookups nothing else makes; looking sessions up by any other attribute reads
every session, as it does without the search index. When tickets
are encrypted, the service and the attribute names and values are stored digested. Counts are answered by the index alone,
and lookups read only the fields needed to rebuild each ticket, a thousand matches at a time through a search cursor.

CAS creates the index at startup when it is missing. An index left by an earlier CAS version under the name
`RedisTicketDocumentIndex` is dropped at the same time, without removing any ticket, and Redis indexes the existing
tickets again in the background; lookups and counts may miss tickets until that first pass completes.

