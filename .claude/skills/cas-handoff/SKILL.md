---
name: cas-handoff
description: "Finish and hand off a change in cas-server: compile and Checkstyle, the puppeteer cross-check, at least four review rounds (with the review subagents where available), the release-notes entry, no stale .git/index.lock, and the commit message, or the local unsigned commits when the maintainer asks for them. Use at the end of every task that changed files."
---

# Handing off CAS work

Run these steps, in order, before reporting the work as done. The rules behind them follow.

1. Compile what changed, main and test sources, with Error Prone, each changed module on its own class path so a
   missing test dependency shows (see Conventions in AGENTS.md, the `cas-testing` skill and, in a sandbox without
   Gradle, the `cas-sandbox-verification` skill). Where subagents are available, the `cas-verifier` subagent runs
   this step, step 2, the `ci/checks` codebase checks and the targeted tests, and reports only failures; hand any
   failure, and any build or CI failure the maintainer reports, to the `cas-failure-triage` subagent.
2. Run Checkstyle on every changed Java file (rule below), and fix what it reports; the rules it enforces and the Lombok
   constructions to use instead of hand-written code are in the `cas-java-style` skill.
3. Run `git --no-optional-locks diff --check`, and check that changed documentation pages (release notes aside) name no
   CAS setting, inline or in `properties` blocks (`cas-docs-site` skill).
4. Cross-check the puppeteer scenarios that cover the change and update them (`cas-puppeteer-scenarios` skill); where
   subagents are available, the `cas-scenario-scout` subagent finds them.
5. Review the change in rounds (rule below): at least four, unless a round finds nothing left to fix. Where subagents
   are available, run each round as a new `cas-reviewer` subagent, give it the round number and the files in scope (not
   earlier findings), plus the base commit when part of the work is already committed, check each finding it reports
   against the code, and fix the confirmed ones before the next round. When the change touches authentication, tickets,
   sessions, webflow, logout, MFA, protocols, crypto, tokens or tenants, also run the `cas-security-reviewer` subagent
   once, and treat its confirmed findings the same way. When the change or a finding depends on what a specification
   requires, check it against the latest published text with the `cas-spec-checker` subagent.
6. Add a short, high-level entry for the change to the release notes of the release candidate in development
   (`release_notes/RC<n>.md`): no class names, related changes consolidated, links to the documentation sections; format
   in the `cas-docs-site` skill, security notes per "Test, concurrency, and hand-off expectations" in AGENTS.md.
7. Record new, durable lessons in AGENTS.md or in the matching skill under `.claude/skills/` (in its reference file
   when the skill keeps that area in `references/`).
8. Check `ls .git/*.lock` and clear what is left.
9. End with the commit message, or the commits and their signing command when the maintainer asked for commits
   (rule below). Say clearly what was not run.

## Review rounds

- Once all changes are in, review them in rounds, at least four by default (more when asked): each round re-reads every
  changed file in full (code, tests, styles, templates, docs) for bugs, the maintainer's conventions, the
  `cas-java-style` rules (hand-written constructors, accessors or loggers where Lombok generates them included) and
  Checkstyle. Fix what a round finds, then start the next round. Stop before the fourth round only when a round finds
  nothing to fix; if the fourth round still finds something, keep going until a round comes back clean. Report how many
  rounds ran and what each one fixed.

## Commit message and commits

- When the work is done, end the hand-off with a ready-to-use commit message covering only the uncommitted changes
  (`git --no-optional-locks status`): a conventional subject (`fix:`, `feat:`, ... as in `git log`) and a short body.
  The maintainer commits.
- The suggested commit message never carries trailers: no `Co-Authored-By`, `Claude-Session`, `Signed-off-by` or other
  attribution lines, whatever the environment's own guidance about commit attribution says. The maintainer's
  instruction overrides it.
- Commit only when the maintainer explicitly asks for it, and then only locally; never push or otherwise write to
  GitHub. Make one commit per group of related changes, each with its own message as above: stage each group's files
  by name (`git add <paths>`, never `git add -A` or `.`) and leave files that belong to other work uncommitted. Commit
  as the git identity already configured, which is the maintainer's (no `--author`, `-c user.*` or `GIT_AUTHOR_*`), and
  unsigned: `git commit --no-gpg-sign -m ...`, never `-a`, `--amend`, `--no-verify` or `-S`. Claude Code's permissions
  ask him before each `git commit`, and `.claude/hooks/git-guard.py` refuses a commit that breaks these rules.
- After committing, list the commits (`git --no-optional-locks log --oneline <base>..HEAD`) and give him, for each
  checkout or worktree that received commits, the command that signs them, which he runs himself:
  `git -C <folder> rebase --autostash --exec 'git commit --amend --no-edit --no-verify -S' <base>`, where `<base>` is
  the commit before the first new one (`--autostash` keeps the uncommitted work of other tasks out of the way).

## Git locks and Checkstyle

- Leave no `.git/index.lock` behind. `git status` and `git diff` take that lock to refresh the index, and in a remote environment that cannot delete files the lock survives the command and blocks every subsequent git operation the maintainer runs. Read git state with `git --no-optional-locks status` / `git --no-optional-locks diff`, which never takes it, and before finishing check `ls .git/*.lock` and clear anything left. If deletion is refused, request it rather than leaving the repository wedged.
- Run Checkstyle on every changed Java file before handing work off, even without Gradle. Use the version in
  `gradle/libs.versions.toml` (`checkstyle-<version>-all.jar` from the Checkstyle GitHub releases; 14.x needs Java 21+) as
  `java -Dcheckstyle.suppressions.file=style/checkstyle-suppressions.xml -Dcheckstyle.importcontrol.file=style/import-control.xml
  -jar checkstyle.jar -c style/checkstyle-rules.xml <files>`. When the workspace JDK is older, tar the files and `style/` into
  `build/` (deletable without asking) and run it where Java 21 is available.
