---
name: cas-release-notes
description: "Maintain the CAS release notes: find the active release candidate page, move repeated Other Stuff subjects into their own New & Noteworthy sections, add real screenshots of significant UI changes (Palantir, account profile, login screens) as galleries and a spotlight, and start the notes of a new version from a clean template. Run as /cas-release-notes tidy or /cas-release-notes new-line VERSION."
argument-hint: "tidy | new-line <version, e.g. 8.3.0>"
---

# Release notes: tidy the active page, add screenshots, start a new line

Arguments: `$ARGUMENTS`. `tidy` (the default) works on the active release candidate page; `new-line <version>` starts
the notes of a new development line. Release notes live in `docs/cas-server-documentation/release_notes/`; how pages,
tags, areas, the digest and the generated `RC.md` work is in the `cas-docs-site` skill ("Documentation site and release
notes"), and how entries are written (high-level, no class names, settings as setting links, links to the docs) is in
`cas-handoff` and AGENTS.md. Read those first. This skill moves and adds; it does not rewrite entries.

Commit only when the maintainer asks (`cas-handoff`); never push or tag. Deleting pages or images needs the maintainer's
OK, asked once with the full list. Write the steps into PLANS.md first and hand off a commit message at the end
(`cas-handoff`).

## Find the active release candidate page

1. The development version is `version` in `gradle.properties` (`8.2.0-SNAPSHOT` is the 8.2.0 line).
2. The candidate pages are `release_notes/RC<n>.md` whose `title:` names that version (`CAS - 8.2.0-RC<n> Release Notes`).
3. A candidate is released once the tag `v<version>-RC<n>` exists (`git --no-optional-locks tag -l 'v8.2.0-RC*'`). The
   active page is the highest `RC<n>` without a tag. When every page is tagged, the active one is the next `RC<n+1>`,
   which does not exist yet: ask before creating it (from the highest page's front matter, with empty notes).
4. Confirm with the maintainer when anything disagrees or is missing: a page whose title names another version, two
   untagged pages, no page for the line, or a tag missing for a release he says shipped.

## Tidy: give repeated subjects their own section

1. List every bullet under `## Other Stuff` with its tag (type, `data-area`), its first link and its subject: the feature
   or component it changes, as narrow as the entries allow (the Hazelcast ticket registry, Palantir, the Google Cloud
   Storage service registry, delegated authentication), not the broad area (`tickets`, `ui`).
2. A subject that already has a `###` section under New & Noteworthy takes its Other Stuff entries into that section.
   A subject with two or more entries and no section gets a new `### <Subject>` section, placed next to related
   sections and before `## Other Stuff`, with the topic IAL on the next line (`{: data-area="<area>"}`; add a type class
   only when every entry has the same type). Single entries stay in Other Stuff.
3. Show the plan first, as a table (subject, target section, new or existing, the entries by their first words), and
   move nothing until the maintainer agrees. Then move the bullets as they are, each keeping its own `{: .type
   data-area=...}` tag and wording; do not merge or rewrite them.
4. Fix what pointed at the old place: `release.upgrade[].section` and `release.highlights[].section` that named the Other
   Stuff area group now name the new heading; `section:` values must match a heading (the plugin warns otherwise).
5. Check: every bullet that left Other Stuff is in exactly one section (count the bullets before and after); `git
   --no-optional-locks diff --check`.

## Tidy: screenshots of significant UI changes

1. Find the visually significant changes on the active page: new pages, panels, dialogs, wizards or layouts in Palantir,
   the account profile (user portal), the login and multifactor screens, the theme builder and other screens people see.
   Skip polish: wording, colors, spacing, icons, a single button, fixes that change no layout. Propose the list (screen,
   what it shows, the section it illustrates, the scenario that reaches it) and wait for the maintainer's pick.
2. Capture real screens in the cloud sandbox by default; fall back to asking the maintainer for a capture when a screen
   needs services or data the sandbox cannot start.
   - Bring the tree and the uncommitted changes over as `/cas-verify` does (its device command), and set up Gradle as
     the `cas-sandbox-verification` skill describes.
   - Build the war for the scenario that reaches the screen without running its script:
     `CI=true ci/tests/puppeteer/run.sh --scenario ci/tests/puppeteer/scenarios/<name> --build --headless --dry-run`
     (see the `cas-puppeteer-runner` skill). It starts CAS once and, with `CI=true`, stops it again; the war stays in
     `webapp/cas-server-webapp-tomcat/build/libs/`. Start that war yourself, detached (`setsid nohup ...`), with the
     scenario's `properties` and a self-signed keystore (`--server.ssl.key-store=...`). Scenarios whose
     `conditions.env` needs secrets (Duo) or whose services need Docker cannot run there; pick another scenario with
     the same modules (`palantir-mcp-signin` has Palantir, MCP and OIDC).
   - Drive it with a capture script kept under `build/release-shots/` (or the sandbox), never in the repository: plain
     Puppeteer with `PUPPETEER_EXECUTABLE_PATH`, a 1440×900 viewport at device scale factor 1, light theme unless the
     change is about dark mode, the scenario's users (Palantir: `casadmin`/`password` from its `users.json`; end users
     `casuser`/`Mellon`). Palantir pages open by hash (`#tickets`, `#access/matching`, `#protocols/oidc/discovery`,
     `#mcp`); some panels scroll inside a container, so scroll their element into view rather than the window.
     Create the data a screen needs first (applications through the `registeredServices` actuator, sessions by
     signing in), and wait for the screen to settle before `page.screenshot`.
   - Record in the `cas-sandbox-verification` skill whatever the first run needed beyond these steps.
3. Look at every screenshot before using it: the change is visible, nothing is cut off, no real person's data, no
   secrets, tokens or session ids. Retake rather than crop by hand.
4. Save them as `release_notes/img_<n>.png`, numbering on from the highest `img_*.png` the folder holds; keep each under
   about 300 KB.
5. Reference them as 8.1.0-RC4 did:
   - a front matter list per topic, named `<topic>_images`, of `src` / `alt` (what the image shows) / `title` (the
     caption: what the reader should notice);
   - `{% include imagegallery.html images=page.<topic>_images gallery_id="<topic>" %}` in that topic's section, after its
     opening paragraph;
   - optionally one spotlight in the `release:` block for the most visible change: `spotlight:` with `section` (the
     heading), `kicker` (for example `User interface`), `title`, `images` (the list's name), `summary` and up to four
     `points`. The digest shows its first three images.
6. Alt text and captions describe the screen in plain words, like the entries; no class names.

## New line: start the notes of a new version

1. Confirm the version with the maintainer (`gradle.properties` `version`, without `-SNAPSHOT`), and that every page of
   the previous line is released or may go.
2. Collect the facts: JDK from `sourceCompatibility` in `gradle.properties`; Spring Boot from `springBoot` in
   `gradle/libs.versions.toml` (major.minor); Gradle from `distributionUrl` in `gradle/wrapper/gradle-wrapper.properties`
   (major.minor); the scenario count from the folders of `ci/tests/puppeteer/scenarios` that hold a `script.json`
   (rounded down to the nearest ten is fine, as "approximately"); test coverage from the last page, unless the maintainer
   gives a newer figure.
3. Write `release_notes/RC1.md` from `template.md` next to this skill, filling `@VERSION@`, `@JDK@`, `@SPRING_BOOT@`,
   `@GRADLE@`, `@SCENARIOS@` and `@COVERAGE@`. It carries the front matter (line, summary, facts), the recurring
   OpenRewrite, Graal VM, Testing Strategy and JSpecify & NullAway sections without the previous line's bullets, and an
   empty Other Stuff.
4. Retitle the aggregate `release_notes/RC.md` (`title: CAS - <version> Release Notes`); its body stays generated.
5. List the other `RC<n>.md` pages and every `img_*.png` the new page does not reference, ask once, and remove them with
   `git rm` once the maintainer agrees (or hand him the command).
6. Find text that still names the previous line's page or version and update it: `.claude/skills/`, AGENTS.md and the
   docs (`git --no-optional-locks grep -n '<old version>'`), leaving history such as release notes of maintained lines
   alone.
7. Check: the new page opens with `{% include variables.html %}` and `{% include release-digest.html %}` and ends with
   `{% include release-footer.html %}`; no `section:` names a heading that is gone; `diff --check`.
