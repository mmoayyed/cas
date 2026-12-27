---
layout: default
title: CAS - Throttling Authentication Attempts - Failure
category: Authentication
---
{% include variables.html %}

# Throttling Authentication Attempts - Failure

CAS provides a facility for limiting failed login attempts to support password guessing and related abuse scenarios.
Failed attempts are tracked by the client IP address together with the submitted username, so that successive failed
logins against a particular user from the same IP address are throttled. The request parameter that carries the username,
and optionally a request header whose value is added to the tracking key, can be defined through CAS properties. A request
that carries no username is tracked by its IP address alone, while multifactor token submissions, the token form of
passwordless authentication and the other steps that follow a sign-in, or follow the user naming their account, are
tracked by that account, as described below. A failure counts under the submitted
username only when the username and password of that username are what failed; any other failure of a request that
sends a username along, such as a credential other than a password whose form never checks that username, counts neither
under that username nor against anyone's account, but on a record of such failures kept for the IP address, which every
attempt from that address is checked against, so that sending a made-up username along gains at most one more
threshold's worth of attempts in a period, rather than a fresh count with every attempt. Usernames that
differ only in case, accents, surrounding or repeated whitespace, invisible characters or Unicode compatibility forms,
which directories and databases often match to the same account, are tracked as one. A username that names more than
the account whose password is checked, such as the syntax of [surrogate authentication](../authentication/Surrogate-Authentication.html)
that names a surrogate along with the primary account, is tracked as that account, whatever else it names, wherever CAS
reads that syntax: at the login page and the REST endpoints. Endpoints that check HTTP Basic credentials themselves are
tracked by the username of those credentials: the login page when its flow starts with them, SAML2 ECP, and the
[Heimdall](../authorization/Heimdall-Authorization-Principal.html) endpoints, where the username of an AuthZEN caller is
its client id, under which a failure counts only when the client id names a registered application. Of the endpoints of
the SAML2 identity provider, only ECP, which checks credentials, is throttled at all; single sign-on, logout and the SOAP
endpoints that service providers call are not.

Failure throttling is defined by a number of failed attempts and a period of time in seconds, both defined through CAS
properties. Define both to throttle failed attempts, or neither to turn this off, in which case
[capacity throttling](Configuring-Authentication-Throttling-Capacity.html) still applies; CAS refuses to start when only
one of them is defined.

A request counts as a failed attempt when its response has the status `401`, which is how CAS endpoints
answer a failed authentication; endpoints that must answer with another status, such as SAML2 ECP with a SOAP fault,
mark the request as a failed attempt explicitly. Other responses, such as malformed requests (`400`),
authorization denials (`403`), missing resources (`404`) or server errors (`500`), are not counted.

Regardless of policy care should be taken to weigh security against access; overly restrictive policies may prevent
legitimate authentication attempts.

<div class="alert alert-info mt-3">:information_source: <strong>Counting Failures</strong><p>
Failed attempts are counted in a window that opens with the first failure and lasts for the period. Once the window
counts as many failures as the threshold, every further attempt is refused until the window closes; a failure made after
it has closed opens a new window, counted from one. For instance, with three failed attempts in ten seconds, the first
three failures are answered as such, however quickly they come, and the attempts after them are refused until ten
seconds have passed since the first. A successful authentication of a user clears the failures counted for that user
and client address, so that earlier mistakes no longer count, unless the user is locked; failures counted for a client
address alone are never cleared, since everyone at that address shares them.
The same rule applies wherever failed attempts are kept. Attempts for a username are counted when they start, before
they can fail, and give their count back when they do not fail, so that attempts sent at the same time cannot all get
through before the first of them fails; such attempts in progress hold back further attempts, but never lock anyone.
An attempt that never completes, as when a request crashes or a CAS node is lost, stops counting after a reservation
timeout, defined through CAS properties, a minute by default, and at most twice as long, however many attempts are made
for the same key in the meantime, so that it cannot hold anyone back for good; an attempt still in progress counts for
at least that long, which should therefore outlast the slowest authentication.
Multifactor token submissions and the other steps that follow a successful sign-in in the login flow are counted for the
user who signed in, as the login flow recorded the sign-in in a form the client cannot alter, whatever username they
send along: for the user and client address, held back at the threshold, and for the user from every address, as failed
sign-ins are. The user is the username they signed in with, as they typed it with their password and tracked the way a
submitted username is, so that the failed passwords and the failed second factors of one account count together even
when the account carries another name, such as `jdoe` for `jdoe@example.org`. Such a step is counted, and held back,
for the account as its password check named it as well, so that usernames a directory matches to one account, such as
a user id and an email address, share one count of second-factor guesses instead of each getting a count of its own;
when the two names are the same, the step counts once. With [surrogate authentication](../authentication/Surrogate-Authentication.html),
that account is the user who signs in, never the user being impersonated, whose own failures a sign-in on their behalf
neither adds to nor clears. A sign-in without a password is counted for its principal. A successful second factor
clears those failures as a successful sign-in does. The token form of
[passwordless authentication](Passwordless-Authentication.html) is counted the same way for the account the user named
before the token was sent, which the login flow keeps on the server, whatever username a token submission sends along,
and so are the answers to the security questions of a [password reset](../password_management/Password-Management-Reset.html),
for the account whose password is being reset: wrong answers count as failed sign-ins of that account, right answers clear
its failures, whether the reset runs at the login page or at the path of its own the password reset flow has.
To tell, throttling reads the flow execution of every request that resumes the login flow before the flow does. An
execution that the browser holds is verified and decoded once per request, for throttling, for the security context of a
login in progress and for the flow, which carries on with what was decoded; an execution kept in the server session is
restored by each of them. A refusal of that execution, such as one pinned to another
client, is logged twice. A burst of token guesses therefore gets no more through than the threshold, and a user whose
second factor or passwordless token keeps failing is held back from every address. Attempts tracked by client address alone, which everyone behind that address shares, are
counted the same way. Other attempts of the login flow that name no username are held back at the threshold, whoever
signed in from the address before.
Attempts at other endpoints that name no username, such as token requests of OAuth clients or Heimdall calls that present
a token, are held back at the threshold until a request from the address has shown a valid client credential or token
on the CAS node, and from then on, as long as no failure of the address alone has been counted since and the window
counts none, only at a multiple of the threshold, so that the clients behind such an address may call at once; a sign-in
from the address earns nothing there. Valid client credentials are the secret of a confidential client, a signed client
assertion or a client certificate presented to the OAuth or OpenID Connect endpoints, and the client secret, access
token, ID token or JWT assertion presented to Heimdall. A CAS node remembers those addresses for an hour after the last
valid credential, and forgets them when it restarts or its configuration is refreshed. A valid client credential or
token clears no failures of anyone, whatever username the request names, and a client id is never counted from every
address. Sign-ins of different users from one address also share a count of that address, held back at the same
multiple of the threshold, while the attempts for each username are held back at the threshold.
</p></div>

Failed attempts for a username are also counted from every client address together, with a threshold and a period of
their own, defined through CAS properties, which by default allow ten failures in fifteen minutes, as a common directory
lockout policy does. The client id of an AuthZEN caller is not counted this way: a client id is no secret, so its
failures count under the client address and the client id alone, as the client authentication of the OAuth endpoints
counts under the client address, and nobody can lock the application out from every address. Once a username reaches that threshold, its attempts are refused from every address until the
period has passed, which stops guessing spread over many addresses at the cost of letting anyone who knows a username
lock it out for that time, fifteen minutes at most by default; a successful
authentication of the user clears this count too. Reaching that threshold locks the username until the period has
passed, once in each period: the lock is counted, shown with the other locks, and handed to whatever acts on locks, such
as the [LDAP account lock](Configuring-Authentication-Throttling-LDAP.html) and the messages to users below. Turning the threshold or the period off counts failures by client
address and username alone.

Once an attempt is throttled, it can be held throttled for a fixed window of time, defined through CAS properties, during
which every attempt is refused. A throttled attempt is answered with the status `429`, and the `Retry-After` header of the
response tells how many seconds to wait: until the lock window has closed and, once failures have reached the threshold,
until the window that counts them has closed. A lock window shorter than the period adds nothing, since the counted
failures keep attempts refused until the window that counts them closes; for the same reason, a lock that closes while
that window is still open is not renewed, and the client waits only until the window closes. A key is locked again, for
longer when locks grow, only once a failure recorded after the lock turns into a throttle. Without a lock window, the
key is still locked once when its failures turn into a throttle, so that the lock is counted and acted on, and the
record is not written again by the attempts refused after it. Locks grow as they repeat: each time the same
client address and username are locked again while their earlier locks are remembered, the lock window is multiplied
by a factor once for every earlier lock, up to a maximum, both defined through CAS properties; by default the lock
window doubles with every repeated lock, up to an hour. Earlier locks are remembered for as long as that maximum after
the last lock or failure, and forgotten when the user signs in or is unlocked. Throttled attempts are recorded in the [audit log](../audits/Audits.html) and logged as
warnings once per client address and username, or per client address when they are refused for
[capacity](Configuring-Authentication-Throttling-Capacity.html), on each CAS node within the failure range or the lock
window, whichever is longer; further attempts in that time are only logged at debug level. The audit summary and the
admin dashboard therefore count throttled clients in each such interval rather than individual attempts. A scheduled
job, every 30 seconds by default, removes the failed attempts that no longer throttle anyone; records kept in memory,
in Hazelcast, MongoDb and Redis also expire on their own once they can no longer throttle anyone, while records kept in
a database are only removed by that job, which must therefore stay on. When throttling starts, CAS logs what it does:
whether failure and capacity throttling are on, their settings, where failed attempts are kept, what they are keyed on and
how often the cleanup runs, and warns when failed attempts would only be removed by a cleanup that is turned off. Unlocking a user or an address through the actuator endpoint below, the
[admin dashboard](../installation/Admin-Dashboard.html) or the [MCP server](../installation/Admin-MCP-Server.html) removes
its failed attempts and locks, wherever they are kept, and is recorded in the audit log with the administrator who did
it: as a release of throttled attempts through the endpoint and the dashboard, and as a call of the release tool through
the MCP server. Failed logins to the [actuator endpoints](../monitoring/Monitoring-Statistics.html) and the
[admin dashboard](../installation/Admin-Dashboard.html), by basic authentication or the administrative login form, are
counted per client address by the same rules, kept and unlocked with the other failed attempts, and answered with
`429` once too many fail. They are counted when they start and held back at the threshold, so that guesses sent together
cannot all be checked before the first of them fails; once a login from the address has succeeded on a CAS node, and as
long as none has failed since, that node holds them back only at a multiple of the threshold, as other attempts tracked
by client address alone are, so that a client that signed in may send many requests at once. A CAS node remembers the
addresses whose logins succeeded there for an hour after the last of them, and an address that failed is held back at
the threshold again until a login from it succeeds. Their records, and
those of the [MCP server](../installation/Admin-MCP-Server.html), belong to the client address, even when they show the
username a failed login named: unlocking that user leaves them in place, and unlocking the address removes them.

Each record tells how many failed attempts were made for its client address and username, and when the first and the last
of them were made, how many times they were throttled, the endpoint and the CAS node of the last attempt, and when the
current lock ends. Records kept in a database, MongoDb, Redis or Hazelcast are indexed by username and by client
address, so that a user or an address is found and unlocked without reading every record; in Hazelcast, the indexes
apply to a map that CAS defines, not to one already defined in the cluster. Listing the records through the actuator
endpoint below returns at most a thousand of them, in no particular order, unless the request asks for another limit,
and the `X-Total-Count` header of the response tells how many records match; the
[admin dashboard](../installation/Admin-Dashboard.html) says how many of them it shows, and lists the records of one user
or one address when asked for them.

Records carry the [tenant](../multitenancy/Multitenancy-Overview.html) a failed attempt was made in, but failed attempts
count toward the same throttle whatever the tenant: a tenant authenticates against the accounts of CAS unless configured
otherwise, and a client can name the tenant of its request, so counting each tenant on its own would allow more guesses
against the same accounts.

With [metrics](../monitoring/Configuring-Metrics.html), each CAS node counts what throttling does:
`cas.authn.throttle.failures`, the failed attempts it records, by `kind` (`user` for a client address and username,
`account` for a username from every address, `address` for an address alone, `unconfirmed` for an address whose
requests named a username that did not fail, `mcp` and `admin` for an address that failed to authenticate at the MCP
endpoint or the administrative endpoints); `cas.authn.throttle.refused`, the requests it refuses, by `cause`
(`failures`, `locked`, `in_progress` or `capacity`); `cas.authn.throttle.locks`, the keys it locks, the count of a username from every address included; and
`cas.authn.throttle.released`, the records released, by `source` (`cleanup` or `admin`); the cleanup counts the
records it removes, so records that a store expires on its own, as the default in-memory store, Hazelcast, Redis and
the expiry of MongoDB records do, are not counted. The gauge
`cas.authn.throttle.records` tells how many records are kept, by `state` (`all` or `locked`). Usernames and client
addresses are never part of a metric. The `authenticationThrottling` [health indicator](../monitoring/actuators/Actuator-Endpoint-Health.html)
reports the kind of store, how many records it keeps and how many are locked, and whether failure and capacity
throttling are on; it is down when the store cannot be read, since every throttled login then fails. Records are counted
at most every 15 seconds, and a store that cannot be read is not read again for as long; counting locked records reads
every record of a store kept in memory or in Redis, while the other stores count them with a query.

CAS can tell users by [email](../notifications/Sending-Email-Configuration.html) or [SMS](../notifications/SMS-Messaging-Configuration.html)
that failed attempts for their username turned into a throttle, from a client address or from every address together,
so that they learn of someone guessing their password, or of their own mistakes, before they are surprised by it. The
email address and phone number are read
from the user's attributes, as the attribute repository finds them for the username, and the message may refer to
`${username}`, `${clientIpAddress}`, `${failures}`, `${endpoint}`, `${lastFailure}` and `${lockedUntil}`; a client
address that is not an IP address, as a request header may carry, is told as `unknown`, as is the client address of
the count from every address, which names none, and the values are escaped in
an HTML email. Give the message in a file or template rather than inline in CAS properties, where these references
would be resolved against the CAS properties and the environment, such as an environment variable named `USERNAME`,
before the message is sent. A user is told at most once on each CAS node for as long as earlier locks are remembered,
or for the lock window or the failure range when locks do not grow, however many of their keys lock, so that locking a
user from many addresses does not flood them; each CAS node tells on its own, and every user whose password is guessed
until a throttle is told, so plan for the cost of SMS accordingly. Messages are sent in the background, and a throttled
request never waits for them. Nothing is sent until email or SMS settings for it are defined through CAS properties;
attempts counted for a client address alone, or that name no confirmed username, are not told, while failed
multifactor tokens count for the user who signed in, and failed passwordless tokens for the account they were sent to,
and are told like failed passwords.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle" %}

## Configuration

{% include_cached casproperties.html properties="cas.authn.throttle" includes=".hazelcast,.core,.schedule,.failure,.mail,.sms" %}

## Actuator Endpoints

The following endpoints are provided by CAS:

{% include_cached actuators.html endpoints="throttles" %}

## Throttling Strategies
      
The following throttling strategies are offered by CAS.

| Storage          | Description                                         
|--------------------------------------------------------------------------------------------------------------------------
| In-memory        | Keeps failed attempts in memory on each CAS node, tracked by IP address and username.
| JDBC             | [See this guide](Configuring-Authentication-Throttling-JDBC.html).
| MongoDb          | [See this guide](Configuring-Authentication-Throttling-MongoDb.html).
| Redis            | [See this guide](Configuring-Authentication-Throttling-Redis.html).
| Hazelcast        | [See this guide](Configuring-Authentication-Throttling-Hazelcast.html).

## High Availability

All of the throttling components are suitable for a CAS deployment that satisfies the
[recommended HA architecture](../high_availability/High-Availability-Guide.html). In particular 
deployments with multiple CAS nodes behind a load balancer configured with session 
affinity can use either in-memory or shared throttling stores. It is
instructive to discuss the rationale. Since load balancer session affinity is determined by source IP address, which
is the same criterion by which throttle policy is applied, an attacker from a fixed location should be bound to the
same CAS server node for successive authentication attempts. A distributed attack, on the other hand, where successive
request would be routed indeterminately, would cause haphazard tracking for in-memory CAS components since attempts
would be split across N systems. However, since the source varies, accurate accounting would be pointless since the
throttling components themselves assume a constant source IP for tracking purposes. The login throttling components
are not sufficient for detecting or preventing a distributed password brute force attack.
