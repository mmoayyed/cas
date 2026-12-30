---
layout: default
title: CAS - Admin Console
description: "Palantir, the CAS admin dashboard, for managing registered services, inspecting sessions and tickets and operating the server from the browser."
category: Installation
---

{% include variables.html %}
 
# Admin Console & Dashboard
   
CAS provides a number of facilities and dashboard that can be used to administer and manage the CAS server deployment.
Such options usually are not mutually exclusive and are designed to work together and present various aspects
of the CAS configuration and build that might include application registrations, configuration properties, etc.

{% tabs casadminoptions %}

{% tab casadminoptions Palantir %}
   
Palantir is the next generation of the [CAS Management](https://github.com/apereo/cas-management) tool. It is now part of the 
CAS codebase in an attempt to both streamline the development and release processes and to ensure the tool
remains consistent and up to date. Its intention is to act as the overall admin management tool and console for the CAS server,
and presents a user interface to allow one to add and modify application registrations, observe CAS server status, 
state of single sign-on sessions, access strategy and authorization, protocol payload simulations and a lot more.

Support is enabled by adding the following module into the overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-palantir" %}

Accessing the Palantir dashboard will by default require a form-based user authentication. The credentials
used to access this feature are those presented by Spring Security configuration:

{% include_cached casproperties.html thirdPartyStartsWith="spring.security.user" %}
                                   
You need to make sure the authenticated user is assigned a `ROLE_ADMIN` role/authority to be able to access critical functionality.

Palantir also supports routing authentication requests to the CAS server itself. This feature is 
disabled by default and needs to be explicitly enabled.

{% include_cached featuretoggles.html features="Palantir.cas-authentication" %}

Once enabled, you may create an application registration entry for Palantir and assign a specific access strategy
to it to only allow access to authorized users, or you may instruct Palantir to reject authentication attempts
that do not pass the access requirement rules.

{% include_cached casproperties.html properties="cas.palantir.cas-authentication" %}
        
By default, authenticated users are assigned a `ROLE_USER` role/authority. To access critical functionality as an admin,
you will need to resolve and release a `role` attribute to Palantir with a value of `ADMIN` or `ROLE_ADMIN` 

Furthermore, note that Palantir requires a number of actuator endpoints, such as `info`, `env`, etc that are 
provided by CAS and Spring Boot. It essentially sits on top of actuator endpoints and consumes and renders data. You
will need to make sure these endpoints are enabled and exposed for your CAS deployment. There are startup checks in 
place to ensure required actuator endpoints are present and configured. For best results, you may want to enable
and expose all actuator endpoints and certainly require authentication access for each endpoint.

Once enabled, Palantir is available at `/cas/palantir`.

Palantir follows the light or dark appearance of the operating system. The theme button in its navigation bar switches
between light and dark, and the settings dialog can return Palantir to the operating system's choice; the choice is
remembered by the browser. *Reset preferences*, in the settings dialog, removes everything Palantir keeps in the
browser, such as the theme, views, filters, editor options and drafts of unsaved edits, and reloads Palantir with its
defaults; the sign-in session is kept. The pages that refresh on their own, such as events, logs and metrics, refresh
only while they are shown and the browser tab is in view, one request at a time, as often as the settings dialog says;
changing how often applies at once, without reloading. A table that refreshes is drawn again only when what it shows
changed, the log file is read from where the last read stopped, and events are read from the newest one shown.
Pages with charts load the charting library the first time one of them is opened. Pages that are read once, such as consent decisions, loggers, scheduled tasks and the ticket catalog, say when they were read
and offer *Refresh*; throttled attempts refresh on their own. A table wider than the page scrolls sideways on its own. The heap dump analysis on the *System* page has CAS count the instances
and shallow size of each class of its heap, which takes seconds, or analyzes a heap dump file chosen from the computer.
With *Retained Sizes* turned on, CAS takes a heap dump and works out what each class keeps alive, on the server so the
dump never travels to the browser; that can take minutes on a large heap, and the dialog shows how long it has been
at it.

Palantir opens on *Home* (<kbd>g</kbd>), a page of widgets: the server and its health, the health checks charted as on
the system page, heap and processor use, HTTP requests (a minute, average and slowest time, errors), the URLs that
answer slowest on average, leaving out Palantir's own, actuator and static requests, runtime metrics
(garbage collection pauses, errors logged, system load), single sign-on sessions, applications by type, leaving out
the services CAS registers for itself, and the latest changes to applications with who made them. With
[service change history](../services/Configuring-Service-Version-History.html) installed, the changes of every CAS
server are listed from that shared history; without it, those of the server Palantir runs on since it started. A widget's title opens the page it summarizes. Widgets can
be dragged to another place, moved with their arrow buttons or hidden; *Customize* brings hidden widgets back or resets
the page, and the browser remembers the order and the hidden widgets. *Spotlight* in a widget's header puts the other
widgets away and lets that widget fill the page, magnified, text and charts alike; leaving the spotlight, with the same button or <kbd>Esc</kbd>, brings
the page back as it was. The page is drawn from one summary that the server
puts together and keeps for a few seconds per part, so it costs one request per refresh, and only the parts the shown
widgets need are put together: hiding a widget that is slow to fill takes its work off the server for that person, and
the server widget then says only that CAS is running when the health widget is hidden;
a widget whose data comes from an actuator endpoint that is not exposed is left out. The health checks are named only
to administrators and to those the health endpoint itself shows its components to; others see the overall health only.
Reloading Palantir stays on the page that was showing.

Changes Palantir makes, to the actuator endpoints and to Palantir itself, rely on the browser's session and so carry a
CSRF token, which Palantir sends on its own; a change made with the session but without the token is refused. Scripts
and other clients that authenticate each request themselves, such as with basic authentication or a bearer token, are
not asked for a token.

Every page has a link, such as `/palantir/dashboard#system`, and so do applications, users and tenants:
`#applications/42` opens the page of application 42, `#users/casuser` looks that user up and `#tenants/acme` shows
that tenant. A link can also land
on one panel of a page, with a name for each row of tabs on the way, such as `#system/metrics` or
`#protocols/oidc/discovery`; a tab's name is usually its label in lower case with dashes, without the name of its
page, and a few tabs have a shorter one, such as `oidc`. A link that names no panel of a row shows its first tab. The
link of the page shown is in the address bar, and follows the panel shown, so it can be copied and pasted into a
ticket, and the browser's *Back* and *Forward* move between the pages shown. The menus of an application and of a
tenant offer *Copy Link*. Pages link to one another too: a username in single sign-on sessions, throttled attempts,
consent decisions, events and audit records opens it on the *Users* page, a service URL of a session or consent
decision opens the application CAS uses for it, a tenant in the events opens it on the *Multitenancy* page, and a
session's ticket-granting ticket is looked up on the *Tickets* page. A ticket is never put in the address, since it
signs its user in.
Leaving an application's page for the list puts the focus back on that application's card or row.

Each application has a page of its own, where every link to an application lands, such as from *Home*, the charts,
the audit log, the search box or the access check, and which its card's *Details* button opens. It shows the
application's protocol, whether it is enabled and takes part in single sign-on, as both its access strategy and its
single sign-on participation policy decide, along with any condition the policy sets, its definition with buttons to
copy its patterns and addresses, who may use it and how (the attributes it requires or rejects and their values, for
each strategy of a chain, its multifactor providers, and the attributes it releases with the names they are released
as), its sign-ins over the last two hours when the audit storage can count them, and its latest changes with who made
them when the history of application definitions is recorded, with buttons to edit it, check access to it, view its
history or copy its link. A username typed under *Check Access for a User* is checked against the application right
away. For an application that receives [service tickets as JWTs](Configure-ServiceTicket-JWT.html), the page shows
whose keys sign and encrypt them and the public key that verifies their signature, ready to copy or download as a PEM
file.
The breadcrumb, the navigation bar or the browser's *Back* return to the list.

The application list and pages also point out definitions worth a second look: a pattern that matches every address,
one that allows plain HTTP to a host other than the server itself, a CAS application with the same pattern as one CAS
evaluates first (so CAS never uses the later one), an expired application, and one with neither a description nor
contacts. These checks are made from the definitions the dashboard reads; *Needs a Look* narrows the list to the
applications that have one, their cards name them, and an application's page lists them with what each means.

The search button in the navigation bar, also opened with `Ctrl+K` (`⌘K` on macOS) or `/`, finds any page or
section of Palantir, including the sections inside a section such as the key rotation of OpenID Connect, a registered application by its name, identifier or service id, and common actions such as
creating an application, checking access, finding the application for an address, looking a ticket up, switching the
theme, opening the settings or signing out. Arrow keys move through the matches and `Enter` opens one. Typing a username
also offers to look that user up, check the user's access or end all of the user's sessions; typing an address offers
to find the application CAS uses for it or check access to it; typing a ticket id offers to look it up. It opens with
the last search, selected so typing replaces it, and with the match chosen last marked, so `Enter` opens it again; this
is remembered in the browser, except for a ticket id, which is never kept.

The *Users* page gathers what CAS holds about one user: single sign-on sessions, registered multifactor devices,
trusted devices, devices authorized to sign the user in with a [QR code](../authentication/QRCode-Authentication.html),
attribute consent decisions, resolved attributes, accounts the user may impersonate, the passwordless account, password
history, throttled login attempts, [risky login attempts](../authentication/Configuring-RiskBased-Authentication-Calculation.html)
with the score of each risk calculator that made them risky, whether the user has accepted the [acceptable usage
policy](../webflow/Webflow-Customization-AUP.html) and the policy terms that apply, the user's account on a
[SCIM](../integration/SCIM-Provisioning.html) server, the interrupt the user would see at login, the verifiable
credentials issued to the user, the user's credential requests held for a decision and recent audit events, over the
last day, week or month. Each source that has something recorded for the user gets a card, which
expands to show its records and its usual actions, such as ending a session, removing a device, revoking a consent
decision, resetting the user's acceptance of the policy so that they are
asked again at their next sign-in, provisioning the user to a SCIM server or deactivating their SCIM account, or
ending all of the user's sessions or revoking all of the user's consent decisions at once; the first card starts
expanded. A source is only consulted when the
actuator endpoint behind it is enabled and exposed, and the page itself is hidden when none of them is. OAuth and
OpenID Connect tokens load with the other cards: the ticket registry is asked for that user's tokens only, which
registries backed by a database or a cache look up by user. The attribute release preview picks its application the way the access check does:
typing a name, service id, client id or id suggests the matching applications.

<kbd>Shift</kbd>+<kbd>Z</kbd> turns zen mode on and off: the CAS header, the navigation bar and the footer are put away so
the page has the whole window, while the keyboard shortcuts and the search keep working. The browser remembers the
choice, and a small button at the top right leaves zen mode.

The *Throttles* page lists every throttled login attempt, or only those of one username, matched regardless of case,
accents and spacing, of one IP address, or of both, with how many failed attempts and locks each had, when the first and
last failures were made, and the endpoint, CAS node and tenant of the last one; *Unlock User* removes every throttled
attempt of that username so the user can sign in again at once, *Unlock Address* removes every throttled attempt from
that IP address, such as one that many users share behind a network gateway, and either says when there was nothing to
remove. The menu of each attempt unlocks its user or its address the same way. Above them, the page sums up authentication throttling: whether the throttle store
can be read and which store it is, whether failure and capacity throttling are on, the records the store keeps and how
many are locked, and the failures, refused requests, locks and released records this node counted since it started,
each broken down by kind, cause or source. The summary reads the health and metrics endpoints, and shows what they
answer; the store's health and the throttling modes appear once the authentication throttling health indicator is
turned on through CAS properties, since CAS turns health indicators off by default. The
*Consent* page and the audit events likewise show the consent decisions or the audit records of one username. The
*Consent* page imports one consent decision, or an archive of them as its *Export* writes it, and the *Multitenancy*
page imports tenants as its *Export* writes them; an imported decision or tenant replaces one with the same id. *Export*
leaves out the secret values of a tenant, such as passwords, so importing keeps the values CAS holds for a tenant it
already has, and leaves them out of a new one. A logger can be reset to the level it inherits from its parent. A new
logger is created in CAS with the level chosen for it, which applies at once until CAS restarts, and its name is
suggested from the loggers CAS knows. The thread dump on the *Tasks* page can be downloaded as
text, the way the JVM prints it.

The multifactor section lists the [multifactor authentication providers](../mfa/Configuring-Multifactor-Authentication.html)
CAS registers by rank, each with how it is doing: for Duo Security, whether Duo answers and how quickly, from the Duo
ping endpoint, and for providers that keep registrations, how many users registered. The selected provider shows its
rank, failure mode, registered users, bypass rules and how many of its settings differ from their defaults, and its
settings grouped as identity and ranking, behavior, bypass, storage and security. Each setting appears once, with the
value that takes effect and the property source it comes from, its description and whether it keeps its default;
secrets stay hidden. A setting can be looked up in the configuration metadata or overridden when the configuration
can be changed at runtime, and settings left at their default can be shown as well. A filter narrows the providers
and their settings. A Duo Security provider also looks a user up in Duo: how Duo treats their next sign-in, and, with the Duo
Admin API, their name, email address, account status, enrollment, last login, devices, groups and bypass codes.
From there, new bypass codes can be created and shown once, and the account's status, name and email address changed.
The [CAS Simple](../mfa/Simple-Multifactor-Authentication.html) provider offers *Issue Token*, which signs a user in with
the username and password given and issues a token of the provider for a service, as CAS sends one to the user, so a
token can be issued for testing or support; the token, its user and service, and how long it lives are shown once.

Under *Multifactor Credential Repositories*, the multifactor section has a card for each repository of registered
[Google Authenticator](../mfa/GoogleAuthenticator-Authentication.html) accounts,
[WebAuthn](../mfa/FIDO2-WebAuthn-Authentication-Registration.html) devices and
[YubiKey](../mfa/YubiKey-Authentication.html) accounts whose actuator endpoint is enabled, with how many records it
holds and for how many users. *Export* downloads every record as a zip, *Import* takes such a zip or a single JSON
record, so records can move from one server or repository to another, and *Delete All* removes every record after a
confirmation. Removing one user's devices is done from the *Users* page or the devices section.

When [QR code authentication](../authentication/QRCode-Authentication.html) is included, the *Users* page always
offers its card, even before the user has a device, and *Authorize Device* authorizes the device identifier typed on
the card for that user. Devices are kept only when a device repository is defined through CAS properties; without one,
every device may sign any user in, none is listed, and Palantir says so when a device is authorized.

Restarting CAS from the *System* page shows CAS stopping and starting again, with the time it takes, while Palantir's
own panels wait; once CAS answers again, Palantir offers to reload. A restart that finishes between two looks is
recognized by when CAS last started; Palantir also says so when CAS seems to restart too quickly to notice, or takes
longer than usual.

The *MCP Server* page, under *Platform*, lists what the [MCP server](Admin-MCP-Server.html) offers AI clients: its tools,
resources and prompts, with what each one does, its parameters, whether it changes CAS, the role it needs and how long it
may run. Signed in to the MCP server, it runs them as any MCP client would: a tool is called with a form built from its parameters, or with JSON, and
shows its result, the messages exchanged and the calls made so far. Tools that change CAS ask for confirmation first, and
tools the credentials do not allow are marked as such.

When [OpenID Connect](../authentication/OIDC-Authentication.html) is also included, Palantir signs in to the MCP server
with CAS: CAS opens in a new window, signs the person in, asks them to allow Palantir to use the MCP server and hands
Palantir an [access token](Admin-MCP-Server.html#oauth-access-tokens) for it, so what they may do follows from the
attributes CAS resolves for them. CAS registers Palantir as an OpenID Connect application for this on its own, without
anything to configure, and keeps it out of the list of applications. The credentials of an MCP administrator or operator
work as well. Palantir keeps the access token for the browser tab, so that reloading the page connects again with it
until it expires or the MCP server refuses it; disconnecting, signing out of Palantir or closing the tab forgets it.
A username and password are kept only while the page is open.

Beside the workbench, *Access* lists what the MCP endpoint did with the requests it received, from the audit log: tool
calls, resource reads and prompt requests with their outcome, requests refused before they reached the MCP server, such as
failed or throttled authentications and access tokens that lack a scope, and the sessions administrators ended, with
requests per hour by outcome when the audit storage can count them, and the slowest tools, resources and prompts this
CAS node ran since it started, by average and longest time, with how often each was called and failed. *Sessions* lists
the MCP sessions of all CAS nodes that share the ticket registry, with the user and client of each and when it was
started and last used, and ends one from its menu; its client then has to start a new session. When CAS knows [tenants](../multitenancy/Multitenancy-Overview.html), a
picker above the tabs makes the page act in one of them: the workbench connects again in that tenant, so that it lists and
runs tools the way the [MCP server](Admin-MCP-Server.html#multitenancy) does for the tenant, and *Access* and *Sessions* only
show the requests and sessions of the tenant.

*System Metrics* opens on a board of pinned metrics, each with its current value in its own unit, a trend while the
page is open and a warning when usage passes three quarters or nine tenths; the pins are kept in the browser. The
explorer lists every metric by family, filterable by name, and shows the selected one's statistics, with the average
where it has a count and a total, a live trend, and a breakdown by any of its tags; clicking a bar narrows the metric
to that tag value, and the metric can be pinned to the board as narrowed.

When the history of application definitions is recorded, the change history of an application lists its versions,
latest first with who changed each one, and shows the selected version side by side with the current definition or with the version before it,
highlighting the lines and words that differ. *Restore this version* makes the selected version the current definition
again, after a confirmation.

The authentication section lists, under *Interrupts*, which [interrupt](../webflow/Webflow-Customization-Interrupt.html)
a user would see at login, optionally signing in to a given application: the message, links and data of the interrupt,
whether it blocks the login, and what each interrupt source answered.

Under *Verifiable Credentials*, the authentication section has two tabs. *Issued Credentials* lists the
[verifiable credentials](../authentication/OIDC-Authentication-Verifiable-Credentials.html#credential-status) issued to a user
that carry a status, until they expire: each one's name, as the issuer metadata gives it, its status, the application
it was issued through and when it expires, with its identifiers and status list entry under *Details*. The list can be
narrowed by status. A valid credential can be suspended or revoked, a suspended one reinstated or revoked, and a revoked
one reinstated; revoking and reinstating a revoked credential ask first. Wallets and verifiers see the change the next
time they read the status list. The link `#authentication/credentials` opens it.

*Deferred Issuance* lists the requests for verifiable credentials that CAS
[holds for a decision](../authentication/OIDC-Authentication-Verifiable-Credentials.html#deferred-credential-endpoint): each one's
transaction, user, application, credential, number of credentials, status and when it was requested. A request is
approved or denied from its menu; denying asks first. The wallet collects the credentials, or is told they will not be
issued, the next time it asks. The link `#authentication/credentials/deferred-issuance` opens it; the *Users* page
opens it narrowed to the requests of the user it shows, with a button that shows every request again.

Under *Impersonation*, it shows the accounts a user may [impersonate](../authentication/Surrogate-Authentication.html)
as cards, or says that the user may impersonate any account or none. When attribute resolution is available, each card
can fetch the attributes of its account, which opens attribute resolution with that account filled in.

Writing a new application definition by hand starts from a template: CAS ships templates for the protocols the
deployment supports, such as releasing selected attributes, requiring multifactor authentication, persistent SAML2
NameIDs, public OpenID Connect clients with PKCE or pairwise subject identifiers, which can be filtered by protocol and
searched, or the definition can start blank, be pasted or be read from a file. The editor then checks the JSON as it is
typed, marks the line of a problem CAS reports when validating or saving, and can switch to the wizard, listing any
setting the wizard does not cover with a way back. Templates of your own can be offered by placing application
definitions as JSON files in a folder; the dashboard reads them again whenever a file in the folder is added, removed
or changed, so a new or edited template is offered the next time the dashboard is shown.

{% include_cached casproperties.html properties="cas.palantir.templates-directory" %}

*Import* accepts an application definition in JSON or YAML, or a zip of JSON definitions such as the one *Export*
produces; an imported application replaces one with the same id. Several JSON or several YAML definitions can be
chosen at once and are imported one after another, naming any that could not be imported; an archive is imported on
its own, and the dashboard says how many of its definitions were imported and how many could not be read. An import
stops once CAS no longer accepts it, such as after the session expired, and says which files were left. While the file uploads and CAS imports it, the dashboard shows the progress of the upload and that the server
is busy.

Before changes to an existing application are saved, the application is read again. When someone else saved or
deleted it after the edit started, also when the edit was kept as a draft and resumed later, the dashboard shows what
they changed and asks whether to keep editing or to save anyway.

An endpoint whose access level is read-only only answers reads, so the dashboard disables what would change something
through it, such as saving an application, ending a session or changing a logger, and explains why. What only reads
keeps working: encrypting a value, validating a Groovy script and analyzing a heap dump. Checking access, decrypting a
value and validating an application stay with endpoints that are not read-only, since they check passwords, reveal
secrets or read definitions from the request.

When the sign-in session ends, the dashboard notices with its next request, or within a quarter of a minute when it
makes none, says so and returns to the sign-in page.

The wizard asks for what an application answers, such as its service id, redirect URI or entity id, in the section of
its protocol, next to the protocol's other settings.
Among its advanced sections, the wizard sets an application's delegated authentication policy, when its access
strategy checks the required and rejected attributes, and which users an interrupt notification applies to; its
consent policy can leave attributes and services out of consent. Access can be decided by Cerbos, Permit.io or
Amazon Verified Permissions, or, for surrogate sessions, by the surrogate's attributes or a Groovy script; OpenID
Connect claims can be released per scope, for a custom scope or regardless of scope, with claims mapped to attributes;
SAML2 service providers can be given the attributes released to attribute queries or those mapped from entity
attributes. The wizard also matches services by the start of their URL, keeps applications out of single sign-on
altogether, sets the salt and source attribute of anonymous and pairwise identifiers, and sets how OpenID Connect relying parties
sign backchannel authentication requests and whether those requests may carry a user code. Its SCIM Provisioning
section sets the [SCIM](../integration/SCIM-Provisioning.html) server an application's users are provisioned to, with
its credentials, and tests the connection to that server, showing what it supports, before the application is saved.

Settings CAS can chain have a switch above their type that makes them a chain: the access strategy, its activation
criteria and delegated authentication policy, the attribute release policy, its activation criteria, value filters and
consent policy, and the single sign-on participation policy. A chain shows how it decides, such as whether every
strategy must allow access or any one may, or how released attributes are merged, and a tab per member; the
section's fields edit the member whose tab is chosen, and members can be added, moved and removed. A member the wizard
has no fields for, such as a chain inside the chain, is kept as it is and edited as JSON. Where to send a user the
chained access strategies refuse belongs to the chain itself, so it stays with the chain when members change and moves
to the one strategy left when the chain is turned off.

Fields of the wizard whose values come from a standard or from the server suggest them as they are typed, each with a
short description, while still taking any value: SAML2 metadata locations (a URL, a metadata query server, a file or
a Groovy script, and the prefix of each metadata manager the server has, such as MongoDB,
a relational database, Redis, DynamoDB or Amazon S3), SAML2 NameID formats, authentication context classes, bindings,
XML signature, digest and encryption algorithms, entity attributes and their values, such as entity categories, OpenID Connect signing and encryption
algorithms, client authentication methods, subject types and the default issuer, OAuth token types and the client ids
of other applications as audiences, the WS-Federation protocol, token types, namespaces and default realm, CAS ticket
lifetimes and uses, durations, time units, HTTP methods and header names, locales and time zones, and the attributes,
authentication handlers and multifactor providers of the server. Fields that hold a list are completed one entry at a time.

When adding a SAML2 service provider, *From Metadata* fills the wizard from the provider's metadata: from a URL,
which CAS reads on the dashboard's behalf without registering, caching or storing it, or from metadata XML pasted or
chosen as a file. When the metadata is an aggregate, the dashboard asks which service provider to use. The entity id,
name, description, information and privacy URLs, logo, metadata location, a single declared NameID format, assertion
signing, an attribute release policy for a research and scholarship category or for the attributes the provider
requests, and its contacts are filled in for review before saving.

A SAML2 application asks for its metadata location before its entity id. When the metadata location is a metadata
store, such as MongoDB or Amazon S3, or a metadata query (MDQ) server, and the application has no entity id yet, the
wizard asks whether the application should accept every service provider of that source. Accepting sets the entity id
to `.+`: CAS then trusts every service provider whose metadata it finds there, none of them needs an application of its
own, and the application's policies apply to all of them. Otherwise the entity id, or a pattern of entity ids, is
entered as usual.

When SAML2 service provider metadata management is available, *Upload Metadata* beside the metadata location stores
the provider's metadata with a metadata manager and points the application at it, and *Manage Metadata* closes the
wizard, asking first when it holds unsaved changes, and shows the entries of the application's metadata manager under
*Protocols*. Choosing the metadata file to upload suggests a name for it from the metadata: the service provider's
display name, else its organization's display name or name, else the host of its entity id or the last part of an
entity id that is a URN; an aggregate is named after the name it gives itself. A name already typed is kept. After the
upload, an application with no name yet takes the name of its service provider the same way.

The applications chart and the authentication flow diagrams can be magnified to fill the window, with their
magnify button or a click on them; a magnified diagram can be zoomed and moved.

The feature catalog lists the CAS features present in the deployment and their modules. When dynamic configuration
sources are available, the menu of a feature or module turns it off or on by storing its feature flag in the
configuration source the operator chooses; CAS decides which features run when it starts, so the catalog marks what
changes after a restart, and a feature turned off stays listed so it can be turned on again.

The dynamic configuration sources, whose properties can be changed at runtime, list their properties with a menu
to view, update or delete a value. When [configuration security](../configuration/Configuration-Properties-Security-CAS.html)
is set up, the menu also encrypts a plain value or decrypts an encrypted one, stores the result in the same source and
offers to refresh CAS so that the change takes effect.

A SAML2 application whose metadata comes from a web address links to it; one whose metadata is held by a metadata
manager, such as MongoDB, a relational database or Git, is tagged with that source and links to the service provider
metadata management under protocols with that manager selected, and a file or classpath location is tagged as such.

*Check Metadata Health*, in the menu of a SAML2 application, reports on the provider's metadata: whether CAS can
download it from its location, on the dashboard's behalf, and finds the service provider in it, whether CAS resolves
it the way it does at login, with its signature and validity checks, and when the metadata and the certificates the
provider publishes expire, warning a month ahead. The metadata that was read is shown. Nothing is registered, stored
or removed from the metadata cache.

The discovery profile of CAS as an OpenID Connect provider, on the *Protocols* page, shows what relying parties most
often need from it without opening the whole document: the issuer, every endpoint it publishes with a button to copy
it, the scopes and claims it offers, the response types, grant types and other flows it supports, the client
authentication methods and signing and encryption algorithms it accepts, and which optional features are turned on.
*View JSON* shows the whole document.

When [OpenID Federation](../authentication/OIDC-Authentication-Federation.html) is included, *Federation Keys* lists
the keys CAS publishes in its entity configuration, each marked current, future or previous, and the historical keys
with when they were retired or revoked and why. *Rotate* lets the future key start signing, *Retire Previous Keys* stops
publishing the previous keys, and *Revoke Key*, in a key's menu, revokes it with a reason, such as a private key
believed compromised.
*Entity Configuration*, beside it, decodes the statement CAS publishes about itself: its entity id and role, when it was
issued and when it expires, the federation key that signed it and that key's state, the authorities above it, its trust
marks, its federation endpoints and its metadata for each role it plays, with the decoded statement and the signed one
a click away.

*Rotate Client Secrets*, in the menu of an OAuth or OpenID Connect application, replaces every client secret, or only
the expired ones, with new random secrets that expire after the chosen duration, and shows the new secrets once so they
can be handed to the application. A public client, without secrets, has nothing to rotate.

An application can be disabled from its context menu, and enabled again, after confirming; disabled applications are
marked in the table and the cards. An access strategy that has no switch of its own is combined with a disabled default
strategy while the application is disabled, and left as it was once it is enabled again. Applications can be selected by
clicking their card or row, and clicked again to deselect them, with Shift to select a range, or all of those the search
and type filter show at once, and the selection exported, as a zip of their definitions that *Import* accepts, disabled
or enabled together (those already in that state are left alone), compared when two are selected, or deleted together;
*Delete All* removes every application from the service registry after the operator confirms. When the [history of
application definitions](../services/Configuring-Service-Version-History.html) is recorded, deleting applications offers
*Undo*, which brings them back as they were, and the latest changes on *Home* offer to restore an application deleted
earlier; applications removed with *Delete All* cannot be restored. Cleaning the ticket registry of expired tickets asks
first, then says how many tickets were removed. *Compare* reads both definitions again and shows the fields they differ
in, every field side by side, or the difference of their JSON. Once an action succeeds for every selected application,
the selection is cleared; if it fails for any of them, the selection is kept so the action can be tried again.

The *Tickets* page looks a ticket up by its id, or browses the tickets of a type, of one user or of everyone, reading at
most as many as asked for; the counts by type above the form browse a type when clicked. The tickets show in a table
with their ids shortened, and the selected ticket shows beside it with its user, service, the time it has left, the
tickets it granted and its JSON, with *Copy* for its whole id and *End Session* for a ticket-granting ticket.

*Access Check*, under the access pages, tells whether a user may access an application and why, the way CAS decides
at sign-in. The application field takes a service URL, a client id or an entity id, and suggests registered
applications by name or identifier; under the field, the application CAS resolves the value to is shown, matched in
evaluation order, with a warning when another application is matched before the one picked. When a value is both the
entity id of a service provider and a URL a CAS application answers, the dashboard asks which of them to check; an
application picked from the list is checked with the parameter of its own protocol. The applications' menu
offers *Check Access* to open the check for an application. The password is checked only on request. The answer shows a verdict with its reason, the steps CAS
went through as a row of passed and failed steps (whether the application is enabled and has not expired, whether the
user signed in, and the access strategy's activation and required and rejected attributes, or the answer of a strategy
that decides by other means), each required or rejected attribute with the values it names next to the user's values,
the user's attributes and the application's definition, with links to open the application or edit its access
strategy. The last checks are kept in the browser, without passwords.

*Application Matching*, next to the access check, lists every application whose pattern matches an address, in the
order CAS evaluates them, and says which one CAS uses for it, which ones it never reaches because an application
evaluated earlier is used, and which ones it passes over for that request, such as a client it finds by its client id.
CAS does the matching itself, with each application's matching strategy. The address can be sent as a service URL or
as the entity id of a SAML2 service provider; for an OAuth or OpenID Connect client, the address carries its client id,
as CAS receives it at sign-in. Applications not active in this environment and those CAS uses for its own requests are
not listed, though one of those can be the one CAS uses. Each match names its evaluation order and pattern, its
matching strategy when it is not the default full match, says when the application is disabled, and opens the application's page. The link `#access/matching` opens
it.

*Duplicate Application* opens a copy of an application in the wizard as a new application, named after the original,
with its service id left empty and, where the application has them, a new client id and secret. When the wizard or the
definition editor holds changes that are not saved, closing it asks whether to keep editing, keep a draft and close, or
discard the changes. Drafts are kept by the browser, never on the server, while changes stay unsaved, so a reload or a closed
tab loses nothing; reopening the application, or a new application of the same type, offers to resume the draft.
Secrets are left out of drafts and put back from the saved application when a draft resumes; a chained policy that was
moved or removed in the draft gets back its own secret, or none when it can no longer be told apart from the others. A draft
is dropped once it is thirty days old.

Switching to a page or to a tab inside it puts the cursor in its first field, such as the username of a lookup, so
typing can start at once. `Esc` leaves the field again, and the single-key shortcuts work as before.
Pressing `?` outside a text field, or choosing *Keyboard shortcuts* in the search palette, lists every keyboard shortcut.
Rows with actions in Palantir's tables can be reached with the keyboard: `Enter` chooses the focused row and `Shift+F10`
opens its actions, as a right click does. When a new application asks for its type, the number shown on each type
chooses it; those numbers only choose a type while the types are shown and leave the page's own shortcuts alone.

{% endtab %}

{% tab casadminoptions Spring Boot Admin %}

CAS takes advantage of Spring Boot Admin server to manage and monitor its internal state visually. As a Spring Boot Admin client, CAS registers 
itself with the Spring Boot Admin server over HTTP and reports back its status and health to the server’s web interface.
     
More details about this integration is [available here](../monitoring/Configuring-SpringBootAdmin.html).

{% endtab %}

{% endtabs %}
