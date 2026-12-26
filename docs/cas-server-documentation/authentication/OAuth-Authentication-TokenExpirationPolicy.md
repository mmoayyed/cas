---
layout: default
title: CAS - Token Expiration Policy - OAuth Authentication
category: Authentication
---
{% include variables.html %}

# Token Expiration Policy - OAuth Authentication

The expiration policy for OAuth tokens is controlled by CAS settings and properties. Note that
while access and refresh tokens may have their own lifetime and expiration policy, they are 
typically upper-bound to the length of the CAS single sign-on session.
  
## OAuth Codes

{% include_cached casproperties.html properties="cas.authn.oauth.code" %}

## OAuth Access Tokens

{% include_cached casproperties.html properties="cas.authn.oauth.access-token" %}

## OAuth Device Tokens

{% include_cached casproperties.html properties="cas.authn.oauth.device-token" %}

## OAuth Refresh Tokens

{% include_cached casproperties.html properties="cas.authn.oauth.refresh-token" %}

## OAuth Device User Codes

{% include_cached casproperties.html properties="cas.authn.oauth.device-user-code" %}

## Per Service

The expiration policy of certain OAuth tokens can be conditionally decided on a per-application basis. The candidate service
whose token expiration policy is to deviate from the default configuration must be designed as the following snippets demonstrate.

{% tabs oauthexppolicy %}

{% tab oauthexppolicy OAuth Code %}

The expiration policy of codes can be defined on a per application basis:

```json
{
  "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId": "^(https|imaps)://<redirect-uri>.*",
  "name": "OAuthService",
  "id": 100,
  "codeExpirationPolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthCodeExpirationPolicy",
    "numberOfUses": 1,
    "timeToLive": "PT10S"
  }
}
```

{% endtab %}

{% tab oauthexppolicy OAuth Access Tokens %}

The expiration policy of access tokens can be defined on a per application basis:

```json
{
  "@class" : "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId" : "^(https|imaps)://<redirect-uri>.*",
  "name" : "OAuthService",
  "id" : 100,
  "accessTokenExpirationPolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy",
    "maxTimeToLive": "PT1000S",
    "timeToKill": "PT100S",
    "maxActiveTokens": 0
  }
}
```

`maxActiveTokens`, when greater than zero, caps the access tokens issued to the application. It is a quota of the
application as a whole, shared by all its users, not a limit per user: its access tokens that have
not expired are counted, whichever user, single sign-on session and redirect URI they were issued for, including those
issued without a single sign-on session, such as by the client credentials, refresh token or token exchange grants, and
a request for one more is refused. An ID token issued without
an access token, for the `id_token` response type or by a [token exchange](OAuth-ProtocolFlow-TokenExchange.html) that
asks for an ID token, is built from an access token that is never issued or stored, which is neither counted nor refused.
The registration access token that [dynamic client registration](OIDC-Authentication-Dynamic-Registration.html) issues
to the application it registers is neither counted nor refused.
The ticket registry is asked for the access tokens to count, so a stateless ticket registry, which keeps none, applies no limit.
Counting reads and decodes the unexpired access tokens the ticket registry holds until the limit is reached, which for most
requests means all of them, so with a limit every token issued costs a scan of the access tokens in the ticket registry.

{% endtab %}

{% tab oauthexppolicy OAuth Device Tokens %}

The expiration policy of device tokens can be defined on a per application basis:

```json
{
  "@class" : "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId" : "^(https|imaps)://<redirect-uri>.*",
  "name" : "OAuthService",
  "id" : 100,
  "deviceTokenExpirationPolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthDeviceTokenExpirationPolicy",
    "timeToKill": "PT100S"
  }
}
```

{% endtab %}

{% tab oauthexppolicy OAuth Refresh Tokens %}

The expiration policy of refresh tokens can be defined on a per application basis:

```json
{
  "@class" : "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId" : "^(https|imaps)://<redirect-uri>.*",
  "name" : "OAuthService",
  "id" : 100,
  "refreshTokenExpirationPolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthRefreshTokenExpirationPolicy",
    "timeToKill": "PT100S",
    "maxActiveTokens": 0
  }
}
```

`maxActiveTokens`, when greater than zero, caps the refresh tokens issued to the application in the same way: its refresh
tokens that have not expired are counted, whichever user, single sign-on session and redirect URI they were issued for,
and every refresh token issued costs a scan of the refresh tokens in the ticket registry.

{% endtab %}

{% endtabs %}
