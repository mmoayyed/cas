---
layout: default
title: CAS - Groovy Acceptable Usage Policy
category: Webflow Management
---

{% include variables.html %}

# Groovy Acceptable Usage Policy

Alternatively, CAS can be configured to use a Groovy script to verify status
of policies and store results. 

{% include_cached casproperties.html properties="cas.acceptable-usage-policy.groovy" %}

To prepare CAS to support and integrate with Apache Groovy, please [review this guide](../integration/Apache-Groovy-Scripting.html).

The script should match the following:

```groovy
import org.apereo.cas.authentication.principal.*
import org.apereo.cas.authentication.*
import org.apereo.cas.util.*
import org.apereo.cas.aup.*

def verify(Object[] args) {
    def (request,applicationContext,principal,logger) = args
    ...
    if (policyAccepted()) {
        return AcceptableUsagePolicyStatus.accepted(principal)
    }
    return AcceptableUsagePolicyStatus.denied(principal)
}

def submit(Object[] args) {
    def (request,applicationContext,principal,logger) = args
    ...
    return true
}
     
/*
    A special callback function is implemented
    as an override to return an `AcceptableUsagePolicyTerms` 
    object back to CAS to be re-purposed
    for acceptable usage policy flows.
*/
def fetch(Object[] args) {
    def (request,applicationContext,principal,logger) = args
    ...
    return AcceptableUsagePolicyTerms.builder()
            .defaultText("Hello, World")
            .code(AcceptableUsagePolicyTerms.CODE)
            .build()
}

/*
    Optional: forget that the user accepted the policy, so that
    they are asked again at their next sign-in. Return true
    if an acceptance was recorded and is now forgotten.
*/
def reset(Object[] args) {
    def (request,applicationContext,principal,logger) = args
    ...
    return true
}
```

The parameters passed are as follows:

| Parameter            | Description                                                                 |
|----------------------|-----------------------------------------------------------------------------|
| `request`            | The `AcceptableUsagePolicyRequest`: the user and, during a sign-in, the service, its application, the locale and what the sign-in remembers. |
| `applicationContext` | The object representing the Spring `ApplicationContext`.                    |
| `principal`          | The object representing the authenticated `Principal`.                      |
| `logger`             | The object responsible for issuing log messages such as `logger.info(...)`. |

<div class="alert alert-info">:information_source: <strong>Note</strong><p>Scripts are also called outside a sign-in,
for example when an administrator looks a user up or resets their acceptance, in which case the request carries the
user alone. Scripts written for earlier versions that expect a Spring Webflow request context must be
adjusted.</p></div>
