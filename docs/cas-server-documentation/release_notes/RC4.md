---
layout: default
title: CAS - 8.1.0-RC4 Release Notes
category: Planning
release:
  line: 8.1.0 development
  summary: >-
    The fourth release candidate is in progress. This page fills in as changes land on the development branch.
  facts:
    - label: Requires
      value: JDK 25
      url: ../planning/Installation-Requirements.html
    - value: "572"
      suffix: browser test scenarios
      url: ../../developer/Test-Process.html
---

{% include variables.html %}

{% include release-digest.html %}

## New & Noteworthy

The following items are new improvements and enhancements presented in this release.

### OpenRewrite Recipes
{: data-area="operations"}

CAS continues to produce and publish [OpenRewrite](https://docs.openrewrite.org/) recipes that allow the project to upgrade installations
in place from one version to the next. [See this guide](../installation/OpenRewrite-Upgrade-Recipes.html) to learn more.

### Graal VM Native Images
{: data-area="operations"}

A CAS server installation and deployment process can be tuned to build and run
as a [Graal VM native image](../installation/GraalVM-NativeImage-Installation.html). We continue to polish native runtime hints.
The collection of end-to-end [browser tests based on Puppeteer](../../developer/Test-Process.html) have selectively switched
to build and verify Graal VM native images and we plan to extend the coverage to all such scenarios in the coming releases.

### Testing Strategy
{: data-area="project"}

The collection of end-to-end [browser tests based on Puppeteer](../../developer/Test-Process.html) continue to grow to cover more use cases
and scenarios. At the moment, total number of jobs stands at approximately `572` distinct scenarios. The overall
test coverage of the CAS codebase is approximately `94%`.

### Redis Ticket Registry
{: data-area="tickets"}

The [Redis ticket registry](../ticketing/Redis-Ticket-Registry.html) is reworked for registries that hold a large number of tickets.
Removing all tickets of a user reads a per-user index of that user's tickets instead of scanning the whole registry, and
the user's single sign-on sessions are kept the same way. Each ticket write, removal and logout is one batch of commands, and
tickets are stored as compact binary hashes; encrypted tickets are compressed before they are encrypted. The
[search index](../ticketing/Redis-Ticket-Registry-RediSearch.html) holds exact-match tags for only the fields it is queried by,
and when it is available, counting all tickets reads the number of documents the index keeps, which takes constant time.
                                    
The following notable changes are part of this release for the [Redis ticket registry](../ticketing/Redis-Ticket-Registry.html) :

- The registry keeps a per-user index of ticket keys, so removing all
  single sign-on sessions of a user reads that index instead of scanning every ticket in the registry; with a million tickets this drops from about
  20 seconds to a few milliseconds. Each ticket write is now sent to Redis as one pipelined batch and no longer leaves an ever-growing set of ticket
  ids per ticket type behind. The registry now requires Redis 7 or later, and tickets written before the upgrade are not found when removing a user's sessions.

- The registry sends each ticket write, removal and logout as one batch
  over the shared connection, with the cache notification for other nodes in the same batch: a logout removes all service tickets of the session in one round
  trip instead of two per service ticket, removing a user's sessions sends one notification per thousand tickets instead of one per ticket, and adding a ticket
  sends no notification. Tickets now leave Redis no later than the maximum expiration time of their policy, so ticket-granting tickets of active users no longer
  outlive their hard timeout, and remember-me sessions are kept for the remember-me lifetime instead of the default one.

- The registry counts sessions, service tickets and all tickets,
  as the health indicator does on every check, through the Redis search index when it is available (all tickets from the number of documents the index
  keeps, in constant time), and otherwise walks ten thousand keys per scan call instead of ten. Listing tickets, as the ticket registry cleaner and the ticket registry endpoints do, and fetching a user's sessions read a
  thousand tickets per round trip instead of one, over a dedicated connection so other requests are not held up, and without keeping every key of
  the registry in memory. Removing all tickets works through the registry a thousand keys at a time and now also removes every user's session list, and querying a ticket by id reads that ticket
  instead of scanning the registry for it.

- The search index of the registry now holds only the fields
  it is queried by, as exact-match tags: the ticket type, the service and each attribute value. Finding the tickets of a service matches its exact id
  instead of every service on the same host, and finding sessions by attribute matches whole values (ignoring case, as other registries do) instead of
  words within them. Counting the tickets of a service, which limits on the number of access and refresh tokens do for each token issued, no longer reads
  every ticket of that service, and lookups read only the fields needed to rebuild each ticket, a thousand at a time. The index is now named
  `RedisTicketDocumentTagIndex`; the previous `RedisTicketDocumentIndex` is dropped at startup without removing any ticket, and Redis indexes the
  existing tickets again once, in the background. With ticket encryption, the service of a ticket is now stored digested.

- The registry keeps every single sign-on session of
  a user in that user's session list. With the default service tracking policy, `MOST_RECENT`, the list used to hold only the latest session, so
  a user signed in on two devices showed one session, and logging out of the latest one left the user with no sessions while the other was still
  active, which also let the [unique principal policy](../authentication/Configuring-Authentication-Policy-UniquePrincipal.html) allow another login.
  The list now lasts as long as the user's longest session, instead of the one written last, sessions removed together with all tickets of the user
  leave the list as well, and counting a user's sessions no longer writes to Redis. Removing a ticket, or logging out, also removes the tickets from
  the user's ticket index in the same batch, instead of leaving them there until they expire. A user's ticket index and sessions
  are keyed by the username ignoring case, so removing all tickets of `CASUSER` also removes those issued to `casuser`, as it did before.

- Ticket registries that encrypt tickets now compress each ticket before encrypting it, since
  encrypted data does not compress; tickets encrypted by earlier versions can still be read.
  The registry now stores each ticket as bytes in a `body` field, the
  compressed JSON of the ticket with its class in a `type` field, or the encrypted ticket as the cipher produces it, instead of
  base64 text that wrapped encrypted tickets in JSON and encoded them twice more. Encrypted tickets take several times less memory
  in Redis, and other tickets about a quarter less. With the search index, only ticket-granting tickets carry the user's attributes,
  instead of every service ticket and token repeating them. Tickets no longer carry their id, principal and Spring Data class hint, reads
  fetch only the body and type of a ticket, and search lookups read the matching tickets in batches, from the local cache first.
  Tickets written by earlier versions are not read, and expire on their own.

The registry was measured with 2,000,000 tickets: 200,000 users with 10 tickets each (two ticket-granting tickets, six service
tickets, a proxy-granting ticket and a proxy ticket), Redis 8.10.2 in Docker on a developer laptop, the search index and
cache invalidation messages enabled, and a connection pool of 64. Filling the registry was not timed. Ten threads then removed all
tickets of 100 users at once, ten users each, timing every removal, and the results were checked: every removal deleted exactly
ten tickets, 1,999,000 tickets remained, the removed users had no tickets, sessions or ticket index left, and 100 other users
kept all their tickets and sessions. The run was repeated with ticket encryption turned off and on.

| Measurement                                          | Encryption off             | Encryption on               |
|------------------------------------------------------|----------------------------|-----------------------------|
| Removing the tickets of 100 users, 10 threads        | 44.7 ms                    | 51.0 ms                     |
| Removing one user's tickets: median                  | 3.6 ms                     | 3.8 ms                      |
| Removing one user's tickets: 95th percentile         | 6.3 ms                     | 13.8 ms                     |
| Removing one user's tickets: min / max               | 2.1 ms / 10.9 ms           | 2.1 ms / 16.1 ms            |
| Each thread, ten users                               | 34.8 ms to 44.7 ms         | 45.8 ms to 50.9 ms          |
| Counting all tickets with a search                   | 62.7 ms                    | 34.0 ms                     |
| Removing all 1,999,000 remaining tickets             | 20.3 s                     | 46.7 s                      |

- Removing a user's tickets depends only on that user's tickets, not on the size of the registry: about 4 ms per user with
  ten removals running at once. The registry used to scan every ticket to find them, which took about 19 seconds for a single
  user in a registry of one million tickets.
- Encryption barely changes the cost of removing tickets, since removing them never decrypts them.
- Counting all tickets with a search walked every document of the index on the main thread of Redis, for 34 to 63 ms at
  this size, which every health check paid. Counting all tickets now reads the number of documents the index keeps instead,
  which takes constant time; without the search index, the registry still counts the keys of the tickets.
- Removing every ticket of the registry, an administrative operation, costs about 10 to 23 µs per ticket, mostly in Redis
  removing each key and its document from the search index.

These numbers come from a single run on one machine and are meant to show orders of magnitude rather than to predict a deployment.

## Other Stuff
- {: .changed data-area="project"} A large number of dependencies and libraries have been updated to their latest versions.

{% include release-footer.html %}
