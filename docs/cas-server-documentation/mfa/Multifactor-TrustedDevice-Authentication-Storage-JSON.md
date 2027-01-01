---
layout: default
title: CAS - JSON Device Storage - Multifactor Authentication Trusted Device/Browser
category: Multifactor Authentication
---

{% include variables.html %}

# JSON Device Storage - Multifactor Authentication Trusted Device/Browser

Records may be kept inside a static json resource whose path is defined via CAS settings.
This is also most useful if you have a very small deployment with a small 
user base or if you wish to demo the functionality.

CAS creates the file with the first record. A file that exists but cannot be read or parsed is an error, and CAS does
not fall back to keeping records in memory. If the file is damaged while CAS is running, CAS logs the error and
carries on with the records it has already read.

{% include_cached casproperties.html properties="cas.authn.mfa.trusted.json" %}
