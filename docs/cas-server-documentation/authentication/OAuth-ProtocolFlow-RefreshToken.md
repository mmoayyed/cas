---
layout: default
title: CAS - OAuth Protocol Flow - Refresh Token
category: Authentication
---
{% include variables.html %}

# OAuth Protocol Flow - Refresh Token

The refresh token grant type retrieves a new access token from a refresh token (emitted for a previous access token),
when this previous access token is expired.

| Endpoint                | Parameters                                                                                        | Response              |
|-------------------------|---------------------------------------------------------------------------------------------------|-----------------------|
| `/oauth2.0/accessToken` | `grant_type=refresh_token&client_id=<ID>`<br/>`&client_secret=SECRET&refresh_token=REFRESH_TOKEN` | The new access token. |

When refresh tokens rotate, the new refresh token never outlives the one it replaces: the grant ends when its first refresh
token would have expired, however often the client refreshes, as [RFC 9700](https://www.rfc-editor.org/rfc/rfc9700#section-4.14.2)
recommends. A longer grant takes a longer refresh token lifetime. Token responses that carry a refresh token also carry
`refresh_token_expires_in`, the seconds left before it, and so the grant, expires.
