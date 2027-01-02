---
layout: default
title: CAS - 8.2.0-RC1 Release Notes
category: Planning
palantir_images:
  - src: img_1.png
    alt: Palantir Tickets page browsing three ticket-granting tickets, with the selected ticket's details beside the table
    title: Browse the ticket registry by type, user or everyone, with the selected ticket's lifetime, use and owner beside it
  - src: img_2.png
    alt: Palantir OpenID Connect discovery profile listing endpoints with copy buttons, and the supported scopes and claims
    title: The OpenID Connect discovery profile at a glance, with endpoints ready to copy
  - src: img_3.png
    alt: Palantir Application Matching listing two applications that match an address, the first one used by CAS
    title: Application Matching shows every application whose pattern matches an address, in evaluation order
  - src: img_4.png
    alt: Palantir MCP Server workbench listing the server's tools, resources and prompts, with one tool's description and parameters
    title: What the MCP server offers, its tools, resources and prompts, ready to try from the workbench
  - src: img_5.png
    alt: Palantir Users page for casuser with cards per source, the QR Code Devices card open with one device and the Authorize Device field
    title: Every source CAS holds about a user on one page, including QR code devices that can be authorized and removed
  - src: img_6.png
    alt: Palantir OpenID Connect Federation Keys tab listing the published federation key with its state and the Reload, Rotate and Retire Previous Keys buttons
    title: OpenID Federation keys with their state, rotated, retired or revoked from Palantir
  - src: img_7.png
    alt: CAS login page with the username and password form beside the QR code login panel, the code framed on a tile and the channel id with a copy button
    title: The QR code login panel, laid out beside the login form
  - src: img_8.png
    alt: Palantir Authentication page, Verifiable Credentials tab with Issued Credentials and Deferred Issuance, looking up a user's credentials
    title: Verifiable credentials issued to a user, suspended, revoked or reinstated, and deferred requests approved or denied
  - src: img_9.png
    alt: Palantir application page of a SAML2 service provider with its definition, access with required, rejected and released attributes, and recent activity
    title: An application's definition, access and activity in short sections, attributes side by side with their values
  - src: img_10.png
    alt: Palantir Throttles page refreshing on its own, with a username filter and columns for failures, locks, first and last failure, endpoint and node
    title: Throttled attempts with their failures, locks, endpoint and node, refreshed on their own
  - src: img_11.png
    alt: Palantir Compare Applications dialog listing the fields that differ between two SAML2 service providers, side by side
    title: Two applications compared field by field, changed fields first, with a JSON diff a click away
  - src: img_12.png
    alt: Palantir OpenID Connect Entity Configuration tab showing the decoded federation statement of CAS, its signing key and its authority hints
    title: The OpenID Federation entity configuration of CAS, decoded, with the key that signed it and the authorities above it
  - src: img_13.png
    alt: Account profile Acceptable Usage Policy page showing that the policy is accepted, with the policy terms below
    title: The account profile shows whether the user accepted the acceptable usage policy, with the terms that apply
  - src: img_14.png
    alt: Palantir Users page with the Acceptable Usage Policy card and the SCIM Account card, its server picker, groups and actions menu
    title: A user's acceptable usage policy decision and SCIM account, provisioned, viewed or deactivated from the Users page
  - src: img_15.png
    alt: Account profile SCIM account section showing an active account with its user name, dates and groups
    title: The account profile shows the user's account on the SCIM server, read-only, with its groups
release:
  line: 8.2.0 development
  summary: >-
    The first release candidate of the 8.2.0 line is in progress. This page fills in as changes land on the development branch.
  upgrade:
    - title: Redis ticket registry
      type: action
      area: tickets
      section: Redis Ticket Registry
      text: >-
        Requires Redis 7 or later and does not read tickets written by earlier CAS versions. Plan for users to sign in
        again; old tickets expire on their own. The previous search index is dropped and rebuilt at startup.
    - title: Public OAuth clients
      type: action
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Must use PKCE with `S256`, handle refresh token rotation, and cannot use the client credentials grant or present
        refresh tokens as token exchange subjects. Clients configured for a client secret method without a secret count as public.
    - title: Client assertions and revocation
      type: action
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Client assertions must name the issuer as their only audience; assertions addressed to the token endpoint are refused.
        An explicit JWT type must be `client-authentication+jwt`. Every confidential client must authenticate to revoke tokens.
    - title: Authorization requests and responses
      type: action
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Token requests must use the redirect URI of the original authorization request. Tokens are no longer returned in
        query responses, and an ID token from the authorization endpoint requires a `nonce`. Clients required to use pushed
        authorization requests cannot bypass them through the OAuth endpoint. Authorization responses include `iss` by default.
    - title: Consent and dynamic registration
      type: action
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Dynamically registered clients ask for consent unless an administrator exempts the client. Silent requests for an
        application that would ask for consent return `consent_required`, even with consent remembered by the browser.
        Existing dynamic and client ID metadata registrations follow current refresh grant and rotation rules when loaded.
    - title: Refresh token lifetime and discovery
      type: changed
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Rotating a refresh token no longer extends the original grant's lifetime. Discovery no longer lists `device_code`
        as a response type or `RSA1_5` for encryption by default; review clients that rely on these advertised values.
    - title: Dynamically assigned scopes
      type: changed
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Clients registered without scopes no longer receive UMA scopes. Applications must be registered with the UMA scopes
        they request. MCP clients registered without scopes receive `mcp:read`, but must request `mcp:write` and verifiable
        credential scopes explicitly.
    - title: Remote OpenID Connect keys
      type: action
      area: oidc
      section: OAuth & OpenID Connect
      text: >-
        Remote client key sets must be reachable directly from CAS; requests connect to the IP addresses CAS validated.
    - title: Secure cookies
      type: action
      area: tickets
      section: Tickets & Sessions
      text: >-
        Cookies with `SameSite=None`, the default policy, are always marked `Secure`, even when configured otherwise.
        Review deployments that serve these cookies over plain HTTP.
    - title: Custom classes in stored JSON
      type: action
      area: operations
      section: JSON Processing
      text: >-
        Where stored JSON names the class of a general value, CAS only creates its own classes, classes that extend or
        implement them, a set of JDK value and collection types and exceptions. Mark other custom classes with
        `@CasSerializable`, or list them through a `JacksonObjectMapperCustomizer` registered with the service loader.
    - title: Authentication throttling
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Define both the failure threshold and its range, or neither; CAS refuses to start with only one. LDAP account
        locking writes the time of the lock into `pwdAccountLockedTime` by default; deployments with another attribute
        must also set the value it expects.
    - title: Client address behind a proxy
      type: action
      area: operations
      section: Client IP Addresses
      text: >-
        Possible breaking change: CAS no longer reads the client address from `X-Forwarded-For` by default. Behind proxies
        that the embedded Apache Tomcat does not trust, such as a public one or a CDN in front of a private one, or on an
        external servlet container, trust the proxies, or name a header they always overwrite; otherwise CAS sees the proxy as
        the client.
    - title: Signing and encryption keys in files
      type: action
      area: operations
      section: Platform & Operations
      text: >-
        Possible breaking change: CAS refuses a signing or encryption key that names a file or address no key can be read
        from, and fails at startup or when the key is first needed, so a clean start does not prove the keys are fine. Check
        that key files exist, that CAS may read them, that private keys have no passphrase and that their paths start with
        `file:`. The encryption keys of the webflow and the ticket registry must be the key itself, not a file. Generate new
        keys if CAS was running with such a setting.
    - title: IP address patterns
      type: action
      area: operations
      section: Client IP Addresses
      text: >-
        Possible breaking change: regular expressions that grant or relax access by IP address, such as actuator access,
        multifactor bypass, session pinning and remember-me, must match the entire client address. Complete patterns that
        match only part of it, such as `10\.1`, or use a CIDR range instead.
    - title: SPNEGO client address
      type: action
      area: authentication
      section: SPNEGO
      text: >-
        Possible breaking change: SPNEGO no longer reads the client address from a request header by default; it uses the
        address the servlet container resolves, as described under Client address behind a proxy. Name a header only when
        the container cannot resolve it, and only one the proxy always overwrites.
    - title: SPNEGO principal names
      type: action
      area: authentication
      section: SPNEGO
      text: >-
        Possible breaking change: SPNEGO removes the realm or domain only from names of the realms and domains that CAS
        is configured for, or the default realm of the Kerberos configuration file. Users from other trusted realms or
        domains keep the full name, which attribute repositories and application access must account for.
    - title: Actuator endpoints without a rule
      type: action
      area: operations
      section: Actuator Endpoints
      text: >-
        Possible breaking change: turning on an actuator endpoint no longer opens it to everyone. Endpoints without an access
        rule of their own follow the default rule, which denies access unless it is configured otherwise. Define an
        access rule for every endpoint that you use, or for all of them.
    - title: Throttling with JDBC, MongoDb and Redis
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Possible breaking change: these throttles keep their own records instead of reading the audit trail. MongoDb and
        Redis connect through throttle settings of their own, the JDBC audit query and failure code settings are gone, and
        every store follows the in-memory throttling rule.
    - title: Counting failed attempts
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Possible breaking change: the failure threshold is now a count of failed attempts within the range, and a
        successful login clears it. A single quick mistake is no longer throttled, and slow guessing no longer escapes;
        review the threshold and range against the new meaning.
    - title: Failures per username
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Possible breaking change: failed attempts are also counted per username from every client address, a hundred in
        an hour by default, after which the username is refused from every address for the rest of the hour. Tune or turn
        it off through the account threshold and range.
    - title: Growing locks
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Possible breaking change: where a lock window is defined, repeated locks of the same client address and username
        now double the window each time, up to an hour by default. Set the multiplier to one to keep every lock the same.
    - title: Throttled requests
      type: action
      area: authentication
      section: Authentication Throttling
      text: >-
        Possible breaking change: throttled requests are answered with `429` and a `Retry-After` header instead of `423`.
        Clients, monitoring and customized error pages that expect `423` must expect `429`.
  highlights:
    - section: Redis Ticket Registry
      type: changed
      summary: >-
        Per-user ticket indexes, batched operations and compact storage reduce registry work and memory use for large deployments.
    - section: Palantir
      summary: >-
        Compare applications, inspect access, revoke sessions and consent, manage credentials, and recover deleted applications
        from a dashboard with faster loading and clearer feedback.
    - section: MCP Server
      summary: >-
        New tools preview claims and SAML responses, check applications, rotate keys and revoke account access, with role-aware
        tool discovery and time limits for read tools that call external systems.
  spotlight:
    section: Palantir
    kicker: Administration
    title: Browse Tickets, Matching Applications, Discovery and MCP From Palantir
    images: palantir_images
    summary: >-
      Palantir browses the ticket registry, shows which application CAS uses for an address, lays out the OpenID Connect
      discovery profile and lists what the MCP server offers.
    points:
      - Tickets of a type, of one user or of everyone, with the selected ticket's lifetime, use and owner beside the table.
      - Every application whose pattern matches an address, in the order CAS evaluates them, and the one CAS uses.
      - The OpenID Connect discovery profile at a glance, with endpoints ready to copy, scopes, claims and flows.
      - The tools, resources and prompts of the MCP server, ready to try from the workbench.
  facts:
    - label: Requires
      value: JDK 25
      url: ../planning/Installation-Requirements.html
    - label: Built on
      value: Spring Boot 4.2
    - label: Built with
      value: Gradle 9.9
    - value: "639"
      suffix: browser test scenarios
      url: ../../developer/Test-Process.html
    - value: "95%"
      suffix: test coverage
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

### Build & Publishing
{: data-area="project"}

- {: .changed data-area="project"} SNAPSHOT builds published to Maven Central no longer include the javadoc and tests
  jars of each module and are no longer signed, which makes publishing them much faster. Releases still include both
  jars and remain signed.
- {: .changed data-area="project"} CAS builds and deployments carry fewer libraries. Deployments that keep data in a
  relational database no longer ship the Hibernate Ant and reverse engineering tools, with the Eclipse compiler and
  platform libraries they bring; only the [CAS command-line shell](../installation/Configuring-Commandline-Shell.html)
  uses them, to generate database schemas. The [admin dashboard](../installation/Admin-Dashboard.html) ships Mermaid as
  the single bundled script it serves instead of about a hundred WebJARs, and
  [Hazelcast discovery with Apache jclouds](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-Apache-JClouds.html) no
  longer carries an outdated copy of the Google Compute Engine provider or a second Bouncy Castle provider. An unused
  OkHttp 2 client is gone, and tests no longer put the Apache Pulsar client and other unused test libraries on the
  class path of every module.
- {: .changed data-area="operations"} Exporting [metrics](../monitoring/Configuring-Metrics-Storage.html) to a
  monitoring system, the Prometheus actuator endpoint included, now needs the `cas-server-support-metric-registries`
  module. The registries for Prometheus, Datadog, StatsD, Graphite, Atlas, OTLP and the others no longer come with the
  SAML2 identity provider, the [admin dashboard](../installation/Admin-Dashboard.html), reports, metrics, tracing or
  the monitors, which saves about 24 MB in each of those deployments;
  [AWS CloudWatch](../monitoring/Configuring-Metrics-Storage-Cloudwatch.html) keeps its own registry.
- {: .changed data-area="operations"} Features that keep data in a relational database no longer bring every
  [JDBC driver](../installation/JDBC-Drivers.html) with them (about 22 MB). Include the driver of your database, or the
  `cas-server-support-jdbc-drivers` module, in the WAR Overlay; that also applies to the in-memory HSQLDB database these
  features use when no database is configured.
- {: .changed data-area="project"} Deployments that use Google Cloud no longer carry the libraries of Google's DirectPath
  networking (about 19 MB), which CAS never turns on, and the Azure Key Vault configuration and Azure Maps geolocation
  talk to Azure through the Java HTTP client instead of Netty. Features that use Amazon Web Services no longer carry the
  Netty client of the AWS SDK (about 5 MB), which only DynamoDb, SQS logging and CloudWatch metrics need, and
  [Firehose audits](../audits/Audits-AWS-Firehose.html) no longer bring DynamoDb. AWS clients now run on the Apache
  HttpClient 5 client of the AWS SDK, since the SDK deprecates its HttpClient 4 client, which leaves HttpClient 4 out of
  those deployments. SAML2, WS-Federation, WebAuthn, Twilio, TextMagic, Mailgun, Mailjet and MaxMind features no longer
  bring HttpClient 4 either, since none of their libraries uses it, and the pages, scripts and styles of the
  [admin dashboard](../installation/Admin-Dashboard.html) now ship with its own module instead of every deployment.
  The [Azure Monitor](../monitoring/Configuring-Monitoring-AzureInsights.html) and
  [Elastic APM](../monitoring/Configuring-Monitoring-ElasticAPM.html) pages describe how to attach their agents at launch,
  which leaves the libraries that embed the agents out of the web application.
- {: .changed data-area="project"} WAR overlays generated by the [CAS Initializr](../installation/WAR-Overlay-Initializr.html)
  for CAS 8.1 and later trim the WebJars that their modules bring the same way CAS trims its own web application, which
  saves 40 to 50 MB with the admin dashboard. The option is on by default, and individual WebJars can be kept complete;
  see [this guide](../ux/User-Interface-Customization-CSSJS.html).
- {: .changed data-area="project"} Deployments that use Apache Kafka no longer carry the RocksDB native libraries of
  Kafka Streams (about 70 MB), which CAS does not use. Groovy scripting no longer brings the interactive Groovy shell
  and its terminal libraries, relational database features ship one JAXB implementation instead of two, and web
  applications built by CAS keep only the files of the code editor, charts, keyboard shortcuts and select boxes of the
  admin dashboard that CAS serves.
- {: .fixed data-area="project"} The manifests of CAS libraries and web applications name the commit they were built from; a
  clean build used to record no commit and later builds the previous one. [Builds](../../developer/Build-Process.html)
  that include Git information no longer make Gradle discard its configuration cache, and running CAS from the build picks
  its [debugger port](../../developer/Build-Process.html#remote-debugging) at every start, so a port that was taken in the
  meantime no longer stops it.

### Configuration Catalog
{: data-area="operations"}

- {: .fixed data-area="operations"} The [configuration
  catalog](../configuration/Configuration-Metadata-Repository.html) marks deprecated CAS settings again, in the
  documentation, the actuator endpoint, the admin dashboard and the MCP server. Settings shared by several features,
  such as signing and encryption keys or LDAP and Redis connections, name the feature module they belong to rather
  than a core or library module, and those of [LDAP](../integration/Attribute-Resolution-LDAP.html),
  [JDBC](../integration/Attribute-Resolution-JDBC.html) and
  [Grouper](../integration/Attribute-Resolution-Grouper.html) attribute repositories name the module to include.
  Settings for [YubiKey](../mfa/YubiKey-Authentication.html) devices in a JSON file and for the SAML discovery feed
  are listed in full. Settings of lists within lists are no longer listed twice, groups of settings are described,
  settings with a fixed set of values list them, and searches through the actuator endpoint report the module of a
  setting and whether it is required.
- {: .changed data-area="project"} The configuration catalog published for tools such as the
  [CAS Initializr](../installation/WAR-Overlay-Initializr.html) describes CAS and third-party settings, their groups, the
  modules to include and the feature toggles in one format, once per major and minor version. The Initializr can also
  offer the [LDAP service registry](../services/LDAP-Service-Management.html), [REST audits](../audits/Audits-REST.html),
  [remote address authentication](../authentication/Remote-Authentication.html) and the
  [Eureka client](../installation/Service-Discovery-Guide-Eureka.html), and lists both
  [Clickatell](../notifications/SMS-Messaging-Configuration-Clickatell.html) and TextMagic by name.

### Testing Strategy
{: data-area="project"}

The collection of end-to-end [browser tests based on Puppeteer](../../developer/Test-Process.html) continue to grow to cover more use cases
and scenarios. At the moment, total number of jobs stands at approximately `639` distinct scenarios. The overall
test coverage of the CAS codebase is approximately `95%`.

- {: .changed data-area="project"} Browser tests now cover token exchange actor policies (`allowedActorClientIds`,
  `requireActorToken`, `allowedActorsAttribute`, `requiredActorTokenAttributes`, nested `act`), `maxTimeToLive`, refresh
  tokens as subjects, revocation of exchanged tokens and DPoP-bound subject and actor tokens; native SSO refusals (unknown or
  another session's device secret, logout, consent, `requireActorToken`) and its behaviour with the stateless ticket
  registry; the scopes given to dynamically registered clients; OAuth token revocation refusals, remembered, denied and
  renewed OpenID Connect consent, and OpenID Federation relying parties whose trust chain ends at an untrusted or forged
  trust anchor; OpenID Connect back-channel logout tokens refused by delegated authentication; REST ticket refusals,
  replay and throttling; SAML2 signing and encryption activated by metadata entity attributes; the attributes of the
  ticket-granting cookie; the embedded Tomcat remote address filter and basic authentication; and the protocol policy,
  ticket isolation and encrypted properties of tenants.
- {: .changed data-area="project"} Browser tests now cover the reworked Redis ticket registry: every session of a user
  across two nodes with and without ticket encryption, encrypted registries keeping no user, ticket or service
  identifier in clear, the unique principal policy, listing and removing more than a thousand sessions of one user,
  delegated SAML2 back-channel logout through the search index, and the Redis lifetimes of regular, remember-me and
  long-used sessions. They also cover denying OAuth consent, the UMA scopes of self-registered clients, Hazelcast
  service ticket validation across nodes, pushed authorization requests with `form_post` on the stateless registry,
  Google Cloud Storage service registry renames, the MCP server's token tools, and `prompt=none` requests of OpenID
  Connect applications that ask for consent.
- {: .changed data-area="project"} SAML2 identity provider browser tests now run against the SimpleSAMLphp service
  providers that other SAML2 tests already use, instead of a sample service provider that built itself with Gradle each
  time it started and often failed when Maven Central limited its downloads. They also check that CAS refuses an
  unsigned or altered authentication request whose assertion consumer service is not in the metadata, and that when a
  Groovy bypass skips the multifactor authentication a SAML2 request asks for, CAS does not claim it in the response.
- {: .changed data-area="project"} Tests now run against Microsoft SQL Server 2022 instead of the retired Azure SQL
  Edge, and against the maintained httpbin image instead of one unchanged since 2018. The containers that tests start
  use fixed image versions, which Renovate keeps up to date, rather than whatever was published last. Test databases
  and servers are used as soon as they accept connections, instead of after a fixed wait.

### JSpecify & NullAway
{: data-area="project"}

CAS codebase is now annotated with [JSpecify](https://jspecify.dev/) annotations to indicate nullness contracts on method parameters,
return types and fields. We will gradually extend the coverage of such annotations across the entire codebase in future releases
and will integrate the Gradle build tool with tools such as [NullAway](https://github.com/uber/NullAway) to prevent nullness contract violations
during compile time.

- {: .changed data-area="project"} The null checks of the build now cover about twice as many packages.

### AI Coding Assistants
{: .new data-area="project"}

- {: .new data-area="project"} Each page of the documentation has a Markdown copy next to it, listed with a short
  description in an `llms.txt` file for its version, so AI assistants can read the documentation without parsing HTML. An
  `llms.txt` at the root of the documentation site points to the one of every published version.
- {: .new data-area="project"} The [CAS Initializr](../installation/WAR-Overlay-Initializr.html) adds guidance for
  AI coding agents to the overlays it generates, unless the option is turned off: an `AGENTS.md` and skills for
  settings, service definitions, the user interface and upgrades, plus one for connecting to the
  [MCP server](../installation/Admin-MCP-Server.html) when the overlay includes it. The guidance points agents to the
  documentation and configuration catalog of the overlay's CAS version.

### Redis Ticket Registry
{: data-area="tickets"}

The [Redis ticket registry](../ticketing/Redis-Ticket-Registry.html) is reworked for registries that hold millions of tickets:

- Every ticket issued to a user is listed in a per-user index, so removing all tickets of a user, or looking up a user's tickets
  of one type, reads that index instead of scanning the registry. Users are matched regardless of case, except when a
  user's single sign-on sessions are listed, which returns only the sessions of that exact user id.
- Every single sign-on session of a user is kept in the user's session list, whatever the service tracking policy. With the
  default policy, the list used to hold only the latest session, so a user signed in on two devices showed one session, and
  logging out of the latest one let the [unique principal policy](../authentication/Configuring-Authentication-Policy-UniquePrincipal.html)
  allow another login while the other session was still active. Counting a user's sessions no longer writes to Redis.
- Each ticket write, removal and logout is sent as one batch of commands, together with the notification that tells other
  nodes to drop their cached copy. Tickets leave Redis no later than the maximum lifetime of their expiration policy, and
  remember-me sessions live by the remember-me policy, while other sessions live by the policy for sessions without
  remember-me, expiring at its idle timeout instead of at the maximum lifetime of that policy.
- Listing and removing many tickets works a thousand tickets at a time, over a dedicated connection, without holding every
  key of the registry in memory.
- The [ticket registry cleaner](../ticketing/Ticket-Registry-Cleaner.html) no longer reads the whole registry on every run.
  Redis removes tickets once they expire, so the runs that look only for expired tickets read nothing, and only the
  cleaner's periodic pass over every ticket, hourly by default, reads the registry.
- The [search index](../ticketing/Redis-Ticket-Registry-RediSearch.html) holds exact-match tags for only the fields it is
  queried by: the ticket type, the service and, for single sign-on sessions, the session identifiers that delegated single
  logout finds them by. Lookups by service match the exact service id, lookups by attribute match whole values, listing
  the tickets of one type reads only that type instead of scanning the registry, and counts read no ticket; counting all
  tickets reads the number of documents the index keeps, which takes constant time. The index is now named
  `RedisTicketDocumentTagIndex`; the previous one is dropped at startup, and Redis indexes the existing tickets again
  once, in the background.
- Ticket keys use a short digest of the ticket identifier, whether tickets are encrypted or not, so that each user's
  ticket index and sessions stay in the compact encoding of Redis, which needs every entry to be at most 64 bytes long:
  a user's list with a single entry took about 930 bytes in the larger encoding and about 120 in the compact one.
- The locks taken on tickets are kept under the same digest of the ticket identifier, so ticket identifiers no longer
  appear in Redis, even briefly.
- Each ticket is stored as compact binary data. Every ticket registry that
  [encrypts tickets](../installation/Ticket-Registry-Replication-Encryption.html) now compresses them before encrypting
  them, and tickets encrypted by earlier versions can still be read; in Redis, encrypted tickets take several times less
  memory, and other tickets about a quarter less.

The registry requires Redis 7 or later. Tickets written to Redis by earlier versions are not read, and expire on their own.

#### Measurements

The registry was measured with 2,000,000 tickets: 200,000 users with 10 tickets each (two ticket-granting tickets, six service
tickets, a proxy-granting ticket and a proxy ticket), Redis 8.10.2 in Docker on a developer laptop, the search index and
cache invalidation messages enabled, and a connection pool of 64. Filling the registry was not timed. Ten threads then removed
all tickets of 100 users at once, ten users each, timing every removal, and the results were checked: every removal deleted
exactly ten tickets, 1,999,000 tickets remained, the removed users had no tickets, sessions or ticket index left, and 100 other
users kept all their tickets and sessions. The run was repeated with ticket encryption turned off and on.

| Measurement                                    | Encryption off     | Encryption on      |
|------------------------------------------------|--------------------|--------------------|
| Removing the tickets of 100 users, 10 threads  | 44.7 ms            | 51.0 ms            |
| Removing one user's tickets: median            | 3.6 ms             | 3.8 ms             |
| Removing one user's tickets: 95th percentile   | 6.3 ms             | 13.8 ms            |
| Removing one user's tickets: min / max         | 2.1 ms / 10.9 ms   | 2.1 ms / 16.1 ms   |
| Each thread, ten users                         | 34.8 ms to 44.7 ms | 45.8 ms to 50.9 ms |
| Counting all tickets with a search             | 62.7 ms            | 34.0 ms            |
| Removing all 1,999,000 remaining tickets       | 20.3 s             | 46.7 s             |

- Removing a user's tickets depends only on that user's tickets, not on the size of the registry: about 4 ms per user with
  ten removals running at once. Scanning the registry for them used to take about 19 seconds for a single user in a registry
  of one million tickets.
- Encryption barely changes the cost of removing tickets, since removing them never decrypts them.
- Counting all tickets with a search walked every document of the index on the main thread of Redis, for 34 to 63 ms at this
  size, on every health check. Counting all tickets now reads the number of documents the index keeps instead.
- Removing every ticket of the registry, an administrative operation, costs about 10 to 23 µs per ticket, mostly in Redis
  removing each key and its document from the search index.

Indexing every attribute of each single sign-on session was measured separately with 100,000 sessions carrying 41 attribute
values each, much like a directory would release (ten values unique to the user, twenty group memberships out of 500, and
the attributes CAS adds at authentication), with the search index built anew before each measurement:

| Measurement, 100,000 sessions                        | Encryption off | Encryption on |
|------------------------------------------------------|----------------|---------------|
| Redis memory per session, every attribute            | 5.2 KB         | 21.2 KB       |
| Redis memory per session, no attribute               | 2.0 KB         | 6.3 KB        |
| Search index, every attribute                        | 113 MB         | 220 MB        |
| Search index, no attribute                           | 13 MB          | 21 MB         |
| Time Redis spends writing a session, every attribute | 3.9 µs         | 7.6 µs        |
| Time Redis spends writing a session, no attribute    | 3.8 µs         | 3.0 µs        |

Since nothing but delegated single logout looks sessions up by attribute, the index now holds only the session identifiers
it uses, which cuts the memory of each session by 60 to 70 percent; replacing each value with a fixed-size hash instead
only helped with encryption on, and cost more memory without it.

These numbers come from single runs on one machine and show orders of magnitude rather than predict a deployment.

### OAuth & OpenID Connect
{: data-area="oidc"}

- {: .action data-area="oidc"} [Request objects](../authentication/OIDC-Authentication-JWKS-Clients.html#request-objects)
  sent to the authorization and pushed authorization endpoints must carry `iss` (the client), `aud` (the issuer of CAS)
  and an `exp` no more than an hour away, and a request object with a `jti` can be used once. Others are refused with
  `invalid_request_object`; clients that send bare request objects must add these claims.
- {: .fixed data-area="oidc"} The [JWT bearer grant](../authentication/OIDC-Authentication-JWT-Bearer.html) is refused with
  `unauthorized_client` for an application whose supported grant types leave it out. An application registered from a
  client ID metadata document could otherwise sign an assertion with its own keys and obtain tokens for any user.
  Applications that list no grant types are not affected.
- {: .fixed data-area="oidc"} A [PKCE](../authentication/OAuth-ProtocolFlow-AuthorizationCode.html) code challenge sent
  without a method asks for `plain` and is refused with `invalid_request` when `plain` is not advertised, which is the
  default, instead of binding the code to `plain`. A code verifier that does not match the challenge is refused with
  `invalid_grant` rather than a bare `401`.
- {: .fixed data-area="oidc"} Token revocation requires client authentication from every confidential client, including
  clients without a secret that authenticate with `private_key_jwt` or `tls_client_auth`; only public clients may revoke
  without authenticating.
- {: .fixed data-area="oidc"} The [consent screen](../authentication/OIDC-Authentication-Clients-ScopeApproval.html)
  displays unrecognized claim and scope names as plain text, including when a translation is missing.
- {: .fixed data-area="oidc"} The remembered OAuth/OpenID Connect consent covers the scopes and resources of a pushed
  authorization request, so a later pushed request for more scopes asks for consent again, and the consent page no longer
  approves the request on its own in browsers where IndexedDB is unavailable.
- {: .fixed data-area="oidc"} The values of the user info claims requested with the `claims` parameter of an OAuth or
  OpenID Connect authorization request no longer become attributes of the authentication behind the issued tokens. The
  request, which the user can edit, chose those values, and they were released with, and in place of, the attributes of
  the user in the user profile, ID tokens and JWT access tokens. The requested claims are still recorded with the token.
  Tokens issued before the upgrade keep such values until they expire.
- {: .fixed data-area="oidc"} Token exchange no longer lets the claims an actor token was requested with, through the
  OpenID Connect `claims` parameter, satisfy the `requiredActorTokenAttributes` of the token exchange policy.
- {: .fixed data-area="oidc"} Clients registered [dynamically](../authentication/OIDC-Authentication-Dynamic-Registration.html#consent)
  always ask for consent, even when `cas.authn.oauth.core.bypass-approval-prompt`{: .cas-setting} skips consent for all
  applications, unless an administrator sets the client itself to bypass the approval prompt. The consent screen says
  that the client chose its own name and logo, names the host the person is sent back to, and warns when that host is
  on the person's own computer. Clients registered dynamically or from client ID metadata documents with an earlier
  version follow the current registration rules as the service registry loads them: refresh tokens and `offline_access`
  only with the `refresh_token` grant, and refresh token rotation for public clients.
- {: .fixed data-area="oidc"} An OpenID Connect application whose scopes are `openid` and `device_sso` keeps the attribute
  release policy assigned to it, as one with only the `openid` scope does, instead of releasing no claims at all. A JWT access
  token issued by a token exchange always carries its actor (`act`), whatever the attribute release policy of the application.
- {: .fixed data-area="oidc"} A client secret that the [client configuration endpoint](../authentication/OIDC-Authentication-Dynamic-Registration.html)
  renews once it expires, or adds to a dynamically registered client that has none, is stored encrypted like the secret
  issued at registration; it used to be stored as plain text in the service registry.
- {: .fixed data-area="oidc"} Denying consent answers the client with `access_denied` and its `state` at the validated
  redirect URI, in the response mode of the request (including JARM, and with `iss` when enabled), instead of sending the
  user to the application's unauthorized URL or the login page. The deny link carries its own key, which cannot be used
  to approve the request.
- {: .fixed data-area="oidc"} A [pushed authorization request](../authentication/OIDC-Authentication-PAR.html) can only be
  used by the client it was issued to. An authorization request that named another client could be answered from the
  pushed request after the consent and access strategy of the named client were applied; it is now refused with an error
  page.
- {: .fixed data-area="oidc"} An authorization request with `prompt=none` for an application that would ask
  for consent, at the OpenID Connect or the OAuth authorization endpoint, is answered with [`consent_required`](../authentication/OIDC-Authentication-Clients-ScopeApproval.html#silent-requests)
  at the validated redirect URI, instead of showing the consent screen. Applications that renew sessions silently should
  bypass the approval prompt, since consent remembered by the browser no longer applies to such requests. The `prompt` and
  `max_age` of a request object or a pushed authorization request are honored as if they were sent as parameters,
  including a fresh login asked for with `prompt=login` or `max_age=0`.
- {: .fixed data-area="oidc"} The consent screen of a dynamically registered client names the host of the redirect URI of
  a pushed authorization request or a request object. A refused dynamic registration is logged as a warning without a
  stack trace.
- {: .fixed data-area="oidc"} CAS fetches [OpenID Connect client keys](../authentication/OIDC-Authentication-JWKS-Clients.html)
  using the IP addresses it validated, and read no key set larger than 1 MiB. Remote key sets must be reachable directly from CAS. [OpenID Federation](../authentication/OIDC-Authentication-Federation.html)
  requests sent directly connect to the addresses CAS validated as well. CAS reloads client keys on the first use after
  the configured cache duration, even when the client sends requests continuously.
- {: .fixed data-area="oidc"} Clients that register [dynamically](../authentication/OIDC-Authentication-Dynamic-Registration.html)
  or through a client ID metadata document without asking for scopes no longer receive `uma_protection` and
  `uma_authorization`. An application that is not registered with these UMA scopes is not granted them when it asks for
  them in an authorization request, as is already the case for the client registration scopes.
- {: .fixed data-area="oidc"} With the [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html), the ID
  token issued for an authorization code carries the `nonce` of the authorization request.
- {: .changed data-area="oidc"} As OAuth 2.1 and the MCP authorization specification require, a public client must use
  [PKCE](../authentication/OAuth-ProtocolFlow-AuthorizationCode.html) with `S256`: its authorization requests, and pushed
  authorization requests, without such a code challenge are refused with `invalid_request`. The refresh tokens of a public
  client always rotate, whatever the client's own setting says. The OpenID Connect discovery document lists only `S256` as
  a code challenge method by default, and authorization responses carry the `iss` parameter of RFC 9207 by default
  (`cas.authn.oidc.discovery.authorization-response-issuer-parameter-supported`{: .cas-setting}).
- {: .fixed data-area="oidc"} A client registered with a client secret method but without a secret counts as public, so it
  must use PKCE with `S256` and its refresh tokens rotate. An authorization request naming a code challenge method CAS
  does not advertise is refused with `invalid_request` instead of being treated as `plain`, error responses of the
  authorization endpoint carry `iss` as well, the error for authentication requirements CAS cannot meet returns the
  request's `state`, and a public client may no longer use its refresh tokens as subject tokens
  of a [token exchange](../authentication/OAuth-ProtocolFlow-TokenExchange.html).
- {: .fixed data-area="oidc"} A public client can no longer obtain an access token with the client credentials grant, which
  is meant for confidential clients only. An OpenID Connect application that must use
  [pushed authorization requests](../authentication/OIDC-Authentication-PAR.html) can no longer skip them by sending its
  authorization request to the OAuth authorization endpoint, and an `acr` claim requested through the `claims` parameter
  now activates the matching multifactor authentication provider, as `acr_values` does.
- {: .changed data-area="oidc"} A [loopback redirect URI](../authentication/OAuth-Authentication-Clients.html#loopback-redirect-uris),
  `http` on `localhost`, `127.0.0.1` or `[::1]`, is accepted whatever its port, as RFC 8252 and OAuth 2.1 require for
  native and command-line applications such as MCP clients, including when errors such as `login_required` or
  `unmet_authentication_requirements` are sent back and when the request resumes after login.
- {: .fixed data-area="oidc"} A token request must name the redirect URI of the authorization request its code was issued
  for, not merely another redirect URI of the client. Tokens are never returned in the query of a redirect URI, and an ID
  token is only returned from the authorization endpoint for a request that carries a `nonce`.
- {: .changed data-area="oidc"} A [client assertion](../authentication/OIDC-Authentication-AccessToken-AuthMethods.html#client-assertions)
  must name the issuer as its only audience, as the update of RFC 7523 requires against audience injection: assertions
  addressed to the token endpoint, which older clients send, are refused, and so are assertions explicitly typed for
  another purpose than `client-authentication+jwt`.
- {: .changed data-area="oidc"} A rotated refresh token never outlives the refresh token it replaces, so a grant ends when
  its first refresh token would have expired, and token responses carry `refresh_token_expires_in`.
- {: .changed data-area="oidc"} The [discovery document](../authentication/OIDC-Authentication-Discovery.html) no longer
  lists `device_code` as a response type or `RSA1_5` as an encryption algorithm by default, and lists the algorithms of
  JWT authorization responses and the client authentication methods of the revocation endpoint.
- {: .new} OpenID Connect applications can obtain an
  [Identity Assertion JWT Authorization Grant](../authentication/OAuth-ProtocolFlow-TokenExchange.html#identity-assertion-grants)
  (ID-JAG) for their user with a token exchange, from an ID token CAS issued to them while its single sign-on session
  lasts, or from one of their refresh tokens, and present it to another authorization server that trusts CAS to get an
  access token there without a redirect or consent screen, as enterprise single sign-on for AI agents and SaaS APIs does.
  The token exchange policy lists the authorization servers each application may ask for, the client id it has at each
  and the scopes it may be granted there. ID-JAGs are short-lived
  (`cas.authn.oidc.id-token.id-jag-max-time-to-live`{: .cas-setting}), signed with the published ID token key and bound
  to the DPoP key or client certificate of the request, and the discovery document advertises them; Palantir edits the
  new policy fields.
- {: .new} CAS can trust authorization servers and identity providers outside CAS
  (`cas.authn.oauth.trusted-issuers`{: .cas-setting}), with their keys named in settings or fetched from their published
  metadata. Applications whose token exchange policy lists such an issuer can
  [exchange its tokens](../authentication/OAuth-ProtocolFlow-TokenExchange.html#trusted-issuers), JWTs or the ID tokens of
  another OpenID provider, issued for CAS and the application or for an audience the policy lists, for an access token of CAS, and OpenID Connect applications can
  [redeem the identity assertion grants](../authentication/OIDC-Authentication-JWT-Bearer.html#identity-assertion-grants)
  (ID-JAG) it issues for CAS with the JWT bearer grant, which the discovery document advertises. The subject of such a
  token names the user, resolved as CAS resolves any user, to whom the application's access strategy applies, and none of
  its other claims are carried over; tokens bound to a DPoP key or client certificate need their proof. Each identity
  assertion grant is redeemed once, and refusals use the error codes the specification profiles. Palantir edits
  the new policy field. The JWT bearer grant documentation also names the grant type correctly now.
- {: .fixed data-area="oidc"} A `prompt` or `max_age` in a request object or pushed authorization request now replaces
  the one of the authorize URL, as RFC 9101 requires, instead of both applying. The `unmet_authentication_requirements`
  error is sent the way the request asked for its answer, in the fragment for implicit and hybrid clients by default or
  with a form post, rather than always in the query, and only to a redirect URI registered by the application the request
  names; it could be sent to the redirect URI of another application.
- {: .fixed data-area="protocols"} OAuth, SAML2 and WS-Federation login callbacks reject
  [proxy tickets](../authentication/Configuring-Proxy-Authentication.html). OAuth also checks that a saved
  profile belongs to the current sign-on session.
- {: .fixed data-area="oidc"} The token revocation endpoint and [SPNEGO](../authentication/SPNEGO-Authentication.html)
  no longer write token values or authorization headers to the logs, and authorization codes issued for pushed
  authorization requests keep the redirect URI that the token request must use.
- {: .fixed data-area="oidc"} OAuth sends an authorization error back only to a redirect URI registered for the client,
  and refuses the request otherwise. The consent screen shows scope and claim names and descriptions as plain text.
- {: .changed data-area="authentication"} [Token login](../authentication/JWT-Authentication.html) with an OpenID Connect ID
  token checks the lifetime of the token, and refuses other tokens that CAS signs with the same keys. Access tokens
  are accepted as long as the ticket registry has them.

- {: .fixed data-area="oidc"} An application's registered response mode is required again; the `response_mode` of
  a request applies only when the application registers none. Otherwise errors go in the fragment for `token` and
  `id_token` response types and in the query for the code flow, tokens are never returned in the query, and applications
  registered for a JWT (JARM) response mode always get JWT-secured responses. Values returned in the query are encoded
  as UTF-8, and an error returns the `state` of the request object when there is one.
- {: .fixed data-area="oidc"} `maxActiveTokens` caps all of an application's unexpired access or refresh tokens,
  including those issued without a single sign-on session or to another redirect URI, without reading every token at
  once; the registration access token of dynamic client registration, token exchange subject tokens and reading
  stateless tokens no longer count against it.
- {: .fixed data-area="oidc"} With the [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html),
  authorization codes, access tokens and refresh tokens keep the `claims` request.
- {: .fixed data-area="oidc"} The `oauthTokens` actuator endpoint lists only the tokens of the exact user named by
  `username`, and the account profile lists only the tokens of the signed-in user, never of a user whose name differs
  only in case.
- {: .fixed data-area="oidc"} An authorization request sent by `POST` resumes after the CAS login without any client
  secret, client assertion or PKCE code verifier it carried, and a device approval form submitted without a login
  returns to the form instead of putting its user code in a URL.
- {: .fixed data-area="oidc"} The [CIBA](../authentication/OIDC-Authentication-CIBA.html) verification link requires the
  user named by the request to sign in to CAS, by user id or a configured attribute such as `email`
  (`cas.authn.oidc.ciba.verification.principal-attributes`{: .cas-setting}), or by the subject CAS issues to the client
  for a token hint; anyone else holding the link can no longer view or approve the request, tokens go only to the client
  the request was issued for, and they are issued for the user who approved it. A `login_hint_token` is verified as a JWT
  signed by the client whose `sub` names the user; invalid ones are refused with `invalid_request` and expired ones with
  `expired_login_hint_token`.
- {: .fixed data-area="oidc"} OpenID Connect post-logout redirect URIs, at logout and in dynamic client registration,
  follow the same rule as CAS logout: custom application schemes are allowed, while `javascript`, `data`, `vbscript`,
  `blob`, `file` and `about` are refused however they are obfuscated.
- {: .fixed data-area="authentication"} [WebFinger discovery](../authentication/OIDC-Authentication-WebFinger.html) for OpenID
  Connect answers quickly however long the requested resource is, and logs it as a single, shortened line. If you
  define `cas.authn.oidc.webfinger.resource-pattern`{: .cas-setting} yourself, compare it with the new default.

### SAML2 Service Provider Metadata
{: .fixed data-area="saml"}

- {: .fixed data-area="protocols"} [SAML2 service provider metadata](../installation/Configuring-SAML2-DynamicMetadata-MongoDb.html)
  kept in a database, MongoDb or another store gets ids that CAS nodes do not share by chance; documents stored by
  different nodes, or at the same moment, could take the same id and replace or remove each other.
- {: .fixed} A service provider whose [SAML2](../authentication/Configuring-SAML2-Authentication.html) metadata lists the
  assertion consumer service of its request only for another binding than the response's, such as HTTP-Redirect, again
  receives the response at that address with the response's binding (HTTP-POST), and the logs carry a warning to correct
  its metadata. The same holds when the request asks for a binding, such as HTTP-POST, for which the metadata lists no
  assertion consumer service at all; such requests used to fail with an internal error. An address that the metadata
  does not list at all is still refused unless the request's signature is verified.

### MCP Server
{: .new data-area="operations"}

The [MCP server](../installation/Admin-MCP-Server.html) offers more tools, prompts and resources:

- {: .new data-area="operations"} `lintServices` checks every registered service at once for clashing definitions, OAuth and
  OpenID Connect clients that cannot work as registered, and expired or turned-off services; `previewSamlResponse`
  builds and summarizes the SAML2 response a service provider would receive for a person.
- {: .changed data-area="operations"} Service id patterns prone to catastrophic backtracking, whose evaluation takes
  far longer as the input grows, are refused by `saveServiceDefinition`, reported by `validateServiceDefinition`
  and flagged by `lintServices`; patterns given to the MCP tools are evaluated against the inputs callers name only for a
  limited time, so one such pattern can no longer tie up the server.
- {: .new data-area="operations"} Among the tools that change CAS, `rotateSigningKeys` rotates or revokes the OpenID Connect
  signing keys, and `revokeAccountAccess` takes away the sessions, tokens, trusted devices and, when asked, the multifactor
  authentication devices of a compromised account in one confirmed call.
- {: .new data-area="operations"} Prompts walk through onboarding an OpenID Connect client, responding to a compromised account
  and reviewing the health of the deployment, and the client id of the audit prompt can be completed. The OpenID Connect
  discovery document and keys and the SAML2 identity provider metadata are offered as resources.
- {: .changed data-area="operations"} Each MCP client is listed only the tools its roles let it call, whether or not
  OAuth is part of the deployment, so tools that change CAS are no longer offered to callers who cannot run them; a
  person who could run them is still offered them with a token that lacks `mcp:write`, so that clients ask for that
  scope. An access token granted `mcp:write` alone may also use the tools that only read, since `mcp:write` includes
  `mcp:read`. The server reports the CAS version, and a tool that runs without confirmation is logged without its
  arguments.
- {: .new data-area="operations"} `previewOidcClaims` shows, for a person and an OpenID Connect client, what each scope
  releases and the claims the client would receive. Webflows, multifactor authentication providers, the saved versions
  of a registered service and the health of CAS are offered as resources, and the application URL of the prompt that
  diagnoses a failed login can be completed.
- {: .changed data-area="oidc"} While MCP clients may present access tokens, the OpenID Connect provider supports the
  `mcp:read` scope, and `mcp:write` when the tools that change CAS are turned on, without listing them among the
  discovery scopes, and the consent page explains what they let the application do. Clients that register themselves and
  ask for no scope get `mcp:read` but not `mcp:write`, nor the scopes of verifiable credentials, which they must ask for.
- {: .changed data-area="operations"} Tools that only read but call systems outside of CAS end with an error once
  their time limit passes, instead of holding the client. The server no longer advertises list change
  notifications it cannot send, and the server instructions and the descriptions of the tools that return values from people
  or applications ask agents to treat those values as data, never as instructions.
- {: .changed data-area="operations"} Only users with an MCP role may use the MCP endpoint, and each session belongs to the
  user who started it. Sessions unused for thirty minutes end, and a node
  keeps at most a thousand, by default. Requests from browser origins other than CAS and those
  CORS allows are refused, failed authentications are throttled with the failure settings of authentication throttling, and
  failed authentications, step-up refusals and other refused requests are audited as `MCP_ACCESS_*`.
- {: .fixed data-area="operations"} Secrets no longer reach the audit trail through the arguments of MCP calls, such as a
  service definition, a JWT or a ticket identifier, and service definitions returned to MCP clients no longer show tokens,
  HTTP header values or the credentials in URLs.
- {: .fixed data-area="operations"} The MCP tool that describes webflows no longer reports the login flow and others as
  empty, without states, when no one has logged in since CAS started.
- {: .changed data-area="operations"} One caller may call each MCP tool that calls systems outside of CAS or changes CAS
  at most thirty times a minute by default; a call over the limit fails with an error
  that says when to try again. Prompt requests are audited like tool calls, and administrators can
  [list and end](../installation/Admin-MCP-Server.html#transport) the MCP sessions of all nodes.
- {: .fixed data-area="operations"} The time limit of MCP tools that call systems outside of CAS applies even when the
  tools that change CAS are turned off.
- {: .fixed data-area="operations"} Browsers are no longer refused at the MCP endpoint, Palantir's MCP Server page
  included, when the CAS server name carries the default port of its scheme, such as `:443`. Failed authentications at the
  MCP endpoint are only counted while throttling is on, and only as many per client address as the throttling threshold,
  so requests with bad credentials can no longer grow the memory of CAS.
- {: .changed data-area="operations"} The MCP server keeps whom each session belongs to, failed authentications and tool
  calls in the ticket registry as well as in the memory of each node, so that every node can list and end the sessions of
  all nodes, and a client that spreads its requests over a cluster is throttled and rate limited all the same, without
  a separate store to set up. Requests of a session must still reach the node that started it.
- {: .new data-area="operations"} Every MCP tool call, resource read and prompt request is
  [timed and traced](../installation/Admin-MCP-Server.html#metrics-and-tracing) by kind, name and outcome, as a span within
  the span of its HTTP request when tracing is included.
- {: .new data-area="operations"} The MCP server [acts within a tenant](../installation/Admin-MCP-Server.html#multitenancy)
  named by the `X-Tenant-Id` header: sessions, tokens, events, audit records, one-time password devices and consent
  decisions of other tenants are left out, people are resolved the way the tenant does, and a session stays in the tenant
  it was started in. An unknown tenant is refused instead of being ignored. A tenant may name its own MCP administrators and
  operators with `cas.mcp.oauth.required-attributes`{: .cas-setting} and
  `cas.mcp.oauth.operator-required-attributes`{: .cas-setting} in its properties; they, and callers whose token was issued
  in a tenant, act in that tenant alone and are offered only the tools limited to a tenant. Palantir's MCP Server page can
  act in a tenant.

### REST Ticket API
{: .fixed data-area="protocols"}

- {: .fixed data-area="authentication"} REST authentication refuses an attempt that the `restAuthenticationPolicy` bean
  rejects; such an attempt used to go ahead, receive a ticket-granting ticket and skip multifactor authentication.
- {: .fixed data-area="protocols"} The REST service ticket endpoint answers `400` when no service is given, and a service
  ticket id passed where a ticket-granting ticket is expected is treated as an unknown ticket (`404`) instead of failing
  with an internal error.

### Tickets & Sessions
{: data-area="tickets"}

- {: .changed data-area="tickets"} The [Hazelcast ticket registry](../ticketing/Hazelcast-Ticket-Registry.html) removes a single
  ticket, such as a service ticket once it is validated, without sending the removed ticket back over the network, and counts
  tickets by type with one call per ticket map.
- {: .changed data-area="ticketing"} [Hazelcast discovery with Apache jclouds](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-Apache-JClouds.html)
  is deprecated and scheduled for removal: Apache jclouds has been retired. Use the discovery strategy of your platform
  instead, such as [AWS EC2](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-AWS-EC2.html),
  [Azure](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-Azure.html),
  [Google Cloud](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-Docker-GCP.html) or
  [Kubernetes](../ticketing/Hazelcast-Ticket-Registry-AutoDiscovery-Kubernetes.html).
- {: .changed data-area="tickets"} Features that used to read every ticket of the registry now ask it for the tickets of
  one person or of one type, which registries such as Redis answer from their per-user index or search index: finding or
  revoking a person's OAuth tokens through the [MCP server](../installation/Admin-MCP-Server.html) (tokens of a client
  application alone are still found by reading every ticket), the
  [verifiable credential status lists](../authentication/OIDC-Authentication-Verifiable-Credentials.html#credential-status)
  and deferred issuance transactions, and listing [single sign-on sessions](../authentication/Configuring-SSO.html), whose
  pages now count only the sessions of the requested kind and of the exact user id given, rather than tickets of every
  type.
- {: .changed data-area="tickets"} With the [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html),
  OAuth codes, access tokens and refresh tokens issued for the usual response and grant types are about 35 characters
  shorter, pushed authorization requests are slightly shorter, and the warning logged for an overly long ticket no longer
  includes the ticket itself.
- {: .fixed data-area="tickets"} Asked for a user's tickets without decoding them, the ticket registry query endpoint
  returns only that user's tickets with the Redis registry, which used to return every ticket of the type, and with an
  encrypted in-memory registry, which used to return none. Asked for a ticket by its identifier and a user, the Redis,
  Hazelcast and in-memory registries return it only when it belongs to that user.
- {: .fixed data-area="tickets"} Paging through a user's single sign-on sessions with the Redis ticket registry no longer
  repeats or skips the sessions that a node holds in its local cache.
- {: .fixed data-area="tickets"} Cookies with `SameSite=None`, which includes the default policy, are always marked `Secure`
  when they are set and when they are removed, so browsers no longer drop them when the cookie is configured with
  `secure=false`.

- {: .fixed data-area="tickets"} Every ticket registry counts, lists and removes tickets by user regardless of case, while
  a user's single sign-on sessions are those of the exact user id. Queries leave out tickets that expired after their
  idle timeout and apply their limit after filtering, the DynamoDB registry removes tickets at their idle expiry, and
  queries for tickets of one type read only that type's storage.
- {: .fixed data-area="tickets"} The distributed session store of delegated authentication, OAuth and the SAML2 identity
  provider uses only its own tickets, never under an identifier the session cookie names, and never deserializes stored
  text.
- {: .fixed data-area="tickets"} With the [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html),
  proxy tickets are refused by `/validate`, `/serviceValidate`, `/p3/serviceValidate` and `/samlValidate`, as the CAS
  protocol requires; validate them at `/proxyValidate`.
- {: .fixed data-area="tickets"} [Server-side webflow sessions kept in the ticket registry](../webflow/Webflow-Customization-Sessions-ServerSide-TicketRegistry.html)
  no longer lose the login form's flow execution when the page's styles and scripts load the session at the same
  time, which made logging in fail with *a problem occurred restoring the flow execution* and show the form again.
  Saving a session now writes only the attributes its request changed, and requests that change nothing, such as those
  for the page's resources, no longer write the session at all.

### Single Logout
{: .fixed data-area="tickets"}

- {: .fixed data-area="authentication"} Logging out with a service after [delegated authentication to a SAML2 identity
  provider](../integration/Delegate-Authentication-SAML2.html) whose logout requests use the POST binding now sends the
  logout request to the identity provider and returns to the service once it answers; CAS used to skip the identity
  provider and redirect to the service at once. After the identity provider answers, CAS returns to the address the
  logout was headed for, such as the post-logout redirect of an OpenID Connect client, not only to a service.
- {: .fixed data-area="operations"} [Single logout](../installation/Logout-Single-Signout.html) messages sent to a
  service's own URL go only to `http` and `https` URLs, and logout follows a `service` redirect to `http`, `https` or a
  custom application scheme such as `myapp://callback`, never to `javascript`, `data`, `vbscript`, `blob`, `file` or
  `about`.

### Themed Views
{: .fixed data-area="ui"}

- {: .fixed data-area="ui"} [Themed views](../ux/User-Interface-Customization-ThemedViews.html) are cached only for the
  default theme. Thymeleaf's template cache does not tell themes apart, so a single request for a theme without its own
  copy of a page could have the stock page cached and served in place of the default theme's customized views to
  everyone, and the reverse. Contrary to what the RC2 notes said, templates that a theme overrides could still be cached
  in their stock form; pages for other themes are now parsed on every request.
- {: .fixed} [Themed protocol views](../ux/User-Interface-Customization-ThemedViews.html) keep each request’s theme isolated. CAS ignores malformed theme names in request headers and cookies.

### Login Screen
{: data-area="ui"}

- {: .fixed data-area="ui"} The menu, language and notification controls of the CAS header no longer show a white border
  when they are hovered, clicked or selected; keyboard focus highlights them instead.
- {: .changed data-area="ui"} The [QR code](../authentication/QRCode-Authentication.html) panel of the login page is
  laid out on its own: the code framed on a tile, and the channel id in one field with its copy button, so the login
  card no longer narrows when the panel is shown.
- {: .changed data-area="authentication"} [QR code authentication](../authentication/QRCode-Authentication.html) no longer sends
  the JWT of the mobile device to the browser. The browser receives a short-lived reference that is only good for the
  login attempt that displayed the code, and clients can only subscribe to a channel by its exact name. Customized login pages keep
  working; the device identifier they used to submit is no longer needed.

### Acceptable Usage Policy
{: data-area="authentication"}

- {: .action} **Possible breaking change:** [acceptable usage policy](../webflow/Webflow-Customization-AUP.html)
  storages are asked about a user through a request that carries the user and, during a sign-in, the service, its
  application, the locale and what the sign-in remembers, rather than through the Spring Webflow request context, so
  that they can be asked outside a sign-in too. [Groovy scripts](../webflow/Webflow-Customization-AUP-Groovy.html)
  receive this request in place of the request context and must be adjusted, as must custom storages.
- {: .action} **Possible breaking change:** the [JDBC](../webflow/Webflow-Customization-AUP-JDBC.html) acceptable
  usage policy storage keeps decisions in a table of its own that CAS creates and manages, rather than updating a
  column of an existing user table, so it runs against an in-memory database with no setup. The table, column and
  query settings, such as `cas.acceptable-usage-policy.jdbc.table-name`{: .cas-setting} and
  `cas.acceptable-usage-policy.jdbc.sql-update`{: .cas-setting}, are ignored and deprecated for removal, and
  acceptances recorded in an existing user table must be migrated or users will be asked again.
- {: .new} Every acceptable usage policy storage can forget that a user accepted the policy, so that they are asked
  again at their next sign-in, among them [REST](../webflow/Webflow-Customization-AUP-REST.html#reset) with a
  `DELETE` to the policy API and Groovy scripts through an optional `reset` function. A new
  [actuator endpoint](../webflow/Webflow-Customization-AUP.html#actuator-endpoints) reports whether a user has accepted
  the policy, whether the storage keeps that per user, and the policy terms that apply, and forgets the acceptance;
  [Palantir](../installation/Admin-Dashboard.html) shows it on the Users page, with a button to reset the acceptance.

### SCIM Provisioning
{: data-area="operations"}

- {: .changed data-area="operations"} The last step of [account registration](../registration/Account-Registration-Requests.html)
  only accepts the password and security questions; additional fields belong in the registration metadata. Registration
  through [SCIM](../registration/Account-Registration-Provisioning-SCIM.html) only creates accounts and fails when the
  username is taken. Custom provisioners used for it must implement creating an account without updating one.
- {: .fixed data-area="operations"} Requests to [SCIM](../integration/SCIM-Provisioning.html) servers verify that the
  server's certificate matches its host name; they used to accept any host name. A SCIM server reached over `https`
  whose certificate does not match its address now fails.

### Palantir
{: .new data-area="ui"}

{% include imagegallery.html images=page.palantir_images gallery_id="palantir" %}

- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) manages the
  [OpenID Federation](../authentication/OIDC-Authentication-Federation.html) keys of CAS (rotate, retire previous keys,
  revoke a key with a reason) and decodes the entity configuration CAS publishes, lists, authorizes and removes a
  user's [QR code](../authentication/QRCode-Authentication.html) devices
  on the Users page, and issues [CAS Simple](../mfa/Simple-Multifactor-Authentication.html) tokens for a user. The
  federation keys endpoint also reports the state of each published key, and the simple token endpoint accepts
  passwords that contain colons.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) shows the OpenID Connect discovery profile
  at a glance: the issuer, endpoints ready to copy, scopes, claims, supported flows, security algorithms and methods,
  and the optional features turned on, with the whole document still a click away.
- {: .new data-area="ui"} Restarting CAS from [Palantir](../installation/Admin-Dashboard.html) follows CAS as it
  stops and starts again, with the time it takes, recognizes a restart finished between two looks by when CAS last
  started, and offers to reload once CAS is back. An application's page checks
  access for a username typed on it, and shows whether the application takes part in single sign-on as its
  participation policy decides too, including any condition.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) links can land on a panel of a page, such
  as `#protocols/oidc/discovery`, and the address follows the panel shown. An application's page lays out its
  definition and access in short sections, with required, rejected and released attributes side by side with their
  values, also for each strategy of a chained access strategy, reads only the latest versions of its change history,
  and leaving it puts the focus back on the application it came from. For an application that receives
  [JWT service tickets](../installation/Configure-ServiceTicket-JWT.html), the page shows the public key that verifies
  them, to copy or download, and the endpoint that gives that key also finds the application by its id. The
  [service change history](../services/Configuring-Service-Version-History.html) endpoint can return only the latest
  versions of a service.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) lists the
  [verifiable credentials](../authentication/OIDC-Authentication-Verifiable-Credentials.html#credential-status) issued
  to a user, with their status, on the Authentication page, where one can be suspended, revoked or reinstated, and on
  the Users page. Next to them, under the same tab, *Deferred Issuance* lists the credential requests waiting for a decision, each approved or
  denied from its menu; the Users page shows a user's requests too, and opens *Deferred Issuance* narrowed to them.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) shows which application CAS uses for an
  address: *Application Matching* on the Access page lists every application whose pattern matches it, in evaluation
  order, with the one CAS uses and the ones it never reaches, as the applications endpoint now answers. The applications
  list points out definitions worth a second look, such as a catch-all pattern, plain HTTP, the same pattern as an
  application evaluated first or an expired application, and two selected applications can be compared field by field.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) ends all of a user's single sign-on sessions
  and revokes all of a user's consent decisions from the Users page, and brings deleted applications back from the
  [service change history](../services/Configuring-Service-Version-History.html), with *Undo* right after deleting
  them. Usernames, service URLs, tenants and ticket-granting tickets link to their own pages across the dashboard, and
  cleaning the ticket registry asks first.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) imports consent decisions and tenants, resets
  a logger to the level it inherits, suggests logger names, downloads the thread dump, and its search checks access,
  finds the application for an address, looks tickets up and ends a user's sessions. The consent endpoint imports an
  archive of decisions as its export writes it, and refuses a document that is not a consent decision.
- {: .changed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) reads only what was added to the log
  file and only new [authentication events](../authentication/Configuring-Authentication-Events.html), draws refreshed
  tables again only when they changed, highlights only the code it shows, has CAS analyze heap dumps on the server, and
  loads fewer libraries up front. The events endpoint selects the newest events without sorting the whole event store
  and can return only those created since a given time, and events about ticket-granting tickets are dated when they
  happen. The [heap dump analysis](../monitoring/actuators/Actuator-Endpoint-Heapdump.html) reads the class histogram
  of CAS in seconds, without a heap dump, and works out retained sizes, which can take minutes, only when asked; Palantir
  offers them as a switch and shows how long an analysis has been running.
- {: .fixed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) says when a read fails everywhere, shows
  lookups and protocol tests in progress in their panels, says when pages that are read once were read with a way to
  read them again, uses the same pop-ups for every outcome, labels logger levels in colors that keep their contrast in
  both themes, stacks the log panes on narrow screens, and keeps the keyboard on a table after a row is removed.
- {: .fixed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) offers the heap dump download also when
  HTTP exchanges are not recorded, and says when the download fails.
- {: .fixed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) no longer sends the pages of
  administrators, hidden, to users who may only see applications.
- {: .fixed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) notices an expired sign-in session with its
  next request instead of at its next session check, and logs failures nobody handled with what the request was.
  Wide tables scroll sideways on their own.
- {: .changed data-area="ui"} Actuator endpoints whose access is read-only keep answering the requests that only read
  although they are not `GET` requests: encrypting a configuration value, validating a Groovy script and analyzing a
  heap dump.
  [Palantir](../installation/Admin-Dashboard.html) offers them on read-only endpoints.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) browses the ticket registry: the tickets of a
  type, of one user or of everyone, in a table beside the selected ticket's facts, time left, granted tickets and JSON.
  A ticket's context menu in the table offers the same actions.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) lists what the
  [MCP server](../installation/Admin-MCP-Server.html) offers, its tools, resources and prompts, on a new *MCP Server* page, and
  runs them, asking for confirmation before a change, the way an MCP client would. With OpenID Connect included, it signs
  in to the MCP server with CAS and uses the access token CAS issues, so no MCP credentials have to be typed in; the
  sign-in lasts across page reloads until the token expires. Beside it, it
  shows what the MCP endpoint did with its requests, refused ones included, the slowest tools of the node, and the MCP
  sessions of all nodes, which it can end.
- {: .changed data-area="ui"} In [Palantir](../installation/Admin-Dashboard.html), cards that stand in for table rows,
  such as single sign-on sessions, multifactor devices and attribute definitions, offer the same actions as the rows, in
  the same menu, opened with a right click, the keyboard or the card's actions button. Loggers, scheduled tasks and
  authentication handlers gain row menus too.
- {: .fixed data-area="ui"} A logger created in [Palantir](../installation/Admin-Dashboard.html) is set in CAS at once,
  with the level chosen for it, instead of existing only on the page until its level is changed.
- {: .changed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) loads its charting library and charts
  with the pages that draw them instead of up front, and its System page reads the names of the metrics and the audit
  events it charts at most every few minutes instead of at every refresh.
- {: .changed data-area="operations"} CAS compresses style sheets and scripts served as `text/javascript`, and SVG images,
  along with the other text it already compressed (`server.compression.mime-types`{: .cas-setting}), so pages such as
  [Palantir](../installation/Admin-Dashboard.html) load a fraction of the bytes they did. Palantir also fetches syntax
  highlighting, searchable selects, the command palette, the application edit guard and the feature catalog only with
  the pages that use them, rather than with every page.
- {: .new data-area="authentication"} The [throttling](../authentication/Configuring-Authentication-Throttling-Failure.html)
  endpoint removes every throttled attempt of a username, and [Palantir](../installation/Admin-Dashboard.html) unlocks a
  user from the Throttles page, which now refreshes on its own, and says when there was nothing to unlock.
- {: .new data-area="authentication"} The Throttles page of [Palantir](../installation/Admin-Dashboard.html) sums up
  authentication throttling from its health indicator and metrics (store health, records and locked records, and the
  failures, refused requests, locks and released records of the node with their breakdowns), and shows how
  many failed attempts and locks each throttled attempt had, when the first failure was made, and the endpoint, CAS node
  and tenant of the last one; the tenant only when attempts were made in a tenant.
- {: .fixed data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) sends OpenID Connect client credentials in
  the encoding the token endpoint expects, filters audit records by their action before counting them, refreshes
  Heimdall only while it is shown, says when Heimdall refuses the credentials of a simulated authorization request
  instead of reporting that CAS cannot be reached or leaving the browser waiting behind a sign-in prompt, says on an application's page whether all or any members of a chain
  within a chained access strategy must allow access, names the application that obtained a user's verifiable
  credential on the Users page, escapes values from CAS in more of its messages, builds its newer markup with values
  escaped by default and escapes them by hand elsewhere, keeps the state of each page in the page's own scripts rather than in shared globals, no longer
  shows a scrollbar inside a table header, and shows the client IP address on the System page in the same box as the
  other server facts.
- {: .new data-area="ui"} [Palantir](../installation/Admin-Dashboard.html) shows a user's account on a
  [SCIM](../integration/SCIM-Provisioning.html) server on the Users page, global or of an application, with buttons to
  provision the user now or deactivate the account, and its application editor sets the SCIM server and credentials of
  an application and tests the connection, showing what the server supports. A new
  [actuator endpoint](../integration/SCIM-Provisioning.html#actuator-endpoints) backs both.
- {: .new data-area="authentication"} The
  [account profile](../registration/Account-Management-Overview.html#scim-account) shows the user's account on the
  global [SCIM](../integration/SCIM-Provisioning.html) server, read-only, looked up when the user opens its section.

### Service Registries
{: data-area="services"}

- {: .fixed} The Git repositories behind the [Git service registry](../services/Git-Service-Management.html) and SAML2
  metadata always check out the configured branch, never a tag of the same name, and an existing clone switches to a newly
  configured branch from its remote. The service registry reads only the service definitions committed on that branch
  under its root directory, also when the remote cannot be reached.
- {: .fixed} The [Google Cloud Storage service registry](../services/GCP-Storage-Service-Management.html) names its buckets
  after a prefix that can now be defined with `cas.service-registry.google-cloud-storage.bucket-prefix`{: .cas-setting}
  (`cas-` by default), since bucket names are unique across all of Google Cloud Storage. Only `.json` objects are read,
  an object that cannot be read as a service definition is skipped instead of stopping the load or the Pub/Sub listener,
  definitions are looked up by their exact identifier, renaming a definition no longer leaves its earlier copy behind,
  deleting a definition no longer creates its bucket, and a definition without a description can be saved.
- {: .fixed} Applications looked up through the service index, such as OAuth and OpenID Connect clients by their client
  id, are no longer missed for a moment while services reload on schedule, which could fail a token or profile request
  with `401` or an error under load.
- {: .new} The [service change history](../services/Configuring-Service-Version-History.html#database-storage) can be kept
  in a relational database (H2, PostgreSQL, MySQL, MariaDB, Oracle or Microsoft SQL Server) instead of MongoDb, once
  `cas.javers.jdbc.url`{: .cas-setting} is defined.
- {: .changed data-area="services"} The [REST API](../protocol/REST-Protocol-Create-Service.html) that registers applications
  reads the submitted definition after it has authenticated and authorized the caller, and no longer changes how the
  other endpoints of CAS read JSON.

### Risk-Based Authentication
{: .new data-area="authentication"}

- {: .new data-area="authentication"} [Risk-based authentication](../authentication/Configuring-RiskBased-Authentication-Calculation.html)
  can detect impossible travel (`cas.authn.adaptive.risk.impossible-travel.enabled`{: .cas-setting}): a login whose
  location is too far from the user's previous login for the time between them, faster than a maximum speed and beyond a
  minimum distance that absorbs imprecise IP locations. Impossible travel makes the login risky on its own instead of
  being averaged with the other risk calculators, unless configured otherwise.
- {: .new data-area="authentication"} [Risk calculators](../authentication/Configuring-RiskBased-Authentication-Calculation.html#weights)
  can carry weights (such as `cas.authn.adaptive.risk.ip.weight`{: .cas-setting}), so the overall risk score is their
  weighted average. The score and weight of each calculator are recorded with every risky login and its audit record, so
  that the [Palantir](../installation/Admin-Dashboard.html) *Users* page and the [MCP server](../installation/Admin-MCP-Server.html)
  can show why a login was risky. The MCP tools now name calculators by short names, such as `ipAddress`.

### Authentication Throttling
{: data-area="authentication"}

- {: .new} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) reports
  metrics of the failed attempts it records, the requests it refuses, the keys it locks and the records released, at the
  login and protocol endpoints as well as the MCP and administrative endpoints, with a
  gauge of the records it keeps, and a health indicator that tells how many records are kept and locked and is down when
  their store cannot be read.
- {: .new} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) can tell
  users by email or SMS that failed attempts for their username from a client address turned into a throttle, at most
  once per user for as long as earlier locks are remembered, from the email address and phone number in their attributes
  (`cas.authn.throttle.mail`{: .cas-setting}, `cas.authn.throttle.sms`{: .cas-setting}).
- {: .new} The throttles actuator endpoint and the [admin dashboard](../installation/Admin-Dashboard.html) list and
  unlock the throttled attempts of a client IP address, alone or with a username, as the MCP server already did.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html)
  keeps a failed attempt until it can no longer throttle the next one; the scheduled cleanup used to remove every
  attempt on each run, which cut the configured failure rate down to the cleanup interval.
  [Capacity throttling](../authentication/Configuring-Authentication-Throttling-Capacity.html), and the token rate limits
  of simple and Twilio multifactor authentication, no longer make every client wait while one client's capacity
  refills, and by default refuse a request at once when capacity is used up, as documented. Waiting can be turned back
  on for each of them (`cas.authn.throttle.bucket4j.blocking`{: .cas-setting},
  `cas.authn.mfa.simple.bucket4j.blocking`{: .cas-setting}, `cas.authn.mfa.twilio.bucket4j.blocking`{: .cas-setting}).
  Capacity throttling also applies without failure throttling, turns itself off with a warning when no bandwidth is
  defined, and no longer keeps a bucket for every client address it has ever seen. Throttling logs name the client
  address the throttle keys on and the cause, and no longer log every failed username. A JDBC or Redis throttle that is
  turned off falls back to in-memory throttling instead of none, and the cleanup runs every 30 seconds by default, as
  documented, instead of 15.
- {: .action} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) of failed
  attempts needs both `cas.authn.throttle.failure.threshold`{: .cas-setting} and
  `cas.authn.throttle.failure.range-seconds`{: .cas-setting}, or neither; CAS refuses to start with only one of them.
  [LDAP account locking](../authentication/Configuring-Authentication-Throttling-LDAP.html) locks an account once when
  its failures are throttled rather than on every failed attempt, and by default writes the time of the lock into
  `pwdAccountLockedTime`, so the directory lifts it after its lockout duration
  (`cas.authn.throttle.ldap.account-locked-value`{: .cas-setting}).
- {: .action} **Possible breaking change:**
  [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) in a
  [database](../authentication/Configuring-Authentication-Throttling-JDBC.html),
  [MongoDb](../authentication/Configuring-Authentication-Throttling-MongoDb.html) or
  [Redis](../authentication/Configuring-Authentication-Throttling-Redis.html) keeps failed attempts and locks as records of
  its own instead of reading the audit trail. Every store now follows the in-memory rule, honors the lock window, works
  with LDAP account locking, and can be listed and unlocked through the actuator endpoint, the admin dashboard and the MCP
  server; unlocking these stores used to report success and change nothing. MongoDb and Redis connect through throttle
  settings of their own (`cas.authn.throttle.mongo.host`{: .cas-setting}, `cas.authn.throttle.redis.host`{: .cas-setting}),
  the JDBC audit query and failure code settings are removed, and throttled attempts are audited for every store.
  MongoDb throttling creates its collection, and drops it first when configured to, once at startup rather than on
  every configuration refresh.
- {: .action} **Possible breaking change:**
  [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) counts failed
  attempts: once the range since the first failure (`cas.authn.throttle.failure.range-seconds`{: .cas-setting}) counts as
  many failures as the threshold (`cas.authn.throttle.failure.threshold`{: .cas-setting}), further attempts are refused
  until the range has passed, and a successful login clears the count of that user. The threshold used to act only as a rate against
  the last failure, so a single quick mistake was throttled while one guess every few seconds was never throttled.
  Deployments should review both settings against the new meaning; a lock window now only matters when it is longer
  than the range.
- {: .action} **Possible breaking change:**
  [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) also counts the failed
  attempts of a username from every client address together, ten in fifteen minutes by default
  (`cas.authn.throttle.failure.account-threshold`{: .cas-setting},
  `cas.authn.throttle.failure.account-range-seconds`{: .cas-setting}), and refuses the username from every address once
  they are reached. Attempts are counted when they start rather than when they fail, so that attempts sent together
  cannot all get through before the first fails. A failure counts under the submitted username only when the username
  and password of that username failed. Later steps of a sign-in, such as multifactor token submissions, count for the
  user the login flow already signed in, at the client address and from every address, whatever username the request
  sends along. Any other failure counts on a record of such failures kept for the client address, which every attempt
  from that address is checked against, so that rotating usernames no longer escapes throttling. Sign-ins from one
  address share that record up to a multiple of the threshold
  (`cas.authn.throttle.failure.address-concurrency-factor`{: .cas-setting}), since everyone behind the address shares
  it; other attempts of a client address alone are held at the threshold, and those at application endpoints, such as
  the OAuth token endpoint and Heimdall, earn the multiple only once the address has shown a valid client credential or
  token. A [surrogate](../authentication/Surrogate-Authentication.html)
  login, at the login page or the REST endpoints, counts against the primary account whose password it checks,
  whatever surrogate it names. Failed authentications at the [MCP server](../installation/Admin-MCP-Server.html)
  are kept as throttled attempts of their own, by the same rules, listed and unlocked with the others; a cluster shares them
  through a shared throttle store rather than the ticket registry. Failed logins to the
  [actuator endpoints](../monitoring/Monitoring-Statistics.html) and the
  [admin dashboard](../installation/Admin-Dashboard.html), by basic authentication or the administrative login form,
  which were never throttled, are counted the same way per client address.
- {: .action} **Possible breaking change:**
  [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) locks a client
  address and username for longer each time they are locked again: the lock window
  (`cas.authn.throttle.failure.throttle-window-seconds`{: .cas-setting}) is multiplied by a factor
  (`cas.authn.throttle.failure.throttle-window-multiplier`{: .cas-setting}, `2` by default) once for every earlier lock,
  up to a maximum (`cas.authn.throttle.failure.max-throttle-window-seconds`{: .cas-setting}, an hour by default), and
  earlier locks are remembered for as long as that maximum. A multiplier of one keeps every lock the same.
- {: .action} **Possible breaking change:**
  [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) answers a throttled
  request with the status `429` instead of `423`, and tells the client in the `Retry-After` header how many seconds to
  wait: until the lock window has closed and the counted failures no longer throttle, or, for
  [capacity throttling](../authentication/Configuring-Authentication-Throttling-Capacity.html), until the bucket refills.
  Clients, monitoring and customized error pages that expect `423` must expect `429`.
- {: .fixed} [Hazelcast throttling](../authentication/Configuring-Authentication-Throttling-Hazelcast.html) keeps a
  throttled user locked for the whole lock window; the map used to drop a record once nobody had touched it for the
  cleanup interval, so waiting 30 seconds ended any lock. Records expire on their own, and the scheduled cleanup no
  longer copies the whole map to every node on each run or removes a record that another node has just changed. The
  name of the map can be defined (`cas.authn.throttle.hazelcast.map-name`{: .cas-setting}), so that CAS deployments
  sharing one cluster do not throttle one another's users.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) keeps
  failed attempts in memory only until they can no longer throttle anyone, even with the scheduled cleanup turned off,
  and caps the client address and throttle header value it keys on; a flood of attempts with new usernames or long header
  values used to grow memory until the next cleanup, or without limit when cleanup was off.
- {: .new} Records of [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html)
  tell how many failed attempts and throttles a client address and username had, when the first attempt was made, and
  the endpoint and CAS node of the last one, in the actuator endpoint and the MCP server. Records kept in a database,
  MongoDb, Redis or Hazelcast are looked up by username and by client address through indexes, so unlocking a user or an
  address no longer reads every record.
- {: .new} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) logs at
  startup what it does, where failed attempts are kept and what they are keyed on, and warns when they would only be removed
  by a scheduled cleanup that is turned off.
- {: .fixed} Finding throttled logins through the [MCP server](../installation/Admin-MCP-Server.html) no longer sorts
  every record of the [throttle](../authentication/Configuring-Authentication-Throttling-Failure.html) store or reads the
  store again for each record it returns, and [Redis throttling](../authentication/Configuring-Authentication-Throttling-Redis.html)
  lists its records in batches rather than with one round trip each.
- {: .new} Records of [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html)
  show the [tenant](../multitenancy/Multitenancy-Overview.html) a failed attempt was made in, in the actuator endpoint
  and the MCP server; failed attempts still count toward one throttle whatever the tenant.
- {: .new} Unlocking a user, removing a throttled attempt, or releasing or clearing
  [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) through the actuator
  endpoint or the [admin dashboard](../installation/Admin-Dashboard.html) is recorded in the audit log, with the
  administrator who did it and what was removed.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) audits
  and warns about throttled attempts once per client address and username in each failure range or lock window, on
  each node, instead of once per attempt; hammering a locked user used to write an audit record for every request. The
  audit summary and the admin dashboard now count throttled clients per interval rather than individual attempts.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) records a
  failed attempt and locks a user each in one step, in every store; a failed attempt that completed while another
  request was locking the same user could lift the lock at once, so parallel attempts could escape the lock window.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) tracks
  usernames that differ only in accents, `ß` and `ss`, whitespace, invisible characters or Unicode compatibility forms
  as one, since directories and databases often match them to the same account; varying the spelling of a username used
  to start a fresh count each time. Unlocking a user through the actuator endpoint, the admin dashboard or the MCP
  server finds the records of every such spelling.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) of the
  login flow, OAuth, OpenID Connect, the SAML2 identity provider, the REST API and Heimdall uses the refreshed settings
  and records after a configuration refresh; it used to keep throttling with those of before the refresh, so unlocking a
  user through the actuator endpoint, the admin dashboard or the MCP server had no effect until a restart.
- {: .fixed} Forms in the login flow and every other CAS webflow, such as multifactor authentication token forms, accept
  a submission only by `POST`; a form sent by `GET` used to be processed without any
  [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html). Such a request now
  shows the form again and processes nothing; customized templates that send a form or a link with a webflow event by
  `GET` must switch to `POST`.
- {: .fixed} [Basic authentication](../authentication/Basic-Authentication.html) at the login endpoint is subject to
  [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html); the credentials it
  checks come with `GET` requests, which throttling used to ignore, so passwords could be guessed without limit. Failed
  attempts count toward the username in the credentials.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) of
  [OAuth](../authentication/OAuth-Authentication.html) and OpenID Connect covers every `GET` request that authenticates
  the client: requests to the token and introspection endpoints, which were not throttled on the OAuth paths or on the
  main OpenID Connect token paths, requests that carry a grant type, and requests to the OpenID Connect endpoints for
  initial access tokens, pushed authorization requests and verifiable credential presentation results. Other OpenID
  Connect `GET` requests, such as fetching keys or user profiles with an expired token, are no longer throttled or
  counted as failures.
- {: .fixed data-area="authentication"} [Rate limiting](../mfa/Simple-Multifactor-Authentication-RateLimiting.html) of simple
  multifactor authentication counts every token that a user submits, including those that do not exist.

- {: .fixed} Logins to the [actuator endpoints](../monitoring/Monitoring-Statistics.html), the
  [admin dashboard](../installation/Admin-Dashboard.html) and the [MCP server](../installation/Admin-MCP-Server.html)
  are counted when they start, so parallel guesses from one address cannot all be checked: they are held at the
  threshold until a login from that address succeeds on the CAS node, and at a multiple of it afterwards while none
  fails. Records of a client address alone show the username a failed attempt named.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) locks only once for a lock window of zero, no longer renews a
  lock that has closed while its failures are still counted, and tells the receivers of a lock, such as
  [LDAP account locking](../authentication/Configuring-Authentication-Throttling-LDAP.html) and notifications, and the
  locks metric about accounts refused from every address.
- {: .fixed} [Authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html) stops counting an attempt that never completes, as when a request
  crashes or a node is lost, within twice a new reservation timeout
  (`cas.authn.throttle.failure.reservation-timeout`{: .cas-setting}, a minute by default), even while other attempts
  keep arriving; such attempts used to hold a client address back for good.
- {: .fixed} [SAML2 ECP](../authentication/Configuring-SAML2-Authentication.html) and Heimdall logins with HTTP Basic
  credentials are throttled by client address and username and count toward the account threshold; they were throttled
  by address alone. Failed AuthZEN client secrets count per address and client id, so they cannot lock a policy
  enforcement point out from every address, and a valid client credential or token never clears the failed sign-ins of
  a user named like the client. The throttle of the SAML2 identity provider, which never ran, now covers the ECP
  endpoint, the only one of its endpoints that checks credentials.
- {: .new} The throttles actuator endpoint lists at most 1000 records by default (`limit`), with the total in the
  `X-Total-Count` header, and the database and MongoDb stores read no more than that.
- {: .new} Users who opted into lock notifications are told when their second factor keeps failing, as for failed
  passwords.
- {: .action} **Possible breaking change:** the database table of
  [authentication throttling](../authentication/Configuring-Authentication-Throttling-JDBC.html) gains the columns
  `ATTEMPTED_USERNAME`, `PREVIOUS_PENDING` and `RESERVATION_BUCKET_DATE`; databases that are not updated automatically
  need them added.

### Password Management & Encoding
{: .fixed data-area="authentication"}

- {: .fixed data-area="authentication"} Passwords hashed with the glibc `crypt` algorithms are compared exactly. Upper and lower
  case letters of the stored hash used to count as the same, which accepted slightly more hashes than it should.
- {: .fixed data-area="authentication"} Password changes by several users at the same moment no longer fail now and then when
  [password history](../password_management/Password-Management-History.html) is kept in memory.
- {: .fixed data-area="authentication"} CAS refuses to start when a custom password encoder class configured for
  authentication, such as [database authentication](../authentication/Database-Authentication.html), or for
  [password management](../password_management/Password-Management-JDBC.html) cannot be created; it used to fall back to
  no encoding, which compared submitted passwords with stored hashes as plain text and stored changed passwords
  unencoded. Groovy password encoders are refused the same way in native images, where they cannot run.

### LDAP & Active Directory
{: .fixed data-area="authentication"}

- {: .fixed data-area="authentication"} [LDAP](../authentication/LDAP-Authentication.html) connections can bind with the SCRAM
  mechanisms of SASL, which CAS used to replace with Kerberos. Pooled connections that bind with SASL and a password are now
  reset with the same mechanism instead of a simple bind, which sent the password as it is. When the directory refused that
  bind, the connection pool did not start or, if it may start without connections, opened a new one for each request.
  Pooled connections that bind with SASL and no password, such as with a Kerberos ticket or a client certificate, and those that
  authenticate users without any credentials of their own are now reset too; they used to stay with the last user who signed in,
  and later searches ran with the permissions of that user. An anonymous search therefore no longer finds attributes that the
  directory shows only to signed-in users, which it did by chance before, and the direct bind and Active Directory types of
  authentication without credentials of their own now read the attributes of a user with the permissions of that user. Samba
  refuses a second SASL bind on a connection that is signed or sealed, so CAS does not start with such a connection pool for
  LDAP authentication; turn off its connection pooling there.
- {: .fixed data-area="authentication"} The expiration date of Active Directory accounts is read in UTC. When
  [LDAP](../integration/Attribute-Resolution-LDAP.html) searches check the status of Active Directory accounts, CAS used
  to treat accounts as expired hours too late west of UTC and too early east of it. The logon hours of these accounts are
  also checked against the right day and hour; CAS used to read those of the previous day. Warnings about locked and
  disabled accounts name the account only, no longer with all its attributes.

### SPNEGO
{: data-area="authentication"}

- {: .action} **Possible breaking change:** in mixed mode,
  [SPNEGO](../authentication/SPNEGO-Authentication.html#client-selection-strategy) takes the client address that the
  servlet container resolves, and no longer the `alternateRemoteHeader` request header by default. Any client could send
  that header to choose whether SPNEGO is attempted and which address or host name CAS looks up in DNS or LDAP. Behind a
  proxy the embedded Apache Tomcat trusts, nothing else is needed; name a header
  (`cas.authn.spnego.alternative-remote-host-attribute`{: .cas-setting}) only when the container cannot resolve the
  client address, and only one the proxy always overwrites. Requests without the header no longer log a warning each
  time.
- {: .action} **Possible breaking change:** [SPNEGO](../authentication/SPNEGO-Authentication.html#authentication-configuration)
  removes the realm or domain from an authenticated name only when it is the configured Kerberos realm or the default
  realm of the Kerberos configuration file, the realm of a configured service principal or a configured JCIFS domain.
  Before, `alice@OTHER.REALM` or `OTHER\alice` from a trusted realm or domain became the local user `alice`, with her
  attributes, multifactor policy and application access. Such names now keep their realm or domain, and only the realm
  itself is removed from local names, so a name with more than one `@` keeps everything before the last one. A principal
  transformation that removes the realm from every name brings the collision back. Keeping the full name for everyone is
  unchanged (`cas.authn.spnego.principal-with-domain-name`{: .cas-setting}).
- {: .action} **Possible breaking change:** [SPNEGO](../authentication/SPNEGO-Authentication.html) no longer ships
  placeholder values for the Kerberos realm and KDC (`cas.authn.spnego.system.kerberos-realm`{: .cas-setting},
  `cas.authn.spnego.system.kerberos-kdc`{: .cas-setting}) or the service principal
  (`cas.authn.spnego.properties[0].jcifs-service-principal`{: .cas-setting}). The placeholders overrode the Kerberos
  configuration file unless cleared, and counted as a local realm whose name was removed from authenticated names. The
  principal transformation of SPNEGO (`cas.authn.spnego.principal-transformation`{: .cas-setting}), which was ignored,
  now applies to authenticated names. The patterns that decide whether SPNEGO is attempted
  (`cas.authn.spnego.ips-to-check-pattern`{: .cas-setting}, `cas.authn.spnego.host-name-pattern-string`{: .cas-setting})
  must match the whole client address or host name, as other address patterns do; the address pattern also takes an
  address or a CIDR range.
- {: .fixed} [SPNEGO](../authentication/SPNEGO-Authentication.html) no longer writes the value of an `Authorization`
  header that is not a SPNEGO token to the logs as a warning, which could record Basic credentials or bearer tokens;
  only the scheme is logged.

### Client IP Addresses
{: .action data-area="operations"}

- {: .action data-area="operations"} **Possible breaking change:** CAS takes the client address from the connection and no
  longer from the `X-Forwarded-For` header by default. Any client could send that header to pick its own address, to get
  around [authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html), to pass
  actuator endpoints restricted to IP addresses, or to change the address that audits record. Behind a single proxy at
  an internal address, the [embedded Apache Tomcat](../installation/Configuring-Servlet-Container-Embedded.html#behind-a-proxy)
  already resolves the client address from that header. Behind other proxies, such as a public one or a content
  delivery network in front of an internal one, CAS sees the proxy as the client until the embedded Tomcat trusts them
  (`server.tomcat.remoteip.internal-proxies`{: .cas-setting}, `server.tomcat.remoteip.trusted-proxies`{: .cas-setting}).
  Tomcat trusts every internal address (private, shared, link-local or loopback) as a proxy by default, so narrow that
  list to the real proxies. The embedded Jetty takes the client address from the forwarded headers of every request,
  so it belongs only behind a proxy that overwrites them. On an external servlet container, let the container resolve
  the client address, or name a header the proxy always overwrites
  (`cas.audit.engine.alternate-client-addr-header-name`{: .cas-setting}).
- {: .action data-area="operations"} **Possible breaking change:** a regular expression that grants or relaxes access by
  IP address must match the entire client address, as it does in the servlet container's own address filters. This
  applies to actuator endpoints restricted to IP addresses, the remote user valve
  (`cas.server.tomcat.remote-user-valve.allowed-ip-address-regex`{: .cas-setting}),
  [trusted authentication](../authentication/Trusted-Authentication.html),
  [multifactor bypass](../mfa/Configuring-Multifactor-Authentication-Bypass.html) by client address or host name, globally
  or per application, addresses allowed to reuse a session cookie pinned to another address, remember-me by client address,
  JSON account locations, [ticket-granting ticket lifetimes](../ticketing/Configuring-Ticket-Expiration-Policy-TGT.html)
  by client address and [application access](../services/Service-Access-Strategy-Http.html) by client address. A
  pattern such as `127.+` used to match any address containing `127`, such as `10.127.0.1`, which could skip
  multifactor authentication or open an actuator endpoint for the wrong network, and a list of addresses taken from a
  forwarded header could match through any of its entries. Patterns that match only part of an address, such as `10\.1`,
  must be completed (`10\.1\..+`) or replaced with a CIDR range (`10.1.0.0/16`), which all of these settings now
  accept. An IP address now matches only that address, a CIDR range only the addresses inside it, and a list of
  addresses matches neither; host names must match entirely as well.

### Audit Logging
{: .fixed data-area="operations"}

- {: .fixed data-area="operations"} The [audit log](../audits/Audits.html) escapes line breaks and other control
  characters in the values it writes as lines of text, so that a value a client supplies, such as a username, can no
  longer forge audit entries of its own. A failed [basic authentication](../authentication/Basic-Authentication.html)
  at the login endpoint shows the login page with its error, rather than the error page of a broken configuration.
- {: .fixed data-area="operations"} The [audit log](../audits/Audits.html) escapes backslashes and the entry separator in
  single-line entries, refuses a separator that contains a backslash, and parses only the `what` of an entry as JSON.

### Actuator Endpoints
{: data-area="operations"}

- {: .changed data-area="operations"} An [actuator endpoint](../monitoring/Monitoring-Statistics.html) that is turned on
  individually, for example with `management.endpoint.env.access`{: .cas-setting}, but has no access rule of its own, now
  follows the default rule which denies access unless it
  is configured otherwise. Such endpoints used to be open to everyone, whatever the default rule said. Nothing changes
  for endpoints with a rule of their own, those that are turned off, and those that are only turned on for all endpoints
  at once, which already followed the default rule.
- {: .changed data-area="operations"} A user whose CAS login is still in progress is only known to the pages of that login,
  such as [FIDO2 WebAuthn](../mfa/FIDO2-WebAuthn-Authentication.html) registration, and never counts as an authenticated
  user of actuator endpoints and other administrative pages. Modules declare the endpoints that such pages call.
- {: .fixed data-area="operations"} The heap dump analysis endpoint refuses a `top` below one, and the JWT ticket signing
  key endpoint answers `403` with a reason for an application that CAS refuses.
- {: .changed} The [cluster topology](../high_availability/Cluster-Topology.html) lists the
  MongoDb servers of the features that store their data in MongoDb, not only the ticket registry, and of every kind of
  deployment: replica set members, standalone servers and the routers of sharded deployments. Each server is listed once
  with the features that use it, and a deployment that cannot be reached is shown as unavailable with the reason. Server-side HTTP sessions and the MongoDb configuration source, which keep their own connections, are not
  included.
- {: .fixed data-area="operations"} The [events](../authentication/Configuring-Authentication-Events.html) actuator endpoint
  runs its reports side by side; a long report or a slow client used to hold up every other one.

### HTTP Client & REST Integrations
{: data-area="operations"}

- {: .fixed data-area="operations"} A failed outgoing HTTP request is logged with its actual error, such as a timeout or a refused
  connection, instead of only a message that the retry attempts were used up. The
  [REST protocol](../protocol/REST-Protocol.html) also logs the actual error when it cannot write its response to a failed
  authentication.
- {: .fixed data-area="authentication"} An email address that a user registers for
  [simple multifactor authentication](../mfa/Simple-Multifactor-Authentication-TokenManagement-REST.html#updating-accounts)
  reaches the REST service that manages the tokens. The HTTP utility of CAS sent any method other than `GET`, `POST`, `PATCH`
  and `DELETE`, such as `PUT`, as a `GET` without its body. If a REST integration is configured with such a method, make sure
  that its service accepts it and still answers with the content that CAS reads, which `HEAD` never does.
- {: .fixed data-area="services"} The REST [proxy policy](../services/Configuring-Service-Proxy-Policy.html) of an application sends
  the headers it is configured with. The documentation no longer says that the endpoint receives the application's definition;
  it never did.
- {: .fixed data-area="authentication"} [REST attribute repositories](../integration/Attribute-Resolution-REST.html) call their
  endpoint with the HTTP method they are configured with; every method other than `GET` used to be sent as a `POST`. They also
  authenticate to endpoints that use `https`, which never received the configured credentials, and no longer take the content of
  an error response for the attributes of the user.
- {: .changed data-area="project"} Custom code that sends requests with the HTTP utility of CAS no longer needs to close the
  responses, which never held a connection. The operation that closes them does nothing and is deprecated for removal.

### JSON Processing
{: data-area="operations"}

- {: .fixed data-area="operations"} Actuator endpoints that import a single record as JSON, such as consent decisions,
  registered services, trusted devices and multifactor registrations, refuse a document larger than an archive record may
  be (1 MiB) with `413 Content Too Large`, instead of reading the whole request body.
- {: .changed data-area="operations"} When CAS reads JSON that names the class of a value, such as tickets in a ticket
  registry or records in JSON and REST repositories, it refuses classes it does not know where the declared type is a
  general one: an object, a number, a collection or map entry. CAS classes, classes that extend or implement them, common
  JDK value and collection types, exceptions and enums outside the JDK are read; other classes, including JDK types such as
  calendars, time zones and URLs, are refused before they are created, and the refusal is logged with what to do. Custom
  classes are allowed with the `@CasSerializable` annotation, or by listing them through a `JacksonObjectMapperCustomizer`
  registered with the service loader; JDK classes are listed one by one. Attribute values read by JDBC attribute
  repositories and stored-procedure authentication are kept as plain values: SQL arrays as multiple values, other
  driver-specific types as their text.

## Other Stuff

- {: .fixed data-area="operations"} CAS no longer logs warnings at startup about java.time converters it registers for
  MongoDb; the conversions MongoDb actually uses for java.time values are unchanged.
- {: .fixed data-area="operations"} Email and text messages insert the values of their placeholders as they are. A value that
  itself looks like a placeholder or an expression is no longer evaluated.
- {: .fixed data-area="operations"} Scheduled jobs, such as the ticket registry cleaner, the reload of the service
  registry, the cleanup of throttled attempts, multifactor authentication devices and tokens, the rotation and revocation
  of OpenID Connect keys, and the SAML2 metadata refresh, can run on a cron expression; defining one used to fail startup,
  since the start delay and repeat interval always applied as well. A cron expression now replaces both.
- {: .fixed data-area="operations"} Several features that keep their data in MongoDb, DynamoDB or Cassandra create their
  collections and tables, and drop them first when configured to, once at startup; they used to do so again on every
  configuration refresh, which could remove every ticket, audit record, registered service, multifactor device or
  SAML2 identity provider key. This covers [auditing](../audits/Audits-MongoDb.html), the
  [DynamoDB](../ticketing/DynamoDb-Ticket-Registry.html) and [Cassandra](../ticketing/Cassandra-Ticket-Registry.html)
  ticket registries, the [DynamoDB service registry](../services/DynamoDb-Service-Management.html), acceptable usage
  policy, consent, events, Google Authenticator, trusted devices, WebAuthn, YubiKey, passwordless authentication, OpenID
  Connect keys and SAML2 metadata. Collections that a tenant builds for its own requests are created when missing but
  never dropped.
- {: .fixed} [Interrupt notifications](../webflow/Webflow-Customization-Interrupt.html) no longer fail a login or a
  request to the interrupts endpoint that runs while another one is asking the same interrupt sources.
- {: .fixed data-area="authentication"} One stored record that lacks a value no longer makes a lookup fail for everyone else:
  a login event without an IP address or browser in
  [risk-based authentication](../authentication/Configuring-RiskBased-Authentication.html), an account without an email
  address in the JSON store of [password management](../password_management/Password-Management-JSON.html), or a broker
  whose name has an underscore in the cluster view of the
  [Pulsar ticket registry](../ticketing/Pulsar-Ticket-Registry.html).
- {: .fixed data-area="services"} The Grouper permissions policy of
  [Heimdall](../authorization/Heimdall-Authorization-Policies.html) grants access only for permissions that Grouper
  allows; a permission that is disallowed for the user counted as well. The policy also sends its role as a role. It went
  to Grouper as another attribute definition, which Grouper refuses unless one has that name. Check that the configured
  role is the full name of a Grouper role before you upgrade.
- {: .fixed data-area="authentication"} The login page shows every external identity provider a user may choose
  ([delegated authentication](../integration/Delegate-Authentication.html)) for an application whose access rules look at
  the address, browser or headers of the request. Some were missing at random when several providers were configured.
- {: .changed data-area="operations"} Calls to other systems that run side by side, such as
  [SCIM provisioning](../integration/SCIM-Provisioning.html) of groups and removing the tickets of a user from a
  [Cassandra ticket registry](../ticketing/Cassandra-Ticket-Registry.html), use a few threads of their own rather than the
  one pool the whole application shares, so that a slow system does not hold up unrelated work.
- {: .fixed data-area="oidc"} A strategy for signing and encrypting
  [JWT access tokens](../authentication/OAuth-Authentication-JWT-AccessTokens.html) or
  [JWT authorization responses](../authentication/OIDC-Authentication-JARM.html) that CAS does not know is now an
  error, at startup or when first needed. CAS used to log a warning and turn off signing and encryption. Check
  `cas.authn.oauth.access-token.crypto.strategy-type`{: .cas-setting} and
  `cas.authn.oidc.response.crypto.strategy-type`{: .cas-setting} before you upgrade.
- {: .fixed data-area="authentication"} Trusted devices kept in a
  [JSON file](../mfa/Multifactor-TrustedDevice-Authentication-Storage-JSON.html) are no longer lost when the file cannot
  be read. At startup, CAS used to keep new devices in memory until the next restart; it now reports the file as an
  error. While running, a damaged file used to empty the list, and the next device saved erased all others; on Linux, the
  reload that follows each device saved could read the file while it was written, with the same result.
- {: .fixed data-area="authentication"} Attribute consent decisions kept in a
  [JSON file](../integration/Attribute-Release-Consent-Storage-JSON.html) are remembered again. Since 8.0.0, CAS could not
  read the decisions it had saved, so users were asked for consent again and the next decision erased all others. A file
  that cannot be read is now reported as an error, and decisions saved at the same time no longer replace each other. CAS
  also keeps decisions in the file when it does not exist yet, and creates it, rather than keeping them in memory.
- {: .fixed data-area="saml"} The [command-line shell](../installation/Configuring-Commandline-Shell.html) generates
  SAML2 identity provider metadata in an empty directory without `--force`. With `--force`, it now generates metadata that
  already exists again, with the same certificates and keys, and keeps the previous file as a backup; it used to leave
  the metadata unchanged and report success.
- {: .fixed data-area="tickets"} When tickets are signed and encrypted, a [service ticket](../ticketing/Configuring-Ticketing-Components.html)
  or OAuth authorization code that cannot be protected is an error. CAS used to log a warning and issue it in plain form;
  ticket-granting and proxy tickets already failed.
- {: .fixed data-area="oidc"} A damaged key file for [UMA](../protocol/OAuth-UMA-Protocol.html) requesting party
  tokens is reported as an error that names the problem, rather than as a missing file and, later, an empty keystore.
- {: .fixed data-area="operations"} The [command-line shell](../installation/Configuring-Commandline-Shell.html) command
  that tests connections to an endpoint refuses a malformed proxy address, rather than connecting without the proxy and
  reporting success.
- {: .fixed data-area="authentication"} A request no longer fails at random when a cached entry expires while it is being
  read: the Duo Security account of a user, a compiled Groovy script (which was skipped), or the used one-time tokens of a
  user. The same applies to a YubiKey account that is removed at that moment.
- {: .fixed data-area="protocols"} The HTML page with which the [REST protocol](../protocol/REST-Protocol-Request-TicketGrantingTicket.html)
  answers a request for a ticket-granting ticket no longer has stray backslashes in its document type.
- {: .fixed data-area="protocols"} When CAS cannot prepare the JSON response of a
  [ticket validation](../protocol/CAS-Protocol.html), the application receives an `INTERNAL_ERROR` failure and the cause is
  logged. It used to receive an empty response, and the log named an unrelated error.
- {: .fixed data-area="saml"} The error page for a [SAML2](../authentication/Configuring-SAML2-Authentication.html) request
  shows its usual message when the failure has an underlying cause, rather than the text of the failure as an unknown
  message key.
- {: .fixed data-area="operations"} Several failures now log their cause: an LDAP server that the
  [command-line shell](../installation/Configuring-Commandline-Shell.html) cannot reach, a service ticket that is refused
  by an authentication or access policy, a SAML2 assertion that cannot be encrypted and a WebAuthn attestation certificate
  that cannot be read.
- {: .fixed data-area="operations"} [Native images](../installation/GraalVM-NativeImage-Installation.html) include the
  serialization hints of tenant policies, and the reflection hints of a few JDK types, that CAS declared but never
  registered.
- {: .changed data-area="project"} Internal cleanup replaces older Java constructs with current language features, with no
  intended change in behavior. Several small request and result types that
  [custom extensions](../configuration/Configuration-Management-Extensions.html) may receive, such as the one given to a
  custom identity provider [discovery](../integration/Delegate-Authentication-DiscoverySelection.html) strategy or returned
  by a logout redirect strategy, are now Java records: such code must call `userId()` rather than `getUserId()`, for
  example, and be compiled again.
- {: .changed data-area="project"} Pull requests to CAS carry an *AI Disclosure* block and ask the contributor to confirm,
  as a person, that they built, tested and read the change. Pull requests that look like unverified agent output are
  labeled for human verification with one explanatory comment. See
  [Can I use AI tools?](../../developer/Contributor-Guidelines.html#can-i-use-ai-tools).
- {: .fixed data-area="operations"} A signing or encryption key, such as the
  [JWT service ticket](../installation/Configure-ServiceTicket-JWT.html) keys or those of a single application, is refused
  at startup or when first needed if it names a file or address that no key can be read from, or if an encryption key
  cannot be decoded; CAS used to carry on without the intended key.
- {: .changed} [SAML2](../authentication/Configuring-SAML2-Authentication.html) objects that CAS stores, logs or publishes,
  such as pending authentication requests and metadata, are written with the XML transformer of the JDK, without searching
  the class path for one each time. An XML transformer that a deployment adds is no longer used for this.
- {: .fixed data-area="authentication"} [X.509 authentication](../authentication/X509-Authentication.html) checks that a
  certificate comes from a trusted issuer before checking its revocation, so certificates of other issuers no longer make
  CAS fetch revocation lists.
- {: .changed data-area="configuration"} [Spring Cloud Kubernetes](../configuration/Configuration-Server-Management-SpringCloud-Kubernetes.html)
  reads `ConfigMap`s and `Secret`s through the Kubernetes client's built-in Java HTTP client rather than Vert.x, and no
  longer carries a second Kubernetes client for service discovery, which CAS did not use.

{% include release-footer.html %}
