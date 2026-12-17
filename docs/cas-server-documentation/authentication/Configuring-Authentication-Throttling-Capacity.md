---
layout: default
title: CAS - Throttling Authentication Attempts - Capacity
category: Authentication
---
{% include variables.html %}

# Throttling Authentication Attempts - Capacity

CAS is able to support request rate-limiting based on the token-bucket algorithm, via the [Bucket4j](https://bucket4j.com/) project. This
means that authentication requests that reach a certain configurable capacity within a time window are refused, or, when
configured to wait, held until capacity returns. This is done to protect the system from overloading, for instance by
allowing CAS `120` authentication requests per minute. Each client IP address has its own bucket, and buckets are kept
in memory on each CAS node.

Each bandwidth refills in one of two ways, defined through CAS properties. The greedy refill, the default, returns the
whole capacity gradually over the bandwidth's duration, so `120` per minute comes back at two per second. The interval
refill returns a fixed number of tokens at the end of each refill period. A request that finds its bucket empty is refused
at once by default with the status `429`, and the `Retry-After` header of the response carries the number of seconds to
wait; waiting for the refill instead can be turned
on through CAS properties, at the cost of holding the request thread for that time.

Capacity throttling applies whether or not [failure throttling](Configuring-Authentication-Throttling-Failure.html) is
defined. Without any bandwidth defined, it is turned off and a warning is logged.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-bucket4j" %}

{% include_cached casproperties.html properties="cas.authn.throttle.bucket4j" %}
