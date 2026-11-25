---
name: merge-pr
description: Merges an sshc pull request after the user said so, verifies the merge, then deletes the branch and updates main. Use only when the user has reviewed the pull request and asked for the merge.
---

# Merge a pull request

Run each step only if the one before it succeeded. If anything fails or looks different, stop, delete nothing, and tell the user.

1. **The merge message:** the pull request's description up to its `## Report` heading, so that the merge message is whole:
   `gh pr view <n> --json body -q .body | sed '/^## Report/,$d' > <file>` in the scratchpad.
2. **The head:** the local branch's last commit must be the pull request's head:
   `gh pr view <n> --json headRefOid -q .headRefOid` equals `git rev-parse HEAD`.
3. **Merge:** `gh pr merge <n> --merge --body-file <file> --match-head-commit <sha>`.
4. **Check:** `gh pr view <n> --json state,mergeCommit` says `MERGED`; after `git fetch origin`, the merge commit is the tip of `origin/main`, and `git merge-base --is-ancestor <sha> origin/main` holds.
5. **Only then clean up:** `git switch main`, `git merge --ff-only origin/main`, `git branch -d <branch>`, `git push origin --delete <branch>`.
6. **Tell the user:** the merge commit, what was checked, and that the branch is gone.
