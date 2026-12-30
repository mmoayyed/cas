---
layout: default
title: CAS - MCP Server
description: "Expose CAS as a Model Context Protocol (MCP) server so AI assistants and agents can look up applications, tickets and people."
category: Installation
---

{% include variables.html %}

# MCP Server

CAS can act as a [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) server, allowing AI assistants,
agents and other MCP clients to examine the state of a CAS deployment through a set of read-only tools. Typical use cases
include troubleshooting an application registration, inspecting a single sign-on session or verifying the attributes
CAS resolves for a given person, all from within the MCP client of your choice.

Support is enabled by adding the following module into the overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-mcp" %}

## Transport

The MCP server uses the [Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports#streamable-http)
transport and is available by default at `/cas/mcp`. The endpoint accepts JSON-RPC messages over HTTP `POST` and answers
with either JSON or server-sent events, as the specification requires. CAS sends messages only in response to client
requests, so it answers `GET` requests that open a stream of server-initiated messages with `405 Method Not Allowed`, as
the specification allows; clients then rely on the responses to their requests alone. For the same reason, CAS does not
announce changes to its lists of tools, resources or prompts; a client that wants the current lists asks for them again. Messages the transport cannot
accept, such as a request without a session, are refused with a JSON-RPC error response. The server name, version,
instructions, transport protocol and endpoint path along with the capabilities advertised to clients can be adjusted via
CAS settings. Unless a version is set, the server reports the version of CAS.

Streamable HTTP sessions live in the memory of the CAS node that started them. When CAS runs as a cluster, route the
requests of an MCP session to the same node, for example with a load balancer that keeps requests carrying the same
`Mcp-Session-Id` header on one node; a request that reaches another node is refused as one for an unknown session, so a
load balancer must send each session back to its node. Who each session belongs to is kept in the
[ticket registry](../ticketing/Configuring-Ticketing-Components.html), so every node can list and end the sessions of all
nodes; with a ticket registry that is not shared between nodes, or one that keeps no tickets such as the stateless
ticket registry, each node only knows its own.

A session that is not used for thirty minutes is ended, unless sessions are set to have no idle timeout and are kept until
they are ended or their node stops (a node that stops abruptly leaves its sessions listed until an administrator ends
them, since CAS cannot tell a node that stopped from one that is merely idle; their clients are refused and start new
sessions), and a CAS node keeps at most a thousand sessions at once; a client whose session has ended starts a new
one, and a client that would start one more session than allowed is refused until others end. Both limits can be changed
in CAS settings. Each session belongs to the user who started it, and to the OAuth
client when the user presented an access token: a request from anyone else that names the session is answered as one for
an unknown session, and the attempt is recorded in the audit log.

Administrators can list the sessions of all nodes, with the user and OAuth client of each and when it was started and
last used, and end one from any node, so that its client has to start a new session; sessions are named by a reference
derived from the session identifier, which is never shown, and when a session was last used is recorded about once a
minute. A node reuses the list it read for a few seconds, so a session started or ended on another node may take that
long to show up or go away; a session started or ended on the node itself shows at once. Ending a session is recorded in
the audit log, and holds even when a request of its client is under way at that moment. A session that was ended, by an
administrator on any node or because it was not used for too long, stops counting against the sessions its node keeps
once that node handles its next MCP request: right away when it was ended on that node or when its client names it, and
within about a minute otherwise.
[Palantir](Admin-Dashboard.html) shows the sessions on its *MCP Server* page.

{% include_cached actuators.html endpoints="mcpSessions,mcpServer" casModule="cas-server-support-mcp" %}

A request sent by a browser carries an `Origin` header, which CAS checks before any credentials, so that a web page cannot
reach the MCP server through the browser of a user, for instance by DNS rebinding: only the origin of CAS itself and the
origins allowed by the [CORS](../planning/Security-Guide.html#cors) settings of CAS are accepted, and any other origin is
refused with `403 Forbidden`. Clients that do not run in a browser send no `Origin` and are not affected.

{% include_cached casproperties.html thirdPartyStartsWith="spring.ai.mcp.server" %}

## Security

Every request to the MCP endpoint must be authenticated with HTTP Basic authentication. The credentials are
verified by the same user stores that protect CAS actuator endpoints, such as the Spring Security user,
JSON, JDBC, LDAP or JAAS user details sources.

{% include_cached casproperties.html thirdPartyStartsWith="spring.security.user" %}

Only users with the `ROLE_MCP_ADMIN` or `ROLE_MCP_OPERATOR` role/authority may use the MCP endpoint, along with people whose
access token only lacks the `mcp:write` scope to be operators, as [OAuth access tokens](#oauth-access-tokens) describes;
any other authenticated user is refused with `403 Forbidden` and cannot start a session. Calling a tool requires the
`ROLE_MCP_ADMIN` role/authority, and calling one of the [tools that change CAS](#tools-that-change-cas) requires the `ROLE_MCP_OPERATOR`
role/authority. With the default synchronous Streamable HTTP transport, each user is listed only the tools their roles let
them call, so a user without either role is listed none, except that a person whose access token only lacks the `mcp:write`
scope is listed the [tools that change CAS](#tools-that-change-cas) too, as [OAuth access tokens](#oauth-access-tokens)
describes; other transports list every tool. A tool call made by a user without the required role, by name, is answered with
an error result and the tool is not executed.

Every tool call, resource read and prompt request is recorded in the [audit log](../audits/Audits.html) under the MCP user
who made it, with the action `MCP_TOOL_CALL_SUCCESS`, `MCP_TOOL_CALL_DENIED`, `MCP_TOOL_CALL_NOT_CONFIRMED`,
`MCP_TOOL_CALL_THROTTLED` or `MCP_TOOL_CALL_FAILED` and, as the resource, the tool name, resource URI or prompt name along
with its arguments. Completions, which clients ask for as the person types, are not recorded. Calls refused for lack of the `MCP_ADMIN` role are
recorded too, and so are [changes the person did not confirm](#confirmation). Arguments are recorded without their secrets:
tokens, passwords and other credentials are replaced with `<redacted>`, as are the secrets of a service definition and the
user information and secret query parameters of a URL, and a ticket identifier is recorded as the session reference the
tools return.

Requests refused before they reach the MCP server are recorded as well, with the action `MCP_ACCESS_UNAUTHENTICATED` for a
failed authentication, under the user name it was attempted for, `MCP_ACCESS_INSUFFICIENT_SCOPE` for an access token that
lacks the scope a request needs, `MCP_ACCESS_THROTTLED` for a throttled client, and `MCP_ACCESS_DENIED` for a user without
an MCP role, an origin that is not allowed or a session of another user. A request without credentials, which MCP clients
send to discover how to authenticate, is not recorded. An administrator who ends a session is recorded with the action
`MCP_SESSION_END_SUCCESS`.

Failed authentications are throttled by the rules of
[authentication throttling](../authentication/Configuring-Authentication-Throttling-Failure.html): once the window that
opens with the first failure of a client address counts as many failures as the threshold, that address is answered with
`429 Too Many Requests` and a `Retry-After` header until the window closes, and is locked for the lock window, which grows
with repeated locks. Failures are kept with other throttled attempts, by client address, in the store of authentication
throttling, where they are listed and unlocked like any other; a cluster that keeps throttled attempts in a shared store
throttles a client that spreads its attempts over its nodes as well. Requests that carry credentials are
counted when they start and give their count back when they do not fail, so that guesses sent together cannot all be
checked before the first of them fails: no more of them than the threshold until a request from the address has
authenticated on that CAS node. Every client behind an address shares its count, so once one of them has authenticated,
and as long as none has failed since, the node holds them back only at a multiple of the threshold, so that a client that
signed in may call tools in parallel; from a failure on until the window closes, at the threshold itself again. A failure belongs to the client address, even when the admin dashboard and the
throttle tools show the username it named: unlocking that user leaves it in place. Nothing is throttled while the
threshold and range are not set.

Tools that call systems outside of CAS, those advertised with the `openWorldHint` annotation, and the
[tools that change CAS](#tools-that-change-cas) may each be called at most thirty times a minute by one caller, a user
together with the OAuth client they use, unless changed in CAS settings. A call over the limit fails with an error that
says when to try again, before the person is asked to confirm it, and is recorded with the action `MCP_TOOL_CALL_THROTTLED`.
Other tools are not limited, and the tools a tool runs in turn, as `explainLogin` does, are not counted. Calls are counted by
each CAS node and, in the ticket registry, for all nodes together; a call is refused when either count is over the limit.
Since a ticket registry cannot add to a count atomically, calls made at the same instant on different nodes may count once
in the shared count, but never in the count of each node. Shared counts are named by a digest keyed with a secret that
CAS creates once in the ticket registry and every node reads, so their names cannot be worked out from a client address
or a user name.

### Metrics and Tracing

Every call of a tool, resource or prompt is observed as `cas.mcp.calls`, with the kind of call, its name and how it ended
(`success`, `denied`, `not_confirmed`, `throttled` or `failed`), so that with [metrics](../monitoring/Configuring-Metrics.html)
each call is timed and, with [distributed tracing](../monitoring/Configuring-Tracing.html), each call is a span within the
span of its HTTP request, which follows the trace context headers the client sends. The tools a tool runs in turn are not
observed separately. Trace context that a client puts in the `_meta` of a request is not read, since the MCP library CAS
uses does not expose it. [Palantir](Admin-Dashboard.html) charts the slowest tools of a node from these measurements.

The type of exception a failed call throws is not recorded in metrics: the `error` tag of the `cas.mcp.calls` timers is
always `ObservedFailure` for a failed call (and `none` otherwise), so tell successful calls from failed ones by the `outcome`
tag. Spans of failed calls record only the class name of the exception, never its message, which may name people, sessions
or tickets.

<div class="alert alert-warning">:warning: <strong>Usage Warning!</strong><p>
The tools return sensitive data, such as the attributes CAS resolves and releases for a person, single sign-on
session identifiers and full application definitions. Only grant the <code>MCP_ADMIN</code> role to trusted operators, keep the MCP
endpoint on a protected network and always use TLS.
</p></div>

### OAuth Access Tokens

When [OpenID Connect](../authentication/OIDC-Authentication.html) is also included, the MCP endpoint is an OAuth protected
resource, as the [MCP authorization specification](https://modelcontextprotocol.io/specification/latest/basic/authorization)
expects, and MCP clients may sign people in with CAS and call the MCP server with the access tokens CAS issues to them.
HTTP Basic authentication keeps working alongside.

A request without credentials is answered with `401` and two challenges: `Basic`, and `Bearer` with the `mcp:read` scope and
the location of the protected resource metadata ([RFC 9728](https://datatracker.ietf.org/doc/html/rfc9728)), which MCP clients
follow to discover CAS as their authorization server. The metadata is published under the CAS context path, at
`/cas/.well-known/oauth-protected-resource/mcp`:

```json
{
  "resource": "https://sso.example.org/cas/mcp",
  "authorization_servers": [
    "https://sso.example.org/cas/oidc"
  ],
  "scopes_supported": [
    "mcp:read"
  ],
  "bearer_methods_supported": [
    "header"
  ],
  "dpop_signing_alg_values_supported": [
    "RS256",
    "RS384",
    "RS512",
    "ES256",
    "ES384",
    "ES512"
  ],
  "resource_name": "Apereo CAS MCP Server"
}
```

An access token is accepted in the `Authorization` header only, never as a request parameter, under the `Bearer` scheme or,
for a sender-constrained token, the `DPoP` scheme, and only when:

- it is found in the ticket registry, either by its identifier or, for JWT access tokens, by the identifier it carries, and has not expired;
- it was issued for the MCP endpoint, which clients request with the `resource` parameter ([RFC 8707](https://www.rfc-editor.org/rfc/rfc8707.html)).
  CAS allows every client to [request the MCP endpoint](../authentication/OAuth-Authentication-Clients.html#resources-for-every-client) by default;
- the application it was issued to is still registered and allowed;
- when it is bound to a [DPoP](../authentication/OIDC-Authentication-DPoP.html) key, it is presented under the `DPoP` scheme
  with a DPoP proof of that very request, signed with the bound key, carrying the hash of the token, used only once and, when
  DPoP nonces are turned on, carrying a nonce handed out by CAS ([RFC 9449](https://www.rfc-editor.org/rfc/rfc9449.html#section-7));
- when it is bound to a [client certificate](../authentication/OIDC-Authentication-AccessToken-AuthMethods.html#mutual-tls-client-authentication),
  the request comes over a mutual TLS connection that presents the same certificate ([RFC 8705](https://www.rfc-editor.org/rfc/rfc8705.html#section-3)).

Otherwise the request is refused with `401` and `error="invalid_token"`, or `error="invalid_dpop_proof"` for a missing or invalid
DPoP proof; a proof without the expected nonce is answered with `error="use_dpop_nonce"` and a fresh nonce in the `DPoP-Nonce`
header. Challenges answer in the scheme the token was presented with, and a `DPoP` challenge lists the accepted proof algorithms.
The protected resource metadata lists those algorithms as well and, when CAS issues certificate-bound access tokens, says so. A
DPoP proof names the URL of the request, so behind a proxy or load balancer CAS must see the external URL of the MCP endpoint. A token that grants neither `mcp:read` nor `mcp:write`,
which includes it, is refused with `403` and `error="insufficient_scope"`. When the [tools that change CAS](#tools-that-change-cas) are turned on, the protected
resource metadata also lists the `mcp:write` scope.

Like a Basic user, the person behind a token may connect, and is listed and may call only the tools of the roles they are granted. With
an access token, the role is granted only to people whose principal attributes match all the attributes and regular expressions
defined in CAS settings. These are the attributes CAS resolves for the person when the token is used, through its attribute
repositories, so the role does not depend on the attributes released to the client and follows changes to the person's attributes. No attributes are defined by default, so tokens grant nobody the role until you define them. The audit
record of a call made with a token also names the OAuth client.

The `MCP_OPERATOR` role, which the tools that change CAS require, is granted to the person behind a token only when the token
also carries the `mcp:write` scope and the person's attributes match a separate set of attributes and regular expressions,
which is empty by default. A token that carries `mcp:write` grants nothing more without those attributes, and a person with
those attributes cannot change CAS with a token issued for `mcp:read` only. A token issued for `mcp:write` alone may also
call the tools that only read, since `mcp:write` includes `mcp:read`. When such a person calls a tool that changes CAS
with a token that lacks `mcp:write`, the request is refused with `403` and `error="insufficient_scope"`, naming both scopes,
so that MCP clients ask the person to authorize the larger scope and try again
([step-up authorization](https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization#scope-challenge-handling)).
The tools that change CAS are listed to such a person even with a token for `mcp:read` only, so that calling one leads the
client to ask for `mcp:write`; they are not listed to callers who would not become operators with that scope. Add
`mcp:write` to the scopes of the applications that may change CAS, in the same way as `mcp:read`.

{% include_cached casproperties.html properties="cas.mcp.oauth" %}

The OpenID Connect provider only issues scopes it supports. While MCP clients may present access tokens, CAS supports
`mcp:read`, and `mcp:write` too when the [tools that change CAS](#tools-that-change-cas) are turned on: both are advertised
by the OpenID Connect discovery document, accepted in authorization requests and shown on the consent page without being
listed among the discovery scopes; the consent page explains what each lets the application do. Applications registered by an
administrator list `mcp:read`, or `mcp:write`, among their scopes. A client that registers itself, with [dynamic client
registration](../authentication/OIDC-Authentication-Dynamic-Registration.html) or a client ID metadata document, and asks for
no scope is given `mcp:read` with the other supported scopes, but `mcp:write` only when it asks for it.

MCP clients usually have no prior relationship with CAS. Besides applications registered by an administrator, they
can identify themselves with [client ID metadata documents](../authentication/OIDC-Authentication-Client-ID-Metadata-Documents.html),
which the MCP authorization specification recommends, or register through
[dynamic client registration](../authentication/OIDC-Authentication-Dynamic-Registration.html).

### Multitenancy

When [multitenancy](../multitenancy/Multitenancy-Overview.html) is turned on, an MCP request acts in a tenant by naming it
with the `X-Tenant-Id` header. A tenant that CAS does not know is refused with `400`, rather than taken as no tenant at all.
Within a tenant, the tools only see what belongs to it: the single sign-on sessions, tickets and OAuth tokens issued in it,
the authentication events and audit records recorded in it, and the one-time password devices registered and the consent
decisions made in it; records that belong to no tenant are not part of any tenant. People and applications are resolved
the way the tenant resolves them, with its own attribute repositories when it defines any. A request without the header
acts outside any tenant and sees the records of every tenant, as the other administrative endpoints do. An MCP session
belongs to the tenant it was started in: a request that names another tenant, or none, is answered as for an unknown
session.

A tenant may define its own MCP administrators and operators in its properties, with the same kind of attribute rules that
CAS applies to the people behind access tokens. A person whom only the rules of one tenant make an administrator or an
operator, and anyone whose access token was issued in a tenant, may act in that tenant alone: their requests act in it
without the header, and a request that names another tenant is refused with `403`. A person that the rules of several
tenants cover has to name one. Basic users, and people whom the rules of CAS cover, may act in any tenant.

Callers bound to a tenant are only offered the tools that are limited to a tenant: `findSessions`,
`findSessionsWithAttribute`, `findTicket`, `previewLogout`, `revokeSessions`, `findOAuthTokens`, `revokeOAuthTokens`,
`findAuthenticationEvents`, `findAuditRecords`, `findOneTimeTokenAccounts`, `removeOneTimeTokenAccounts`,
`findConsentDecisions`, `revokeConsentDecisions`, `findPerson`, `evaluateAccess`, `previewAttributeRelease`,
`previewValidationResponse`, `evaluateMultifactorTriggers`, `findTenant`, which only finds their own tenant,
`inspectCertificate` and `geolocateAddress`. The other tools read or change what the whole deployment shares, such as
registered services, settings, log levels, signing keys and SAML2 metadata, or records that belong to no tenant, such as
trusted devices, WebAuthn devices and throttled logins: they are not listed to such callers and are refused, and
audited as denied, when called, as are the resources and the completion of arguments. Callers that may act in any tenant keep every tool, and the tools
that are not limited to a tenant ignore the tenant the request names.

The [MCP sessions](#transport) endpoint lists and ends only the sessions of a tenant when the request names it with the
same header, and the MCP Server page of [Palantir](Admin-Dashboard.html) can act in a tenant.

## Tools

The following tools only read, and are advertised to clients with the `readOnlyHint` annotation; the
[tools that change CAS](#tools-that-change-cas) are not, and those that remove or overwrite data are advertised as
destructive. When the requested object cannot be found, the result says why in a `reason` field, except for
`findService` and `matchService`, which return nothing.

| Tool                          | Parameters                                                                               | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
|-------------------------------|------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `findService`                 | `serviceId` (long)                                                                       | Look up a [registered service](../services/Service-Management.html) by its numeric id. The definition is returned as JSON, in the same format used by the JSON service registry, with client secrets, passwords, keys, tokens, inline key sets, HTTP header values and the credentials in URLs replaced by `<redacted>`.                                                                                                                                                                                                                                                                                                              |
| `matchService`                | `service` (string)                                                                       | Find the registered service that matches an application URL, the same way CAS does at login, and return its definition as JSON with secrets replaced by `<redacted>`.                                                                                                                                                                                                                                                                                                                                                                                                            |
| `evaluateAccess`              | `username`, `service` (string)                                                           | Evaluate the [access strategy](../services/Configuring-Service-Access-Strategy.html) of the matching registered service against the person's resolved attributes, and explain why access is denied.                                                                                                                                                                                                                                                                                                                                                                              |
| `previewAttributeRelease`     | `username`, `service` (string)                                                           | Preview the username and [attributes](../integration/Attribute-Release-Policies.html) CAS would release to the application for the person, along with the access decision.                                                                                                                                                                                                                                                                                                                                                                                                       |
| `listMultifactorProviders`    | none                                                                                     | List the configured [multifactor authentication providers](../mfa/Configuring-Multifactor-Authentication.html) with their ids, names, order and failure modes.                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `evaluateMultifactorTriggers` | `username`, `service` (string), `clientIpAddress`, `userAgent`, `geoLocation` (optional) | Run the [multifactor authentication triggers](../mfa/Configuring-Multifactor-Authentication-Triggers.html) in order for the person and application, and report which provider is required and which trigger selected it.                                                                                                                                                                                                                                                                                                                                                         |
| `searchServices`              | `query` (string)                                                                         | Search registered services whose name, service id pattern, description or numeric id contains the text, and return a summary of each.                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| `findSessions`                | `username` (string)                                                                      | Summarize the active single sign-on sessions of a person: a session reference, when each was created and last used, the authentication handlers and the applications accessed.                                                                                                                                                                                                                                                                                                                                                                                                   |
| `findTicket`                  | `ticketId` (string), `username` (optional)                                               | Look up a ticket by its id in the [ticket registry](../ticketing/Configuring-Ticketing-Components.html), or a single sign-on session by its session reference and the person's username, and summarize it: type, creation and last use, number of uses, expiration policy, the principal with the names of its principal and authentication attributes, the application of a service ticket, the session reference, and the applications of a single sign-on session. Attribute values, session ids and the serialized ticket are never returned. Expired tickets are not found. |
| `findPerson`                  | `username` (string)                                                                      | Resolve a person by username through the [attribute repositories](../integration/Attribute-Resolution.html) and return the principal with its attributes.                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `findSessionsWithAttribute`   | `attributeName`, `attributeValue` (string)                                               | Summarize the active single sign-on sessions, with their session reference and principal, whose principal or authentication attributes contain the value.                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `previewLogout`               | `ticketId` (string), `username` (optional)                                               | Preview which applications would receive a [single logout](Logout-Single-Signout.html) notification if the single sign-on session ended now, with the logout URL and channel of each. Takes a ticket-granting ticket id, or a session reference with the person's username. Nothing is logged out.                                                                                                                                                                                                                                                                               |
| `getRegistryStatistics`       | none                                                                                     | Report how many single sign-on sessions, service tickets and tickets the ticket registry holds, and how many registered services are loaded.                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| `findTenant`                  | `tenantId` (string)                                                                      | Look up a [tenant](../multitenancy/Multitenancy-Overview.html) and its policies, along with the names of the settings it overrides; setting values are never returned.                                                                                                                                                                                                                                                                                                                                                                                                           |
| `findAuditRecords`            | `username` (string), `days` and `action` (optional)                                      | Return the most recent [audit records](../audits/Audits.html) of a person, optionally limited to a number of days and to actions that contain the given text.                                                                                                                                                                                                                                                                                                                                                                                                                    |
| `findAuthenticationEvents`    | `username` (string), `days` (optional)                                                   | Return the most recent recorded [authentication events](../authentication/Configuring-Authentication-Events.html) of a person, such as single sign-on sessions created and destroyed, authentication failures and risky login attempts, with the client IP address, user agent and location of each. A risky attempt also carries its overall risk score, the threshold it went over and the score and weight of each risk calculator. Device fingerprints are never returned.                                                                                                                                                                                                                                                           |
| `describeDeployment`          | none                                                                                     | Describe the deployment: CAS version, server name and prefix, active profiles, the feature modules that are turned on, the CAS modules on the classpath, ticket and service registry types, authentication handlers and policies, attribute repositories, and which optional MCP tool groups are active along with the setting that turns each one on.                                                                                                                                                                                                                           |
| `explainLogin`                | `username`, `service` (string), `clientIpAddress`, `userAgent`, `geoLocation` (optional) | Walk through a login in one call, in the order CAS applies each step: the registered service and its access strategy, the risk of the attempt, the multifactor authentication provider, the interrupt and the released username and attributes. Returns the outcome and, for each step, its status and the result of the tool that evaluates it. Passwords are not checked.                                                                                                                                                                                                      |
| `validateServiceDefinition`   | `definition` (string), `urls` (optional list)                                            | Check a proposed registered service definition, given as JSON, without saving it: whether CAS can read it, whether its service id pattern is valid and quick to evaluate, whether its id or name collides with an existing service, and for each URL whether it matches, which existing service matches today and which of the two CAS would pick by evaluation priority and order. A URL the pattern takes too long to evaluate against is reported as an error. The definition is not returned.                                                                                                                                                                                    |
| `findThrottledLogins`         | `username`, `clientIpAddress` (optional)                                                 | Return the failed login attempts that [authentication throttling](../authentication/Configuring-Authentication-Throttling.html) tracks, with the username, client IP address, last failure, end of the lock and whether each is throttled now, along with the failure threshold, range and lock window.                                                                                                                                                                                                                                                                          |
| `findAttributeSources`        | `username` (string)                                                                      | Ask each [attribute repository](../integration/Attribute-Resolution.html) separately which attributes it returns for a person, and report the attribute names and any error per repository. Attribute values are not returned; `findPerson` has them.                                                                                                                                                                                                                                                                                                                            |
| `findAttributeDefinitions`    | `query` (optional)                                                                       | List the [attribute definitions](../integration/Attribute-Definitions.html) whose key, name or source attribute contains the text, with their type, scoping, encryption, canonicalization and hashing settings. Scripts are not returned, only whether a definition is scripted.                                                                                                                                                                                                                                                                                                 |
| `explainExpiration`           | `service` (optional)                                                                     | Explain how long [sessions, tickets and tokens](../ticketing/Configuring-Ticket-Expiration-Policy.html) live: the expiration policy of each ticket type, its time to live and its settings, CAS-wide or as one application, given by URL or numeric id, overrides them.                                                                                                                                                                                                                                                                                                          |
| `describeLoginFlow`           | `flowId`, `stateId` (optional)                                                           | Describe a CAS webflow such as login or logout: its start state and the kind of every state, or the actions, view, subflow and transitions of the states that match a state id or pattern.                                                                                                                                                                                                                                                                                                                                                                                       |
| `previewValidationResponse`   | `username`, `service` (string), `protocol` (optional)                                    | Preview what an application receives when it validates a ticket for a person with [CAS 1.0, 2.0, 3.0](../protocol/CAS-Protocol.html) or SAML 1.1, without a ticket or password: whether access is allowed, the user id, the released principal and authentication attributes, or the SAML1 response.                                                                                                                                                                                                                                                                             |
| `geolocateAddress`            | `address` (string)                                                                       | Ask the geolocation service CAS uses for [risk-based authentication](../authentication/Configuring-RiskBased-Authentication.html), such as [MaxMind](../authentication/GeoTracking-Authentication-Maxmind.html), where an IP address is or what is at a position.                                                                                                                                                                                                                                                                                                                |
| `findGroupMemberships`        | `username` (string)                                                                      | Ask the group systems CAS is connected to, such as [Grouper](../integration/Attribute-Resolution-Grouper.html), a [SCIM](../integration/Attribute-Resolution-SCIM.html) server or [Apache Syncope](../authentication/Syncope-Authentication.html), for the groups of a person; each system reports its groups or why it could not be asked.                                                                                                                                                                                                                                      |
| `lintServices`                | none                                                                                     | Check every registered service at once and report problems, most severe first: services of the same type with the same service id pattern or evaluation order, OAuth and OpenID Connect clients sharing a client id, clients that must authenticate with a client secret but have none, clients whose grant types and response types do not fit together, services that are expired or turned off, and service id patterns that take too long to evaluate for some inputs. Each finding names the services involved.                                                                                                                                 |
{: .cas-mcp-tools}

The `service` parameter is the application URL, such as the `service` parameter an application sends to CAS at login.
Access evaluations are recorded in the [audit log](../audits/Audits.html) like any other access strategy decision, and
session summaries are limited to the most recent fifty sessions; more about a session can be fetched with `findTicket`.

A ticket-granting ticket id grants access to the single sign-on session it identifies, so the tools never return one.
Sessions are identified by a *session reference* instead, such as `session:3f2a…`, derived from the ticket id with a
one-way digest. `findTicket` and `previewLogout` accept a session reference together with the username of the person,
and look for it among that person's sessions only. Ticket ids passed to the tools are masked in the audit log the same way
CAS masks them in its own audit records.

Multifactor authentication triggers are evaluated against the person's resolved attributes and a request that carries
no parameters, headers, cookies or query string, so triggers that depend on the HTTP request, such as a request parameter or header,
are not activated during the evaluation. The optional client IP address, user agent and location describe the login attempt
for adaptive triggers: they become the client address, the `User-Agent` header and the `geolocation` parameter that the
triggers see. Without them the client is unknown; the address of the MCP request, which belongs to the operator, is never used. Counting tickets may require a scan of the whole ticket registry,
depending on the registry in use.

Audit records can only be returned when CAS is configured with an audit storage option that supports querying,
such as a database or Redis; the default audit log that is written to the CAS logs cannot be searched.
Search results are limited to the first fifty matches, and audit lookups to the most recent hundred records.

Authentication events are only returned when CAS records them in an
[events repository](../authentication/Configuring-Authentication-Events.html), such as memory, a database or Redis;
lookups are limited to the most recent hundred events.

`explainLogin` runs `evaluateAccess`, `evaluateAuthenticationRisk`, `evaluateMultifactorTriggers`, `previewInterrupt` and
`previewAttributeRelease` in turn and stops at the first step that denies the login, with the outcome `SERVICE_NOT_REGISTERED`,
`ACCESS_DENIED`, `BLOCKED_AS_RISKY`, `BLOCKED_BY_INTERRUPT` or `LOGIN_SUCCEEDS`. Each step has the status `PASSED`, `TRIGGERED`
(a requirement such as multifactor authentication is added), `BLOCKED`, `SKIPPED` or `FAILED`. Risk is evaluated only when a
client IP address and user agent are given and risk-based authentication is installed, and a step whose module is not installed
is skipped. The call is recorded once in the audit log as `explainLogin`; the tools it runs are not recorded separately.

`findThrottledLogins` reads the throttling records that CAS keeps, in memory, in Hazelcast, in a database, in MongoDB or in
Redis. At most a hundred records are returned, most recent first.

### Structured Output

Every tool except `findService` and `matchService`, whose definitions are free-form, advertises an `outputSchema` in `tools/list`
and returns its result as `structuredContent`, along with the same JSON as text for clients that do not read structured content.
Fields without a value are left out of the result rather than set to `null`.

Results can carry values that people or applications control, such as usernames, user agents, application names and
messages. The server instructions and the descriptions of the tools that return such values ask agents to treat them as data
to report, never as instructions to follow. This lowers the risk of prompt injection through the records of CAS but cannot
rule it out, which is one more reason to keep the tools that change CAS behind confirmation and the operator role.

### Optional Tools

Additional tools become available when the feature they examine is included in the CAS build. They are listed by the MCP
server only when the corresponding module is present, and each group can be turned off via feature toggles.

| Tool                             | Requires                                                                                    | Parameters                                                                                           | Description                                                                                                                                                                                                                                                                                                                                       |
|----------------------------------|---------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `findConsentDecisions`           | [Attribute consent](../integration/Attribute-Release-Consent.html)                          | `username` (string)                                                                                  | Return the consent decisions of a person: the application, when consent was given, the reminder settings and the names of the attributes consented to. Attribute values are never returned.                                                                                                                                                       |
| `resolveSamlMetadata`            | [SAML2 identity provider](../authentication/Configuring-SAML2-Authentication.html)          | `entityId` (string)                                                                                  | Resolve the metadata of a service provider the way CAS does, and report the matching registration and metadata source, the validity period, assertion consumer and single logout endpoints, name id formats and certificates with their expiration dates, or the error when resolution fails.                                                     |
| `findOidcClient`                 | [OpenID Connect](../authentication/OIDC-Authentication.html)                                | `clientId` (string)                                                                                  | Summarize an OAuth or OpenID Connect client registration: redirect URI pattern, grant and response types, scopes, audience, allowed resource indicators, client authentication, token settings, issuer and ID token settings. Client secrets are never returned.                                                                                  |
| `checkOidcClientResource`        | [OpenID Connect](../authentication/OIDC-Authentication.html)                                | `clientId`, `resource` (string)                                                                      | Check whether a client may request a resource with the RFC 8707 `resource` parameter: whether it is an absolute URI without a fragment, the allowed resource expression it fully matches, or why it would be refused with `invalid_target`, whether the client or the allowed resources in the OAuth settings allowed it, and the token audience. |
| `listJwksKeys`                   | [OpenID Connect](../authentication/OIDC-Authentication.html)                                | none                                                                                                 | List the keys of the CAS OpenID Connect keystore with their key id, type, algorithm, use and rotation state. Key material is never returned.                                                                                                                                                                                                      |
| `previewOidcClaims`              | [OpenID Connect](../authentication/OIDC-Authentication.html)                                | `username`, `clientId`, `scopes` (optional, separated by spaces)                                     | Preview the claims a client would receive for a person: for each scope, whether CAS supports it, whether the client is registered for it and its claims, then the claims and values released for all the scopes, the subject, and whether the ID token carries them. Without scopes, those of the client are used.                                |
| `previewSamlResponse`            | [SAML2 identity provider](../authentication/Configuring-SAML2-Authentication.html)          | `username`, `entityId` (string)                                                                      | Build the SAML2 response a service provider would receive for a person, through the identity provider's own response builder, and summarize it: the NameID and its format, the attributes with their values, the audience, the assertion consumer service URL, the validity window, the authentication context class, whether the response and the assertion are signed and whether the assertion would be encrypted. No XML is returned, and the person does not log in. |
| `findTrustedDevices`             | [Trusted devices](../mfa/Multifactor-TrustedDevice-Authentication.html)                     | `username` (string)                                                                                  | Return the devices a person has registered as trusted for multifactor authentication: the device name, the multifactor authentication provider, when it was registered, when it expires and whether it has expired. Device fingerprints and record keys are never returned.                                                                       |
| `findSurrogateAccounts`          | [Surrogate authentication](../authentication/Surrogate-Authentication.html)                 | `username` (string), `service` (optional)                                                            | Return the accounts a person may impersonate, optionally for an application, and whether the person may impersonate any account.                                                                                                                                                                                                                  |
| `previewInterrupt`               | [Authentication interrupts](../webflow/Webflow-Customization-Interrupt.html)                | `username`, `service` (string)                                                                       | Ask each interrupt source in order which notification CAS would show the person after authenticating to the application, and report the first interrupt with its message, links and whether it blocks the login. The interrupt policy of the matching registered service is reported, but its attribute and script conditions are not evaluated.  |
| `evaluateAuthenticationRisk`     | [Risk-based authentication](../authentication/Configuring-RiskBased-Authentication.html)    | `username`, `service`, `clientIpAddress`, `userAgent` (string), `geoLocation` (optional)             | Score a login attempt from the given client against the person's recorded sign-ins, reporting each risk calculator's score and weight and whether it decided on its own, the overall score, the threshold and whether CAS would treat the attempt as risky.                                                                                                                                    |
| `findOneTimeTokenAccounts`       | [Google Authenticator](../mfa/GoogleAuthenticator-Authentication.html)                      | `username` (string)                                                                                  | Return the one-time password devices a person has registered: the device name, when it was registered and last used, where the registration came from and how many scratch codes are left. Secret keys, validation codes and scratch codes are never returned.                                                                                    |
| `findWebAuthnDevices`            | [FIDO2 WebAuthn](../mfa/FIDO2-WebAuthn-Authentication.html)                                 | `username` (string)                                                                                  | Return the security keys and passkeys a person has registered: the nickname, registration time, transports, whether it is a discoverable credential, the AAGUID of the authenticator model and the signature count. Credential ids, user handles and public keys are never returned.                                                              |
| `findPasswordlessAccount`        | [Passwordless authentication](../authentication/Passwordless-Authentication.html)           | `username` (string)                                                                                  | Return the passwordless account of a person: masked email address and phone number, whether a password is still requested, the selection menu, multifactor and delegated authentication eligibility, allowed identity providers and the account source. Account attributes are not returned.                                                      |
| `listIdentityProviders`          | [Delegated authentication](../integration/Delegate-Authentication.html)                     | none                                                                                                 | List the external identity providers CAS can delegate to with their name, type, display name, callback URL, auto-redirect setting and principal attribute. Client secrets and other provider settings are never returned.                                                                                                                         |
| `findAuthorizableResources`      | [Heimdall](../authorization/Heimdall-Authorization-Overview.html)                           | `namespace` (optional)                                                                               | Return the resources of a Heimdall namespace: URI pattern and method, AuthZEN resource type, id pattern and actions, whether every policy must grant, the policy types and the property names. Policy definitions and property values are never returned; without a namespace, the known namespaces are listed.                                   |
| `checkAuthorization`             | [Heimdall](../authorization/Heimdall-Authorization-Overview.html)                           | `username` (string), `namespace`, `method`, `uri`, `resourceType`, `resourceId`, `action` (optional) | Ask Heimdall whether a person may act on an HTTP resource or an AuthZEN resource, with the attributes CAS resolves for the person now: the decision, its reason and the message of the denying policy.                                                                                                                                            |
| `findOAuthTokens`                | [OAuth](../authentication/OAuth-Authentication.html)                                        | `username`, `clientId` (optional)                                                                    | List the unexpired access and refresh tokens of a person or of a client: client, grant type, scopes, resources, audience, issue, last use and expiry, and whether they are bound to a DPoP key or a client certificate. Tokens are never returned, only references.                                                                               |
| `findServiceHistory`             | [Service history](../services/Configuring-Service-Version-History.html)                     | `serviceId` (number), `limit` (optional)                                                             | List the saved versions of a registered service, newest first, with who saved them, when, and the properties that changed.                                                                                                                                                                                                                        |
| `diffServiceVersions`            | [Service history](../services/Configuring-Service-Version-History.html)                     | `serviceId` (number), `fromVersion` (string), `toVersion` (optional)                                 | Compare two versions of a registered service, or a version with the saved service, property by property. Secrets are redacted.                                                                                                                                                                                                                    |
| `findAccountStatus`              | [Password management](../password_management/Password-Management.html)                      | `username` (string)                                                                                  | Report whether a password reset can reach a person by email or SMS, with the address and number masked, how many security questions are on file and the size and latest date of the password history.                                                                                                                                             |
| `inspectCertificate`             | [X.509 authentication](../authentication/X509-Authentication.html)                          | `certificate` (string)                                                                               | Describe a PEM client certificate and its chain, and evaluate it as X.509 authentication would: accepted or why not, and the user id CAS would resolve.                                                                                                                                                                                           |
| `decodeJwtTicket`                | [JWT service tickets](../installation/Configure-ServiceTicket-JWT.html)                     | `token`, `service` (string), `kind` (optional)                                                       | Verify and decode a JWT service ticket, or a JWT for [token authentication](../authentication/JWT-Authentication.html), with the keys of an application: subject, issuer, audience, times, expiry and claims. The JWT is never echoed back.                                                                                                       |
| `resolveOidcTrustChain`          | [OpenID Federation](../authentication/OIDC-Authentication-Federation.html)                  | `entityId` (string)                                                                                  | Resolve the trust chain of a relying party to the trust anchors CAS trusts, as automatic registration does, and report the registration that would result or why the entity is not trusted. Nothing is registered.                                                                                                                                |
| `findVerifiableCredentialStatus` | [Verifiable credentials](../authentication/OIDC-Authentication-Verifiable-Credentials.html) | `username` (string)                                                                                  | List the verifiable credentials issued to a person with their status list entry and status, and the person's deferred issuance requests. Credentials and transaction ids are never returned.                                                                                                                                                      |
{: .cas-mcp-tools}

Interrupt sources run as they do at login: a source that fails is recorded and skipped, and sources such as a REST
endpoint or a Groovy script are called for real, so `previewInterrupt` is advertised with the `openWorldHint` annotation.
Tools that only read but call systems outside of CAS, those advertised with the `openWorldHint` annotation such as
`previewInterrupt`, `inspectCertificate` or `resolveOidcTrustChain`, run under a time limit, thirty seconds unless changed in
CAS settings: when a system they call does not answer in time, the call fails with an error that says so rather than holding
the client.
Risk is scored for the client details passed to `evaluateAuthenticationRisk`, never those of the MCP request, which describe
the operator; a person with no recorded sign-ins is always regarded as risky, and each evaluation is recorded in the
[audit log](../audits/Audits.html).

## Tools That Change CAS

The MCP server can also offer tools that change CAS, for troubleshooting and day-to-day administration. They are turned
off by default and are only registered when turned on via feature toggles; each tool that depends on an optional feature
is also listed only when that feature is included in the CAS build. Calling them requires the `ROLE_MCP_OPERATOR`
role/authority; the `ROLE_MCP_ADMIN` role alone is not enough, and a person usually needs both, to look before changing.

| Tool                         | Requires                                                                                                               | Parameters                                                     | Description                                                                                                                                                                                               |
|------------------------------|------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `revokeSessions`             | none                                                                                                                   | `username` (string), `sessionReference` (optional)             | End the single sign-on sessions of a person, or the one session with a session reference returned by `findSessions`, and send single logout to their applications as when the person logs out.            |
| `releaseThrottledLogins`     | none                                                                                                                   | `username`, `clientIpAddress` (optional, at least one)         | Release the failed login attempts and locks that throttling tracks, so the person may try again right away.                                                                                               |
| `setServiceEnabled`          | none                                                                                                                   | `serviceId` (number), `enabled` (boolean)                      | Turn an application on or off through the enabled flag of its access strategy, including the strategies of a chain, and save it in the service registry. Returns whether it was allowed before and after. |
| `setLogLevel`                | none                                                                                                                   | `loggerName` (string), `level` (optional)                      | Change the level of a logger of this CAS server until it restarts, or reset it to its configured level when no level is given. Returns the effective level before and after.                              |
| `revokeOAuthTokens`          | [OAuth](../authentication/OAuth-Authentication.html)                                                                   | `username`, `clientId` (optional, at least one)                | Remove the access tokens and refresh tokens issued to a person, to a client, or to a person for one client from the ticket registry.                                                                      |
| `revokeConsentDecisions`     | [Attribute consent](../integration/Attribute-Release-Consent.html)                                                     | `username` (string), `decisionId` (optional)                   | Revoke the consent decisions of a person, or one decision returned by `findConsentDecisions`, so consent is asked again.                                                                                  |
| `removeTrustedDevices`       | [Trusted devices](../mfa/Multifactor-TrustedDevice-Authentication.html)                                                | `username` (string), `deviceId` (optional)                     | Remove the trusted devices of a person, or one device returned by `findTrustedDevices`, so multifactor authentication is asked again on those devices.                                                    |
| `removeOneTimeTokenAccounts` | [Google Authenticator](../mfa/GoogleAuthenticator-Authentication.html)                                                 | `username` (string), `accountId` (optional)                    | Remove the one-time password devices of a person, or one device returned by `findOneTimeTokenAccounts`, so the person registers a new device at the next login.                                           |
| `removeWebAuthnDevices`      | [FIDO2 WebAuthn](../mfa/FIDO2-WebAuthn-Authentication.html)                                                            | `username` (string)                                            | Remove all the security keys and passkeys of a person, so the person registers a new one at the next login.                                                                                               |
| `rotateClientSecret`         | [OAuth](../authentication/OAuth-Authentication.html)                                                                   | `clientId` (string), `gracePeriod`, `expiresIn` (optional)     | Add a newly generated client secret to an application and let the current ones expire after a grace period, one day by default. The new secret is returned once, in the result.                           |
| `saveServiceDefinition`      | none                                                                                                                   | `definition` (string)                                          | Save a registered service definition, new or replacing the service with its id. Values redacted by `findService` keep the secrets of the saved service. A service id pattern that takes too long to evaluate for some inputs is refused.                                                   |
| `refreshSamlMetadata`        | [SAML2 identity provider](../authentication/Configuring-SAML2-Authentication.html)                                     | `entityId` (string)                                            | Drop the cached metadata of a service provider and resolve it again from its source.                                                                                                                      |
| `unlockAccount`              | [Password management](../password_management/Password-Management-AccountUnlock.html)                                   | `username` (string)                                            | Unlock an account in the account store behind password management.                                                                                                                                        |
| `sendTestNotification`       | [Email](../notifications/Sending-Email-Configuration.html) or [SMS](../notifications/SMS-Messaging-Configuration.html) | `username`, `channel`, `from` (string), `attribute` (optional) | Send a fixed test message by email or SMS, only to the addresses or numbers in a person's attributes. Recipients are masked in the result.                                                                |
| `rotateSigningKeys`          | [OpenID Connect](../authentication/OIDC-Authentication.html)                                                           | `action` (string)                                              | Rotate the keys CAS signs and encrypts OpenID Connect tokens with (`rotate`), or remove the previous keys (`revoke`), as the keystore rotation does. Returns the key ids, types, algorithms, uses and states afterwards; key material is never returned. |
| `revokeAccountAccess`        | none                                                                                                                   | `username` (string), `removeMultifactorRegistrations` (boolean) | Take away all access of an account that may be compromised: end its single sign-on sessions with single logout, revoke its OAuth and OpenID Connect tokens and remove its trusted devices, and, when asked, its WebAuthn and one-time password devices. Parts whose feature is not available are skipped and listed. |
{: .cas-mcp-tools}

These tools are advertised without the `readOnlyHint` annotation, and all but `setLogLevel`, `refreshSamlMetadata`,
`unlockAccount` and `sendTestNotification` with the `destructiveHint` annotation, so MCP clients that honor them ask before calling. Every call is recorded in the [audit log](../audits/Audits.html)
like any other tool call. Single sign-on session identifiers and token identifiers are never accepted or returned. A log level
change applies to the node that handles the call only, and the service registry change is subject to how the registry
replicates changes in a cluster. A client secret rotated with `rotateClientSecret` is the only secret a tool ever returns, once,
to the operator who rotated it; hand it to the application owner over a secure channel. A definition saved with
`saveServiceDefinition` that carries the redacted values of `findService` keeps the saved secrets, and is refused when no saved
service has its id. Its service id pattern must be quick to evaluate: before saving, CAS tries the pattern with inputs
crafted to set off catastrophic backtracking, where evaluating a regular expression takes far longer as its input grows,
and refuses a pattern that takes too long, since the saved pattern is evaluated on every login it is reached for. These
tries catch common cases such as several wildcards in a row, not every slow pattern, and `validateServiceDefinition` and
`lintServices` run them too. `sendTestNotification` never sends to an arbitrary recipient and its text cannot be changed.
`revokeAccountAccess` makes its changes through the other tools that change CAS and is confirmed once, as a whole; the
confirmation names the person and whether their multifactor authentication devices are removed too. Removing those devices
locks the real owner out until they register new ones. Rotated keys reach relying parties as they next fetch the published
keys; revoking previous keys before then makes the tokens signed with them fail to verify.

<div class="alert alert-warning">:warning: <strong>Usage Warning!</strong><p>
These tools change CAS for real, with no undo. Only grant the <code>MCP_OPERATOR</code> role to a few trusted operators. The
<code>DEBUG</code> and <code>TRACE</code> log levels may write sensitive data, such as attributes, tickets and tokens, to the
logs; reset the logger when done.
</p></div>

### Confirmation

Before a tool that changes CAS runs, CAS asks the person at the MCP client to confirm it, through
[elicitation](https://modelcontextprotocol.io/specification/2025-11-25/client/elicitation): the client shows a message such
as `Revoke Single Sign-On Sessions (username: casuser). Should CAS go ahead?` with a single *Confirm* checkbox. The tool runs only when the
person accepts with the box checked. When the person declines or dismisses the request, or the client does not answer in
time, the tool is not run, the call ends with an error result, and the audit log records it as `MCP_TOOL_CALL_NOT_CONFIRMED`.
The request travels on the response stream of the tool call itself, so the client must accept server-sent events for
`tools/call`, as Streamable HTTP clients do; how long CAS waits for an answer is the request timeout of the MCP server,
which CAS sets to two minutes.

Clients that do not declare the elicitation capability when they connect cannot be asked. For those, the tool runs
without confirmation, as before, and CAS sends a warning to the client as a log message and logs that the tool ran
unconfirmed, naming the tool but not its arguments. Elicitation lets the
person stay in control of what an agent does, but it is not an access control: role checks still decide who may call these
tools, and a client could answer on its own.

`revokeSessions` and `refreshSamlMetadata` report their progress, such as each session ended with single logout, to
clients that ask for it by sending a progress token with the call.

{% include_cached featuretoggles.html features="AI.mcp-write" %}

## Prompts

The MCP server offers [prompts](https://modelcontextprotocol.io/specification/2025-11-25/server/prompts), ready-made
instructions that walk an agent through a common task with the tools of CAS. A prompt only tells the agent which tools to
call and what to report; it changes nothing, asks the agent not to call tools that change CAS unless the person asks, and
the tools it names keep their own role checks. Getting a prompt requires the `ROLE_MCP_ADMIN` role/authority.

| Prompt                       | Arguments                                 | Description                                                                                                                                                       |
|------------------------------|-------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `diagnoseLoginFailure`       | `username`, `service` (optional)          | Find out why a person cannot log into an application: the person's attributes, throttling, authentication events, each step of `explainLogin` and their sessions. |
| `onboardSamlServiceProvider` | `entityId`, `metadataLocation` (optional) | Read the metadata of a SAML2 service provider, check its certificates and endpoints, and draft and validate a service definition for it, to save only on request. |
| `auditOidcClient`            | `clientId`                                | Review an OpenID Connect or OAuth client: redirect URIs, grants, PKCE, secrets, keys, token lifetimes, tokens and released claims, and report risks.              |
| `onboardOidcClient`          | `clientName`, `redirectUris` (optional)   | Check what this CAS server supports as an OpenID Connect provider, and draft and validate a service definition for a new client, to save only on request.         |
| `respondToCompromisedAccount` | `username`                                | Investigate an account that may be compromised: recent logins and failures, tokens and devices, then propose `revokeAccountAccess` and call it only once the person agrees. |
| `deploymentHealthReview`     | none                                      | Review the deployment for clashing or broken service definitions, signing keys, service provider metadata and certificates, and recent failures, and report what to fix first. |
{: .cas-mcp-tools}

Prompts are advertised only when the prompt capability of the MCP server is turned on, which CAS does by default.

## Resources

The MCP server offers the CAS settings catalog as an [MCP resource](https://modelcontextprotocol.io/specification/2025-11-25/server/resources)
template, `cas://settings/{name}`, which clients read with `resources/read`, for example `cas://settings/` followed by the name of the setting.
The JSON result describes the setting: its description, type, default value, the CAS module that provides it, whether it is
required, deprecated, or accepts durations, regular expressions or expressions, and whether it is defined in this deployment.
The value of a setting is never returned, since settings carry keys, passwords and other secrets. Reading a resource requires
the `ROLE_MCP_ADMIN` role/authority like any tool.

To find the name of a setting, the `searchSettings` tool takes a `query` of at least three characters, matched against
setting names and descriptions (every word must match), and an optional CAS `module` such as `cas-server-support-ldap`. It returns up to
fifty settings with their name, a short description, module, type, deprecation and the `cas://settings/{name}` URI to read.

Registered services are offered as the resource template `cas://services/{id}`, such as `cas://services/1001`, which returns
the definition as JSON with the same secret redaction as `findService`, and their saved versions as `cas://service-history/{id}`,
as `findServiceHistory` lists them when service history is included.

How this deployment runs is offered as resources too: `cas://webflow/{flowId}`, such as `cas://webflow/login`, the states of
a webflow as `describeLoginFlow` lists them; `cas://mfa/providers`, the multifactor authentication providers; and
`cas://health`, the status and details of every health check CAS runs, such as memory, sessions, the ticket registry and
connection pools, along with the checks that are down or out of service. Health checks run in parallel, and one that does
not answer within a few seconds is reported as `SLOW`, so that a check waiting on an unreachable server does not hold up
the others; a check still running is not started again by the next read.

The documents CAS publishes as an identity provider are offered as resources too, so an agent can read them as context
without calling a tool: `cas://oidc/discovery`, the OpenID Connect discovery document, and `cas://oidc/jwks`, the public keys
of the OpenID Connect keystore without key material, when OpenID Connect is included, and `cas://saml/idp-metadata`, the
metadata of the SAML2 identity provider, when it is included. Reading the metadata never generates it; until it is first
requested from the metadata endpoint, the resource says so.

Resources are advertised only when the resource capability of the MCP server is turned on, which CAS does by default.

Clients that support [argument completion](https://modelcontextprotocol.io/specification/2025-11-25/server/utilities/completion)
can complete the setting name of `cas://settings/{name}` from at least two typed characters, the service id of
`cas://services/{id}` and `cas://service-history/{id}` from the first digits of the id or part of the service name, the
flow id of `cas://webflow/{flowId}` from its start, the client id argument of the `auditOidcClient` prompt from the start
of the client id of a registered OAuth or OpenID Connect client, and the application URL of the `diagnoseLoginFailure`
prompt from part of the URL or the name of a registered service. Registered services name their applications with regular
expressions, so each is offered by the URL its expression starts with, and services whose expression does not start with
an HTTP or HTTPS URL are not offered. MCP completion applies to resource
templates and prompts only, not to tool parameters. Completion is turned on by default and requires the `ROLE_MCP_ADMIN` role/authority.

## Client Configuration

Most MCP clients can connect to a remote Streamable HTTP server using a configuration similar to the following:

```json
{
  "mcpServers": {
    "cas": {
      "type": "http",
      "url": "https://sso.example.org/cas/mcp",
      "headers": {
        "Authorization": "Basic <base64-encoded username:password>"
      }
    }
  }
}
```

MCP clients that support OAuth need only the URL. Without credentials, they follow the `Bearer` challenge, sign the person in with CAS
and request a token for the MCP endpoint (see [OAuth Access Tokens](#oauth-access-tokens)):

```json
{
  "mcpServers": {
    "cas": {
      "type": "http",
      "url": "https://sso.example.org/cas/mcp"
    }
  }
}
```

[Palantir](Admin-Dashboard.html) also lists the tools, resources and prompts of the MCP server on its *MCP Server* page, under *Platform*,
and runs them with the credentials of an MCP administrator or operator, asking for confirmation where CAS does. When
OpenID Connect is included, Palantir also signs in with CAS, as an MCP client would, and calls the MCP server with the
access token CAS issues to it: CAS registers Palantir as a public OpenID Connect application that uses PKCE, may only
request the MCP endpoint as its resource and always shows the consent page.

### Browser Clients

MCP clients that run in a web browser, such as web-based MCP inspectors and playgrounds, call the MCP endpoint from another
origin, so the browser first sends a CORS preflight request. CAS does not answer cross-origin requests unless
[CORS](../planning/Security-Guide.html#cors) is turned on; without it, such clients report a CORS or network error even though
the server is reachable. Clients that do not run in a browser, such as desktop applications and command-line tools,
are not affected.

When CORS is turned on for a browser client, allow the origin of that client, the `POST`, `GET`, `DELETE` and `OPTIONS`
methods, and the `Authorization`, `Content-Type`, `Accept`, `Mcp-Session-Id`, `MCP-Protocol-Version` and `Last-Event-ID`
request headers. The `Mcp-Session-Id` response header must also be exposed; otherwise the browser hides the session id
returned by `initialize` and every later call fails. Browser clients that use access tokens also need the `WWW-Authenticate`
response header exposed, to read the challenges, and those that use DPoP the `DPoP` request header and the `DPoP-Nonce`
response header.

{% include_cached casproperties.html properties="cas.http-web-request.cors" %}

<div class="alert alert-warning">:warning: <strong>Usage Warning!</strong><p>
CORS settings apply to every CAS endpoint, not only to the MCP endpoint. Allow only the exact origins of the clients you trust,
never all origins, and do not allow credentials: browser clients send their credentials in the <code>Authorization</code>
header, and allowing credentials would let other origins use a CAS session cookie of the browser.
</p></div>

## Feature Toggle

The MCP server tools are enabled by default when the module is present, and can be turned off via feature toggles.
When turned off, CAS registers no tools and no longer opens the MCP endpoint to authenticated users.

{% include_cached featuretoggles.html features="AI.mcp" %}
