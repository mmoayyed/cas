---
layout: default
title: CAS - OAuth Protocol Flow - Token Exchange
category: Authentication
---

{% include variables.html %}

# OAuth Protocol Flow - Token Exchange

The token exchange protocol is an extension to OAuth 2.0 that allows one OAuth 2.0 token to be
exchanged for another type of token. This exchange typically occurs between different entities in a
system, such as a client exchanging an access token for another access token with different scopes, etc.

| Endpoint                | Parameters                                                                                              | Response                          |
|-------------------------|---------------------------------------------------------------------------------------------------------|-----------------------------------|
| `/oauth2.0/accessToken` | `grant_type=...&resource=https://...&subject_token=...&subject_token_type=...&requested_token_type=...` | New exchanged token and its type. |

## Application Configuration

The requested grant type must be `urn:ietf:params:oauth:grant-type:token-exchange`. This grant type must also be
specified for
the relevant registered service definition.

{% tabs tokenexchangesvc %}

{% tab tokenexchangesvc <i class="fa fa-masks-theater px-1"></i> Impersonation %}

```json
{
  "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId": "^(https|imaps)://<redirect-uri>.*",
  "name": "OAuthService",
  "id": 100,
  "supportedGrantTypes": [
    "java.util.HashSet",
    [
      "urn:ietf:params:oauth:grant-type:token-exchange"
    ]
  ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "allowedResources": [
      "java.util.HashSet",
      [
        "..."
      ]
    ],
    "allowedAudience": [
      "java.util.HashSet",
      [
        "..."
      ]
    ],
    "allowedSubjectClientIds": [
      "java.util.HashSet",
      [
        "..."
      ]
    ],
    "allowedActorClientIds": [
      "java.util.HashSet",
      [
        "..."
      ]
    ],
    "maxTimeToLive": "PT5M",
    "allowedTokenTypes": [
      "java.util.HashSet",
      [
        "urn:ietf:params:oauth:token-type:access_token",
        "urn:ietf:params:oauth:token-type:jwt"
      ]
    ]
  }
}
```

Furthermore, as it's shown the above example, one may define a dedicated token exchange policy that would control
the allowed resources, audience and token types for the token exchange operation. All fields defined for the
token exchange policy can accept regular expression patterns, which must match the whole value: the allowed audience,
token types and actor token types, and the values of the required actor token attributes, ignoring case; the resources
and
client ids, case-sensitively. Every requested audience must match one of the allowed audiences.

The `allowedResources` of the policy follow the same rule as the `allowedResources` of the
[service definition](OAuth-Authentication-Clients.html#resource-indicators): every requested `resource` must match one
of the patterns in full, case-sensitively, and a token exchange that names no `resource` is refused when the policy
defines any. When the service definition itself defines `allowedResources`, the requested resources must match those as
well, or the request is refused with `invalid_target`.

An application always exchanges the tokens issued to it. Tokens issued to other applications are exchanged only when
the `allowedSubjectClientIds` of its token exchange policy list the client ids of those applications, matched in full
and case-sensitively; otherwise the request is refused with `invalid_request`. Without such a list, a token issued to
one application can never be turned into a token of another. The exchanged token belongs to the requesting application,
as tokens of other grants do, and not to the application the subject token was issued to.

The same holds for the actor token: an application always acts with the tokens issued to it, and presents an actor
token issued to another application only when the `allowedActorClientIds` of its token exchange policy list that
application; otherwise the request is refused with `invalid_request`. The actor token is validated as the subject token
is, and an actor token that is bound to a DPoP key or a client certificate needs the same proof.

When the token exchange policy defines no `allowedAudience`, a requested `audience` must be the client id of a
registered application; OpenID Connect also accepts its own issuer, as native SSO requests send it. Any other audience
is refused with `invalid_target`.

A request may name several target services with repeated `resource` and `audience` parameters, as
[RFC 8693](https://www.rfc-editor.org/rfc/rfc8693#section-2.1) allows. Each of them is checked as described above, a
`resource` must be an absolute URI without a fragment, and the exchanged token is issued for all of them: its audience
lists every requested audience and resource.

{% endtab %}

{% tab tokenexchangesvc Delegation %}

The following configuration is applicable to delegation token exchange flows where the client would provide
both a `subject_token` and an `actor_token`.

```json
{
  "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId": "^(https|imaps)://<redirect-uri>.*",
  "name": "OAuthService",
  "id": 100,
  "supportedGrantTypes": [
    "java.util.HashSet",
    [
      "urn:ietf:params:oauth:grant-type:token-exchange"
    ]
  ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "requireActorToken": true,
    "allowedActorTokenTypes": [
      "java.util.HashSet",
      [
        "urn:ietf:params:oauth:token-type:access_token",
        "urn:ietf:params:oauth:token-type:jwt"
      ]
    ],
    "requiredActorTokenAttributes": {
      "@class": "java.util.HashMap",
      "memberOf": [
        "java.util.HashSet",
        [
          ".*can-act-as.*"
        ]
      ]
    }
  }
}
```

The subject (`sub` claim) of the subject_token is used to make the request. The actor (`act` claim) of the produced
token in the end
is the same as the subject of the `actor_token` used to make the request. This for example indicates delegation and
identifies an `admin`
as the current actor to whom authority has been delegated to act on behalf of a `user`. An actor that the token exchange
policy does not accept refuses the request; the token is never issued without it. The `requiredActorTokenAttributes` are
matched against the attributes of the actor token's user and authentication, leaving out the claims the actor token was
requested with through the OpenID Connect `claims` parameter: the application chooses those, so they never stand for
attributes of the actor.

An application whose token exchanges must always be delegation sets `requireActorToken` in its token exchange policy: a
request without an `actor_token` would impersonate the subject, and is refused with `invalid_request`. The device secret
of [native SSO](OIDC-Authentication-NativeSSO-MobileApps.html) proves the subject token rather than naming an actor, so
it does not satisfy this; applications that use native SSO leave `requireActorToken` off.

```json
{
  "aud": "...",
  "iss": "...",
  "exp": 1234,
  "scope": "...",
  "sub": "user",
  "act": {
    "sub": "admin",
    "client_id": "admin-console"
  }
}
```

The `act` claim names the actor by the subject of the actor token and by `client_id`, the client the actor token was
issued to, which tells apart actors that act through different applications.

When the subject token was itself issued for an actor, that actor is kept: exchanging the token without an `actor_token`
keeps its `act` claim, and a new actor becomes the current actor with the earlier one nested under it as the prior
actor, as RFC 8693 describes. A delegated token therefore never turns into a plain token for its subject.

```json
{
  "sub": "user",
  "act": {
    "sub": "admin",
    "client_id": "admin-console",
    "act": {
      "sub": "service",
      "client_id": "backend"
    }
  }
}
```

By default, an actor that the token exchange policy accepts may act for any user whose tokens the application exchanges.
To decide per user, the token exchange policy names an attribute of the user in `allowedActorsAttribute`: the values of
that attribute list who may act for that user, and an actor token is accepted only when its subject equals one of them,
in full and case-sensitively. The subject is the one the actor token carries, the `sub` of the issued `act` claim: for an
ID token issued to an application that uses pairwise subject identifiers, that is the pairwise value. A user without the attribute has no one acting for them, and the request is refused with
`invalid_request`. The attribute is a principal attribute of the user, read from the subject token as it was issued;
authentication attributes are not consulted, since some of them come from the request.

```json
{
  "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId": "^(https|imaps)://<redirect-uri>.*",
  "name": "OAuthService",
  "id": 100,
  "supportedGrantTypes": [ "java.util.HashSet", [ "urn:ietf:params:oauth:grant-type:token-exchange" ] ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "allowedActorsAttribute": "delegates"
  }
}
```

Delegation semantics are typically expressed in a token by including information about both the primary subject of
the token as well as the actor to whom that subject has delegated some of its rights. Typically, in the request,
the `subject_token` represents the identity of the party on behalf of whom the token is being requested while the
`actor_token` represents the identity of the party to whom the access rights of the issued token are being delegated.

{% endtab %}

{% endtabs %}

## Supported Exchanges

The following combinations of token types are supported for impersonation operations:

| Subject Token Type                               | Issued Token Type                                | Description                                                                                            |
|--------------------------------------------------|--------------------------------------------------|--------------------------------------------------------------------------------------------------------|
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:access_token`  | Exchange an access token for another.                                                                  |
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:jwt`           | Exchange an access token for another as JWT.                                                           |
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:id_token`      | Exchange an access token for an [OpenID Connect ID token](../authentication/OIDC-Authentication.html). |
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:refresh_token` | Exchange an access token for a refresh token.                                                          |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:access_token`  | Exchange an access token issued as JWT for another.                                                    |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:jwt`           | Exchange an access token issued as JWT for another as JWT.                                             |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:refresh_token` | Exchange an access token issued as JWT for a refresh token.                                            |
| `urn:ietf:params:oauth:token-type:refresh_token` | `urn:ietf:params:oauth:token-type:access_token`  | Exchange a refresh token of the application for an access token.                                       |
| `urn:ietf:params:oauth:token-type:refresh_token` | `urn:ietf:params:oauth:token-type:jwt`           | Exchange a refresh token of the application for an access token as JWT.                                |

An ID token is issued only to OpenID Connect applications, with the `openid` scope, and is the issued token itself, as
[RFC 8693](https://www.rfc-editor.org/rfc/rfc8693#section-2.2.1) describes: the response carries it in `access_token`,
with the token type `N_A`, since it is not an access token, and its own lifetime in `expires_in`. No access token is
issued along with it. Like any exchanged token, the ID token expires no later than the subject token.

A refresh token is issued when the request asks for `urn:ietf:params:oauth:token-type:refresh_token`, and only to
applications that are given refresh tokens and may use the `refresh_token` grant; others are refused with
`invalid_request`. As [RFC 8693](https://www.rfc-editor.org/rfc/rfc8693#section-2.2.1) notes, a token exchange typically
issues no refresh token, so applications ask for one only when they need to keep acting on the subject's behalf without
asking again. The refresh token is the issued token itself: the response carries it in `access_token`, with the token
type `N_A` and its own lifetime in `expires_in`, and no access token is issued along with it; the application obtains
access tokens from it with the refresh token grant. It is built as an exchanged access token is, with the same subject,
actor, scopes and record of how the user signed in, and it keeps the requested audience and resources. It expires no
later than the subject token, and within the `maxTimeToLive` of the token exchange policy. The refresh token grant keeps
those limits: the access tokens refreshed from it, and the refresh token that replaces it when refresh tokens are
renewed, keep its audience and actor and expire no later than it does. A refresh request may name `resource` values only
among the targets of the exchange, which narrows the audience of that access token to them; any other is refused with
`invalid_target`, and the refresh token stays valid. A stateless ticket registry cannot keep what such a refresh token
carries, so a token exchange there does not issue refresh tokens.

An application may also exchange its own refresh tokens, when its token exchange policy sets
`allowRefreshTokenSubject`. A refresh token is presented to CAS only, by the application it was issued to, so refresh
tokens of other applications are refused with `invalid_request` even when the policy lists those applications among its
`allowedSubjectClientIds`. Exchanging a refresh token does not renew it, so a stolen refresh token exchanged this way
escapes the detection of reused refresh tokens that renewing them provides; leave this off unless the application needs
it, and prefer exchanging the access token it refreshes instead. Public applications may never exchange their refresh
tokens, whatever the policy says: their refresh tokens rotate on every refresh, and such requests are refused with
`invalid_request`.

```json
{
  "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredService",
  "clientId": "clientid",
  "clientSecret": "clientSecret",
  "serviceId": "^(https|imaps)://<redirect-uri>.*",
  "name": "OAuthService",
  "id": 100,
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "allowRefreshTokenSubject": true
  }
}
```

The following combinations of token types are supported for delegation operations:

| Subject Token Type                               | Issued Token Type                                | Description                                                             |
|--------------------------------------------------|--------------------------------------------------|-------------------------------------------------------------------------|
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:access_token`  | Exchange an access token for another.                                   |
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:jwt`           | Exchange an access token for another as JWT.                            |
| `urn:ietf:params:oauth:token-type:access_token`  | `urn:ietf:params:oauth:token-type:refresh_token` | Exchange an access token for a refresh token.                           |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:access_token`  | Exchange an access token issued as JWT for another.                     |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:jwt`           | Exchange an access token issued as JWT for another as JWT.              |
| `urn:ietf:params:oauth:token-type:jwt`           | `urn:ietf:params:oauth:token-type:refresh_token` | Exchange an access token issued as JWT for a refresh token.             |
| `urn:ietf:params:oauth:token-type:refresh_token` | `urn:ietf:params:oauth:token-type:access_token`  | Exchange a refresh token of the application for an access token.        |
| `urn:ietf:params:oauth:token-type:refresh_token` | `urn:ietf:params:oauth:token-type:jwt`           | Exchange a refresh token of the application for an access token as JWT. |

Subject and actor tokens of the `access_token` and `jwt` types are access tokens issued by CAS, presented as their
identifier or as the JWT CAS issued for them; such a JWT may be presented with either type. CAS verifies a JWT with the
signing and encryption keys of the application it was issued to, or with its default keys when the application defines
none, and takes everything else from the access token it keeps. A JWT that CAS cannot verify, or that does not stand for
such an access token, is refused.

The exchanged token never outlives the subject token: it expires no later than the subject token, and it belongs to the
single sign-on session of the subject token, as any token issued within that session does. The `maxTimeToLive` of the
token exchange policy, an ISO-8601 duration such as `PT5M` or a number of seconds, shortens that further: exchanged
access, ID and refresh tokens, and the refresh token of native SSO, live no longer than that, whatever the expiration
policies of the application allow. Revoking the subject token revokes the tokens exchanged from it as well, and the
tokens exchanged from those in turn, whether it is revoked at the [revocation endpoint](OAuth-Authentication.html),
along
with the refresh token it was issued with, or removed from the registry by the token management endpoint. An exchanged
refresh token takes the access tokens refreshed from it, and the refresh token that replaced it, along. When a refresh
token that tokens were exchanged from is renewed, revoking the refresh token that replaced it revokes them as well.

With a [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html), exchanged access tokens carry their
actor
in the token itself, so delegation works as described here; the limits of that registry apply, such as tokens that
cannot be revoked, and a token exchange there issues no refresh tokens.

The exchanged token records the token exchange grant type, which is what token introspection and access tokens issued as
JWTs report as its `grant_type`. It keeps how the user signed in: the time of the authentication, its authentication
methods and its multifactor authentication context, from which `auth_time`, `amr` and `acr` are built. These are taken
from the single sign-on session of the subject token, or from the subject token when it has no session. Its scopes are
the requested scopes that both the subject token and the application were granted, and it keeps the claims the subject
token was requested with. The proof of possession of the subject token is not carried over, and neither are
authorization details ([RFC 9396](https://www.rfc-editor.org/rfc/rfc9396)): an exchanged token carries none. Access
token customizations that apply to tokens issued by CAS apply to exchanged tokens as well.

The exchanged token is bound to the [DPoP](OIDC-Authentication-DPoP.html) key or the client certificate the token
exchange request proves possession of, as tokens of other grants are. A subject token that is itself bound is only
exchanged by a request that proves it holds what the token is bound to: a DPoP proof made with the same key, or else
the request is refused with `invalid_dpop_proof`, or the same client certificate, or else the request is refused with
`invalid_request`.

## Identity Assertion Grants

An OpenID Connect application can obtain an Identity Assertion JWT Authorization Grant (ID-JAG) for its user, to present
to another authorization server that trusts CAS, often in another trust domain, with the JWT bearer grant
([OAuth Identity Assertion Authorization Grant](https://datatracker.ietf.org/doc/draft-ietf-oauth-identity-assertion-authz-grant/)).
That authorization server issues an access token for its own APIs in exchange, with no redirect and no consent
screen for the user. The application asks for `urn:ietf:params:oauth:token-type:id-jag` as the requested token type,
names that authorization server, by its issuer, as the only `audience`, and presents one of these subject tokens:

| Subject Token Type                               | Description                                                                                          |
|--------------------------------------------------|------------------------------------------------------------------------------------------------------|
| `urn:ietf:params:oauth:token-type:id_token`      | An ID token CAS issued to the application, unexpired, whose single sign-on session is still valid.   |
| `urn:ietf:params:oauth:token-type:refresh_token` | A refresh token of the application, when its token exchange policy allows refresh tokens as subject. |

An ID-JAG is issued only to confidential OpenID Connect applications, whose users are known by their principal id, as the
application's username attribute leaves it by default: the ID-JAG names the user by that id, the same for every
application that asks for the same authorization server. When that authorization server also signs its users in through
CAS with OpenID Connect, keep the default user id for it as well, so that its users and the ID-JAGs it receives name them
alike. Applications with pairwise or attribute-based user ids, access
tokens and JWTs as subject tokens, and actor tokens are refused with `invalid_request`. ID-JAGs name no actor, so a
subject token that does, as tokens of a delegation do, is refused as well. Signing out of CAS ends the ID-JAGs an
application can obtain with an ID token: CAS accepts an ID token only while the single sign-on session it was issued in
is valid, so with a [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html), which keeps no sessions,
only refresh tokens can be presented. An ID token the application obtained by exchanging the token of another
application its policy lists among its `allowedSubjectClientIds` is the application's own, so that policy also lets it
obtain ID-JAGs for the users of that application.

The token exchange policy of the application lists the authorization servers it may obtain ID-JAGs for, each with the
client id the application has there, which the ID-JAG names; without one, the application's own client id is used. The
policy may also list, for each of them, the scopes that may be granted, as regular expressions that match a whole scope
case-sensitively; the requested scopes outside that list are dropped, and without a list all requested scopes are
granted, leaving the decision to that authorization server, so define the list wherever CAS should limit them. These are
scopes of that authorization server, not of CAS, so the scopes of the application do not apply. The
requested resources are allowed as for any token exchange, and an ID-JAG for an authorization server the policy does not
list is refused with `invalid_target`.

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/.*",
  "name": "OIDC",
  "id": 100,
  "supportedGrantTypes": [ "java.util.HashSet", [ "authorization_code", "urn:ietf:params:oauth:grant-type:token-exchange" ] ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "idJagAudiences": {
      "@class": "java.util.HashMap",
      "https://as.example.org": "client-at-as"
    },
    "idJagAllowedScopes": {
      "@class": "java.util.HashMap",
      "https://as.example.org": [ "java.util.ArrayList", [ "chat\\..+" ] ]
    }
  }
}
```

The ID-JAG is a JWT of the type `oauth-id-jag+jwt`, signed with the key CAS signs the application's ID tokens with,
which CAS publishes; it is never encrypted for the application. It carries the issuer, the user, the authorization
server as its audience, the client id there, the granted resources and scopes, when the user signed in, and the DPoP key
or client certificate the request proved possession of, as `cnf`. It is short-lived, five minutes by default, which can
be tuned through CAS settings; it never outlives the subject token, nor the `maxTimeToLive` of the token exchange
policy. The response carries it in `access_token`, with the token type `N_A`, its lifetime in `expires_in` and the
granted scopes in `scope`, and no refresh token. The discovery document of CAS lists
`urn:ietf:params:oauth:token-type:id-jag` among its `identity_chaining_requested_token_types_supported`.

{% include_cached casproperties.html properties="cas.authn.oidc.id-token.id-jag" %}

## Trusted Issuers

CAS can accept tokens that authorization servers and identity providers outside CAS issue, when CAS settings trust
their issuers and the token exchange policy of the application lists them. Each trusted issuer is named by its issuer
identifier; its public keys are those the settings name, as a file, a URL or the key set itself, or else those the
metadata it publishes at its well-known location points to, whose issuer must be the issuer itself. Keys are kept for a
while and fetched again when a token names a key that is not among them; an issuer is asked at most once a minute, whether
it answers or not. Only asymmetric
signatures, with the algorithms accepted for the issuer, are verified; unsigned, encrypted or secret-signed tokens are
refused.

{% include_cached casproperties.html properties="cas.authn.oauth.trusted-issuers" %}

A token of a trusted issuer is accepted as the subject token of a token exchange, as `urn:ietf:params:oauth:token-type:jwt`
or, for OpenID Connect applications, as `urn:ietf:params:oauth:token-type:id_token`, the ID token of another OpenID
provider. It must be signed by the issuer, unexpired, and issued for CAS, naming its issuer or token endpoint as its
audience, or an audience the token exchange policy of the application lists, such as the client id the application has
at that issuer, which it puts in the ID tokens it issues to the application. The audiences are listed per application,
so that an application cannot exchange a token the issuer issued to another one. For the same reason, a token issued for
CAS itself must name the client it was issued for, with `client_id` or else `azp`: the application, or an application
whose tokens the token exchange policy lets it exchange; a token issued for CAS that names no client, or another client,
is refused with `invalid_request`. Its
subject names the user: it is resolved as CAS resolves any user, which gives the user the id and attributes CAS knows
them by, and none of the other claims of the token are carried over; the issuer is trusted to name the user, not to
describe them. The user never signed in to CAS, so the access strategy of the application is enforced for them at the
exchange, and a user it refuses is refused with `invalid_grant`. The exchanged token is an access token, as an identifier or as a JWT, for the application, and expires no
later than the token of the issuer; there is no single sign-on session of CAS behind it, so signing out of CAS does not
end it, and refresh tokens, ID tokens, identity assertion grants and native SSO are not issued for it. A token of the
issuer bound to a DPoP key or a client certificate, with `cnf`, is exchanged only along with a proof of that key, else
`invalid_dpop_proof`, or with that certificate, else `invalid_request`, and the exchanged token is bound in turn; a public
application may only exchange such a bound token. A token of the issuer that names an actor, an actor token presented
with it, or an issuer the policy does not list is refused with `invalid_request`. Tokens whose issuer is CAS itself are always handled as tokens CAS issued.

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/.*",
  "name": "OIDC",
  "id": 100,
  "supportedGrantTypes": [ "java.util.HashSet", [
    "urn:ietf:params:oauth:grant-type:token-exchange",
    "urn:ietf:params:oauth:grant-type:jwt-bearer"
  ] ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "allowedSubjectIssuers": [ "java.util.HashSet", [ "https://idp.example.org" ] ],
    "allowedSubjectAudiences": [ "java.util.HashSet", [ "client-at-idp" ] ]
  }
}
```

The same list of issuers also lets the application redeem the [identity assertion grants](OIDC-Authentication-JWT-Bearer.html#identity-assertion-grants)
those issuers issue for CAS with the JWT bearer grant.

## Errors

Refused token exchange requests receive the following errors,
as [RFC 8693](https://www.rfc-editor.org/rfc/rfc8693#section-2.2.2)
describes them:

| Error                  | Reason                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
|------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `invalid_request`      | The request is invalid: a subject or actor token that is missing, unknown, expired or cannot be verified, tokens of an application the policy does not list, an actor or a requested token type the policy does not allow, an actor the attribute of the user named by the policy does not list, a requested token type CAS cannot issue to the application, an ID token requested without the `openid` scope, a refresh token as subject token that the policy does not allow or that was issued to another application, no actor token when the token exchange policy requires one, a certificate-bound subject or actor token without its client certificate, or, for an ID-JAG, more or fewer than one `audience`, a subject token other than an ID token issued to the application or one of its refresh tokens, an ID token whose single sign-on session has ended, a subject token that names an actor, an actor token, or an application that does not know users by their principal id, or, for a token of a trusted issuer outside CAS, an issuer the policy does not list, a token that is not issued for CAS, is issued for CAS but names no client or another client, names an actor, is bound to a certificate the request does not present or by an unsupported method, or is not bound while the application is public, an actor token, or a requested token type other than an access token. |
| `invalid_target`       | A requested `resource` or `audience` that the application or its token exchange policy does not allow, a `resource` that is not an absolute URI without a fragment, or, when refreshing a refresh token issued by a token exchange, a `resource` outside the targets of the exchange, or, for an ID-JAG, an `audience` the token exchange policy does not list.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `invalid_dpop_proof`   | A DPoP-bound subject or actor token without a DPoP proof made with its key, or a token of a trusted issuer outside CAS bound to a DPoP key without a DPoP proof made with that key. |
| `invalid_scope`        | Requested scopes that the subject token was not granted, or, for an ID-JAG, none of the requested scopes allowed.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| `interaction_required` | For native SSO, an application that asks the end-user for consent, as it does when it does not bypass the approval prompt.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| `invalid_grant`        | A client not allowed to use the token exchange grant, or, for native SSO, a device secret that does not match the ID token or a single sign-on session that has ended, or, for a token of a trusted issuer outside CAS, a user the access strategy of the application refuses. |

## Delegation vs. Impersonation

When principal `A` impersonates principal `B`, `A` is given all the rights that `B` has within some defined rights
context and
is indistinguishable from `B` in that context. Thus, when principal `A` impersonates principal `B`, then insofar as any
entity receiving such a token is concerned, they are actually dealing with `B`. It is true that some members of the
identity system might have awareness that impersonation is going on, but it is not a requirement. For all intents
and purposes, when `A` is impersonating B, `A` is `B` within the context of the rights authorized by the token.

With delegation semantics, principal `A` still has its own identity separate from `B`, and it is explicitly understood
that while `B`
may have delegated some of its rights to `A`, any actions taken are being taken by `A` representing `B`.
In a sense, `A` is an agent for `B`.
