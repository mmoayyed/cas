---
name: cas-backport
description: "Run by the maintainer as /cas-backport [commits | PR number]: decide which maintained CAS release lines a fix goes to and print ready-to-run cherry-pick commands with the adaptations each line needs."
disable-model-invocation: true
argument-hint: "[commit, range or PR number; default: the last commit]"
---

# Backport a fix

Arguments: `$ARGUMENTS`. With none, the fix is the last commit (`HEAD`). A pull request number means its commits on
apereo/cas (list them with `gh pr view <n> --repo apereo/cas --json commits`; their objects need
`git fetch origin pull/<n>/head`, run only with the maintainer's OK). Never commit, cherry-pick, check out or
push yourself: the maintainer runs the commands this produces.

1. Name the fix: list its commits (`git --no-optional-locks log --oneline <range>`) and show their subjects.
2. Check freshness: compare `git --no-optional-locks log -1 --format=%cd origin/<line>` of each maintained line (the
   lines are listed under Policy in `.claude/agents/cas-backport-scout.md`) with the fix's date. When a branch is
   missing or older than a few days, offer to run `git fetch origin <line> ...` and wait for the answer before going on.
3. Run the `cas-backport-scout` subagent with the commits. Where subagents are not available, follow
   `.claude/agents/cas-backport-scout.md` yourself.
4. Double-check every verdict against the code before reporting it: open the defect site on each line the scout calls
   `backport`, and the fixing commit it names for `already fixed`. Correct what does not hold, and say so.
5. Report, per line: the verdict and its reason in one sentence. For each `backport` line, print the commands for the
   maintainer's checkout of that line (kept next to this one: `../cas-server81`, `../cas-server80`, `../cas-server73`),
   for example:

   ```bash
   cd ../cas-server80
   git checkout 8.0.x && git pull --ff-only
   git cherry-pick -x <sha> [<sha> ...]
   ```

   followed by the adaptations the scout found (`path:line` and what to change), the tests to run there
   (`./gradlew :<project>:test<Tag> --tests "*<ClassName>"`) and the release-notes entry that line needs. When the patch
   does not apply cleanly, say which files will conflict and how to resolve each.
6. A security fix goes out through the maintainer's private release process: say so next to its commands, and do not
   suggest pushing it anywhere.
