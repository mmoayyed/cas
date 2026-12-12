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
that carries no username, such as a multifactor token submission, is tracked by its IP address alone.

Failure throttling is defined by a number of failed attempts and a period of time in seconds, both defined through CAS
properties. Define both to throttle failed attempts, or neither to turn this off, in which case
[capacity throttling](Configuring-Authentication-Throttling-Capacity.html) still applies; CAS refuses to start when only
one of them is defined.

A request counts as a failed attempt when its response has the status `401`, which is how CAS endpoints
answer a failed authentication; endpoints that must answer with another status, such as SAML2 ECP with a SOAP fault,
mark the request as a failed attempt explicitly. Other responses, such as malformed requests (`400`),
authorization denials (`403`), missing resources (`404`) or server errors (`500`), are not counted.

A failure rate of more than 1 per 3 seconds is indicative of an automated authentication attempt, which is a
reasonable basis for throttling policy. Regardless of policy care should be 
taken to weigh security against access;
overly restrictive policies may prevent legitimate authentication attempts.

<div class="alert alert-info mt-3">:information_source: <strong>Threshold Rate</strong><p>
The failure threshold rate is the number of failed attempts divided by the period. For instance, three failed attempts
in ten seconds give a rate of <code>0.3</code>, which is one failure every 3.33 seconds. How an attempt is compared with
that rate depends on where failed attempts are kept: the in-memory and Hazelcast stores throttle an attempt when the last
recorded failure is more recent than that interval, while the JDBC, MongoDb and Redis stores throttle it when the two most
recent failures within the period are closer together than that interval.
</p></div>

Once an attempt is throttled, the in-memory and Hazelcast stores can hold it throttled for a fixed window of time,
defined through CAS properties, during which every attempt is refused. A scheduled job, every 30 seconds by default,
removes the failed attempts that no longer throttle anyone. The Hazelcast store also drops an entry that nobody has
touched for that interval, which ends a longer window or failure interval early once attempts pause for that long.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle" %}

## Configuration

{% include_cached casproperties.html properties="cas.authn.throttle" includes=".hazelcast,.core,.schedule,.failure" %}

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
affinity can use either in-memory or _inspektr_ components. It is
instructive to discuss the rationale. Since load balancer session affinity is determined by source IP address, which
is the same criterion by which throttle policy is applied, an attacker from a fixed location should be bound to the
same CAS server node for successive authentication attempts. A distributed attack, on the other hand, where successive
request would be routed indeterminately, would cause haphazard tracking for in-memory CAS components since attempts
would be split across N systems. However, since the source varies, accurate accounting would be pointless since the
throttling components themselves assume a constant source IP for tracking purposes. The login throttling components
are not sufficient for detecting or preventing a distributed password brute force attack.
