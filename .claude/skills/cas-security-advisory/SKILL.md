---
name: cas-security-advisory
description: "Run by the maintainer as /cas-security-advisory draft or /cas-security-advisory disclose [post]: write the initial CAS vulnerability post in apereo.github.io that gives nothing away, and later, once the grace period has passed, add the public details of each fix from the git history of the released lines."
disable-model-invocation: true
argument-hint: "draft | disclose [post file or date]"
---

# CAS security advisory posts

A CAS security release is announced in two passes on the Apereo blog, the `apereo.github.io` checkout next to this one
(`~/Workspace/GitWorkspace/apereo.github.io` on the maintainer's Mac; `$HOME/mnt/apereo.github.io` from a Cowork session,
which needs write access to that folder). The policy behind the passes is `developer/Sec-Vuln-Response.md` in the CAS
docs: the release and its initial post go out first, the fix commits and tags stay private for a **two-week grace
period**, then the post is updated with the details.

- `draft`: the initial post, published with the release. It names who is affected and what to upgrade to, never how
  the issues work.
- `disclose`: run only when the maintainer asks, after the grace period. It reads the fix commits of each released line
  and adds what was wrong, what it allowed and what changed.

Both modes write the one post file and nothing else. Never commit, push or tag in either repository: the maintainer
reviews the post and publishes it when he chooses. Write the steps into PLANS.md first and end with a commit message for
`apereo.github.io` (no attribution trailers), as in `cas-handoff`.

## The model post

Posts live in `_posts/cas/<YYYY-MM-DD>-vuln.md`. The newest one (by the date in its name) is the model: its front
matter, section order and standard text change between releases, so copy them from it, not from memory or from this
skill. The sections, in order: Overview, Affected Deployments, Exposure, Timeline & Credits, Patching (with Versions, a
`### <line>` per affected line and How to upgrade), Security In The AI Era, Support, Resources, and the signature.

Standard text, copied verbatim from the model: the front matter (`layout`, `title`, `summary`, `tags`), the two policy
links of the Overview, the paragraph after the affected versions block, the Drop-in Replacement and Forward Ports
alerts, How to upgrade, Security In The AI Era, Support, Resources and the signature. Everything else is specific to a
release and is never carried over: the exposure conditions, dates, reporters, details, compatibility alerts and
dependency paragraphs.

## draft

1. Ask for what the post needs and does not invent:
   - the affected lines and the patch version of each (`7.3.10`, `8.0.6`);
   - the publication date (default today) and the release date, if different;
   - when the reports came in, when they were fixed, and whom to credit (names and affiliations exactly as given;
     no names are guessed from commits or reports);
   - one issue or a series;
   - the exposure conditions. Offer a list from the fix commits in the maintenance checkouts (see `disclose`, steps 2-3),
     phrased as features a deployer knows they use, and let him confirm it.
2. Create `_posts/cas/<publication date>-vuln.md`. If a post with that name exists, ask before touching it.
3. Fill the release-specific parts:
   - **Overview**: the model's first sentence, starting "This is the *initial*" and naming a vulnerability or a
     *series*, followed by the broad area only, as earlier posts do ("that affect different features and aspects of the
     CAS server", "that affects how the CAS server manages application authentication requests"); end the paragraph
     with "Additional details will be made public once the security grace window has passed."
   - **Affected Deployments**: the lines, one per row in the fenced block.
   - **Exposure**: for a series, the numbered conditions ("Your CAS server is acting as a SAML2 identity provider.",
     "Your CAS server is using the Git Service Registry.") between the **IF ANY** sentences of the model; for one issue,
     the single condition in a sentence.
   - **Timeline & Credits**: reported and fixed dates and the credits, as given.
   - **Patching**: the release date, and one `### <line>` per affected line pointing to its version.
4. Run the leak check below and fix every hit before handing off.

### Leak check

The initial post is public the day it is pushed, while the fixes are private, so it must not help anyone find them.
Read the release-specific parts line by line, then search the whole file, and report what was checked. The standard
text copied from the model is exempt. The post must not contain:

- endpoints, URL paths, request parameters, headers, cookies or protocol message fields (`/oidc/register`,
  `RelayState`, `assertion consumer service`, `DPoP proof`, a `theme` header);
- CAS settings, class, method, module or test names, file paths, commit hashes or links to commits or pull requests;
- how an attack works or what it achieves: words such as bypass, forge, inject, crafted, arbitrary, without verifying,
  impersonate, escalate, execute, leak, redirect to, steal;
- a vulnerability class (Open Redirect, SSRF, XSS, RCE, CWE or OWASP names) unless the maintainer asks for it;
- details hidden from the page but present in the file: HTML comments, front matter fields, Liquid comments. The
  rendered site and the repository history both publish them.

Exposure conditions name features, not the vulnerable code path in them: "acting as an OAuth or OpenID Connect
provider", not "using dynamic client registration with the default scopes".

## disclose

1. Find the post: the argument, else the newest `*-vuln.md` whose Overview still says *initial* or carries the grace
   sentence. Read its affected lines, versions and release date (the Patching section; ask when it has none). When
   fewer than 14 days have passed since the release date, say so and wait for the maintainer to confirm.
2. For each line, use its checkout next to this one (`../cas-server81` for `8.1.x`, `../cas-server80` for `8.0.x`,
   `../cas-server73` for `7.3.x`; ask for any other line). Confirm the branch with `git --no-optional-locks -C <dir> rev-parse --abbrev-ref HEAD`, and
   check that the release is there: `git tag -l v<version>`. The 7.3.x line also marks releases with "next release"
   commits that bump `gradle.properties`; use them when a tag is missing, and ask when neither is there.
3. The range is from the previous release of the line to this one: `git --no-optional-locks log --no-merges
   --format='%h %ad %s' --date=short v<previous>..v<version>` (previous = the highest tag below the release). Read
   each commit (`git show --stat`, then the main and test changes) and sort it:
   - a security fix: goes into the post;
   - a dependency update with a security reason (an upstream advisory, as with Thymeleaf in `7.3.9`): one paragraph;
   - anything else (build, CI, release workflow, test-only, unrelated bug fixes): left out.
   Match the same fix across lines by subject or `git patch-id`, so the post can say which line has which fix. When
   it is unclear whether a commit is a security fix, list it and ask.
4. Update the post in place:
   - **Overview**: drop *initial* and the grace sentence. For a single issue, add one or two paragraphs here that say
     what was wrong and what it allowed, and skip the area sections below.
   - **Exposure**: keep the conditions, and check that every fix falls under one; when one does not, propose the
     missing condition. After the closing **IF ANY** sentence, add any dependency paragraph, then "The fixes cover the
     following areas. Unless noted otherwise, each fix is present in both `<v1>` and `<v2>`." (or the one version).
   - **Area sections**: `## <Area>` per feature (SAML2 Identity Provider, OAuth & OpenID Connect, Git Service
     Registry, Themes and Views), one bullet per fix. Each bullet says what CAS did wrong, what an attacker could do
     with it, and what CAS does now, from a deployer's point of view; mark fixes present in one line only
     ("(`8.0.6` only)"). Endpoints, parameters and protocol terms may be named now where they help a deployer judge
     exposure; class names, test names and commit hashes still stay out.
   - **Compatibility**: when a fix changes behaviour a deployment may notice (a request now refused, metadata now
     required, a warning now logged), add a `<div class="alert alert-warning"><strong>Compatibility</strong><br/>`
     block after that area's bullets saying what changes and what to do. Base it on what the fix and its tests do; a
     later commit on the line can soften a fix (an error turned into a warning), so read up to the release tag.
5. Check before handing off: every statement traces to a commit in the ranges; versions and line markers match the
   tags; nothing in the post goes beyond what the commits show; no class names, test names or hashes.
