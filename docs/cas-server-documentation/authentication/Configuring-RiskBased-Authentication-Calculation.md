---
layout: default
title: CAS - Risk Calculation
category: Authentication
---
{% include variables.html %}

# Risk Calculation

One or more risk calculators may be enabled to allow an analysis of authentication requests.

A high-level explanation of the risk calculation strategy follows:

- If there is no recorded event at all present for the principal, consider the request suspicious.
- If the number of recorded events for the principal based on the active criteria matches the total number of events, consider the
request safe.

## Weights

The overall risk score of an authentication request is the weighted average of the scores of the enabled calculators,
each of which counts equally by default. The weight of each calculator can be defined and tuned through CAS properties,
so that some criteria count more than others; for example, an unknown IP address may count three times as much as an
unknown browser. A calculator with a weight of zero is still evaluated and reported when the risk is explained, but it
does not count towards the overall score, nor can it decide the outcome on its own.

## Explaining Risk

The score of each calculator, its weight and whether it decided the outcome on its own are kept with the overall score.
When an authentication request is found risky, they are recorded with the risky authentication event, together with the
overall score and the threshold it went over, and with the audit record of the evaluation, so that the decision can be
explained later. The [Palantir admin console](../installation/Admin-Dashboard-Palantir.html) shows them for a user on its
Users page, and the [MCP server](../installation/Admin-MCP-Server.html) reports them when evaluating the risk of an
attempt and when listing the authentication events of a user.

## Calculators

{% tabs adaptiveriskcalc %}

{% tab adaptiveriskcalc <i class="fa fa-computer px-1"></i> IP Address %}

This calculator looks into past authentication events that match the client ip address. It is applicable if you wish
to consider authentication requests from unknown ip addresses suspicious for the user. The story here is:

> Find all past authentication events that match the current client ip address and calculate an averaged score.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.ip" %}

{% endtab %}

{% tab adaptiveriskcalc <i class="fa-brands fa-chrome px-1"></i>Browser User Agent %}

This calculator looks into past authentication events that match the client's `user-agent` string. It is applicable if you wish
to consider authentication requests from unknown browsers suspicious for the user. The story here is:

> Find all past authentication events that match the current client browser and calculate an averaged score.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.agent" %}

{% endtab %}

{% tab adaptiveriskcalc <i class="fa fa-globe px-1"></i>Geolocation %}

This calculator looks into past authentication events that contain geolocation data, and compares those with the current geolocation.
If current geolocation data is unavailable, it will attempt to geocode the location based on the current client ip address. This feature
mostly depends on whether or not geodata is made available to CAS via the client browser and
requires [geotracking of authentication requests](GeoTracking-Authentication-Requests.html).

The story here is:

> Find all past authentication events that match the current client location and calculate an average score.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.geo-location" %}

{% endtab %}

{% tab adaptiveriskcalc <i class="fa fa-plane px-1"></i>Impossible Travel %}

This calculator compares the location of the authentication request with the location of the most recent earlier
authentication event of the user that has one, and considers the request risky when getting from one to the other in
the time between them would take traveling faster than a maximum speed, such as a login from New York followed an hour
later by a login from London. Locations come from the client browser, or else from the client IP address when a
[geolocation service](GeoTracking-Authentication-Requests.html) is available, as for the geolocation calculator, and
moves shorter than a minimum distance are ignored, since locations derived from IP addresses can be off by tens or
hundreds of kilometers. A request whose location is unknown, or a user with no earlier located authentication event,
cannot be judged by this calculator and is left to the others.

Unlike the other calculators, impossible travel is decisive by default: a request that needs impossible travel is
considered risky regardless of the scores of the other calculators, rather than averaged with them. The maximum speed,
the minimum distance and whether the calculator is decisive can be defined and tuned through CAS properties.
The story here is:

> Find the most recent earlier authentication event with a location, and consider the request risky if the user would have to travel too fast to make it.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.impossible-travel" %}

{% endtab %}

{% tab adaptiveriskcalc <i class="fa fa-clock px-1"></i>Date/Time %}

This calculator looks into past authentication events that fit within the defined time-window. It is applicable if you wish
to consider authentication requests outside that window suspicious for the user. The story here is:

> Find all past authentication events that are established X hours before/after now and calculate an averaged score.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.date-time" %}

{% endtab %}

{% tab adaptiveriskcalc Device Fingerprint %}

This calculator looks into past authentication events that match the device fingerprint. The device (browser) fingerprint 
is calculated via client-side JavaScript and collected during authentication events.

{% include_cached casproperties.html properties="cas.authn.adaptive.risk.device-fingerprint" %}

{% endtab %}

{% endtabs %}
