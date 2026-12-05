---
name: cas-multitenancy
description: "Keep CAS multitenancy isolated: the tenant of tickets and services (TenantExtractor, X-Tenant-Id, /tenants/{id}, TenantRoutingFilter), cross-tenant refusals for service and proxy tickets, SSO participation and webflow resumes, tenant-scoped records (MFA devices, consent decisions), per-tenant resources built from TenantDefinition (ciphers, message bundles, authentication handlers) and how tenant definitions are stored and redacted. Use when touching tickets, services, ClientInfo, tenant definitions or repositories that store tenant-scoped records."
---

# Multitenancy

Tenant rules for individual modules stay with them: MFA device repositories in `cas-google-authenticator`, consent in
`cas-attribute-consent`, tickets in `cas-ticket-registries`; tests that set a tenant on `ClientInfo` follow the rule in
AGENTS.md.

## Isolation

- Multitenancy isolation: every ticket carries the tenant it was created in (`getTenantId()`), taken from the request
  (`TenantExtractor`: `X-Tenant-Id` header, else the `/tenants/{id}` path; a header naming another tenant than the path is
  an `UnknownTenantException`, answered with 400 by `ClientInfoThreadLocalFilter`). CAS grants service and proxy tickets only
  when the granting ticket's tenant equals the requested service's tenant, and validation compares the service ticket's
  tenant with the validating service's tenant both ways; no tenant only matches no tenant. A cross-tenant refusal is
  `UnauthorizedSsoServiceException`, never `InvalidTicketException`, which makes the webflow destroy the TGT that is still
  valid in its own tenant. SSO participation compares the TGT's tenant with the `ClientInfo` tenant, which
  `TenantRoutingFilter` sets for requests it routes to a tenant by host name (the filter that records `ClientInfo` runs
  before it, on the original path), and a TGT created without a service takes the `ClientInfo` tenant through the `tenant`
  authentication attribute. Anything that builds a new `Service` from a request's service (selection strategies,
  compactors) must copy the tenant over.

## Per-tenant resources

- Per-tenant resources: `TenantDefinition.bindProperties()` binds all of `CasConfigurationProperties` and is costly; never
  call it per request or per message. Build what a tenant needs once per definition in a Caffeine `weakKeys()` cache keyed
  by the `TenantDefinition` (identity), as `DefaultCipherExecutorResolver`, `TenantRoutingFilter` and
  `CasReloadableMessageBundle` do; `DefaultTenantsManager` swaps in new definition instances on reload or save, which drops
  the old entries. A tenant gets its own cipher only for settings under that cipher's crypto prefix
  (`containsBindingUnder`), since a cipher built without keys generates random ones. Tenant authentication handlers are
  built per call: hand them to `DisposableAuthenticationHandlers` rather than destroying them while the request may still
  use them. Tenant definitions are written back in their stored form (`{cas-cipher}` values and expressions intact), and the
  multitenancy endpoint masks secret-looking values with `TenantsManager.REDACTED_PROPERTY_VALUE`, which a save keeps as stored.

## Tenant-scoped records

- Tenant-scoped records are strict: a record with a tenant (`OneTimeTokenAccount`, `ConsentDecision`) counts only in that
  tenant, and a record without one only outside any tenant (`isAssignedToTenant`). Shared repositories return every
  tenant's records, so code acting for a user filters them (`OneTimeTokenCredentialRepository.getForCurrentTenant`/
  `countForCurrentTenant`, `DefaultConsentEngine.findConsentDecision`); admin paths (actuators, MCP) stay unscoped.
  `ClientFlowExecutionRepository` records the first tenant a webflow runs in and refuses a resume in another named tenant;
  steps at the urls outside any tenant are allowed and keep the recorded tenant, since provider callbacks may land there. Tenant ids
  must match `TenantsManager.TENANT_ID_PATTERN`.
