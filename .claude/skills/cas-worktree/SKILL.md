---
name: cas-worktree
description: "Give each cas-server task its own git worktree under ../cas-server-worktrees/TASK, so parallel sessions never mix changes, commits or index locks; how to create one on the maintainer's Mac, reach it from a Cowork session, hand it off and remove it. Use when starting a task, or as /cas-worktree TASK."
argument-hint: "[task name, e.g. redis-index-cleanup]"
---

# One worktree per task

Several sessions often work on the repository at the same time. In one checkout their changes mix, the hand-off commit
message has to list which files belong to which task, and one session's `.git/index.lock` blocks another's git
commands. A worktree per task keeps each task's changes, build outputs and locks apart while sharing one `.git`.

Task name: `$ARGUMENTS` (short, lowercase, hyphenated). With none, derive one from the task and say which.

## Create it on the Mac

Worktrees are made by the maintainer or by Claude Code running on his Mac, never from the Cowork VM: git records the
absolute paths of the machine that runs `git worktree add`, and VM paths break the worktree on the Mac. From the main
checkout:

```bash
git worktree add -b task/<task> ../cas-server-worktrees/<task> "$(git branch --show-current)"
```

- `task/<task>` is a local branch from the branch the main checkout is on (the development branch, `master` or
  `next`); creating it commits nothing. Commit in it only when the maintainer asks, and never push: the rules are the
  main checkout's (`cas-handoff`).
- `../cas-server-worktrees/` sits next to the main checkout, not inside it: `ci/checks`, `select-scenarios.py` and
  Checkstyle runs walk the tree they start in and would pick up a copy nested inside it. Gradle's `clean` empties
  `build/`, so a worktree there would be lost.
- The worktree has its own `build/` and Gradle project cache; the first build there takes longer, and the Develocity
  build cache makes up most of it. IDEs open it as a separate project.
- Record the task's PLANS.md entry in the worktree's own `PLANS.md`.

## Work in it from a Cowork session

- The session needs the folder: request access to `../cas-server-worktrees` once (`device_request_folder_access`);
  the main checkout stays connected, since the worktree's git data lives in its `.git`.
- The worktree's `.git` file points to the Mac path, which the VM cannot resolve. Run git there with the worktree's
  git directory named explicitly:

  ```bash
  cd $HOME/mnt/cas-server-worktrees/<task>
  GIT_DIR=$HOME/mnt/cas-server/.git/worktrees/<task> GIT_WORK_TREE=$PWD git --no-optional-locks status
  ```

  (the mount names follow the connected folders; `git --no-optional-locks` as everywhere else).
- When no worktree exists yet, ask the maintainer to run the command above, or work in the main checkout if he says so.

## Finish

- Hand off as in `cas-handoff`, naming the worktree and branch in the hand-off.
- The maintainer commits in the worktree (or has the session commit there, `cas-handoff`), merges `task/<task>` into
  that branch, then removes it:
  `git worktree remove ../cas-server-worktrees/<task> && git branch -d task/<task>`. `git worktree prune` clears
  entries whose folder was deleted by hand.
