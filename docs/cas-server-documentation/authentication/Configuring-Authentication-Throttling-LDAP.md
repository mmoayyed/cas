---
layout: default
title: CAS - LDAP Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# LDAP Throttling Authentication Attempts

Throttled authentication attempts may be handed down to an LDAP server that would update the user record to reflect
the status of the locked account. Once failed attempts for a username are throttled, CAS locates the account in LDAP and
writes the account-locked value into the attribute that represents the account-locked status. This happens once when the
failures turn into a throttle, not on every failed attempt, and also when the failures of the username from every client
address reach their own threshold. By default the attribute is the one the LDAP password policy
uses to record when an account was locked, and CAS writes the time of the lock, so that the directory unlocks the account
once the lockout duration of its password policy has passed. The attribute and the value can be defined through CAS
properties, for instance a boolean attribute and `true`, or the password policy's value for a lock that stays until an
administrator resets it. CAS does not remove the lock itself: the directory, or an administrator, does. If the directory
cannot be reached, the attempt is still throttled and the error is logged.

<div class="alert alert-warning mt-3">:warning: <strong>Usage Warning</strong><p>
Anyone who knows a username can make its failed attempts throttled, and so lock the directory account, which also
blocks the user in every other application that uses the directory. Prefer a lock that the directory lifts on its own
after a short duration to one that waits for an administrator.
</p></div>

Handing attempts to LDAP works with every throttling store.

<div class="alert alert-info">:information_source: <strong>Usage</strong><p>
To locate the user account, the throttled submission must be able to locate the username
from the authentication request first before an LDAP search can find the user entry. This indicates
that CAS throttling must be taught to locate the username from the request using CAS settings, and
it would not be enough to relying on throttling strategies that only deal with client IP addresses, etc.</p></div>

Enable the following module in your overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-ldap" %}

{% include_cached casproperties.html properties="cas.authn.throttle.ldap" %}
