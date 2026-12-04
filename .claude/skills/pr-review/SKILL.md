---
name: pr-review
description: >-
  Two-step review of a pull request or branch: an independent pr-reviewer agent reviews it, then
  the main agent critically checks every finding (running the ones that depend on PostgreSQL)
  and gives the owner one synthesis. Use when the user asks to review a PR or branch, or before
  a PR is merged. Never posts or changes anything without the user's word.
---

# /pr-review [PR number or branch]

Without an argument: the current branch against `main`.

## Step 1: independent review

1. Find the base and head: `gh pr view <n> --json baseRefName,headRefName` for a PR number,
   otherwise the current branch against `main`. Check the head branch is up to date locally.
2. Spawn the `pr-reviewer` agent (`.claude/agents/pr-reviewer.md`). Its prompt gives only:
   - the diff to review (`git diff <base>...<head>`) and the commit list;
   - which docs and ADRs the change touches;
   - findings already known and accepted or deferred, so they are not repeated;
   - **no conclusions of your own** about the change.

   The agent reads its own playbook (`.claude/knowledge/pr-reviewer.md`) for known traps.
3. Wait for it. Don't review the same change yourself meanwhile.

## Step 2: critical review of the findings

For every finding:

- **Check it against the code.** Read the lines; reproduce the scenario in your head or for real.
- **Run what depends on PostgreSQL behaviour** on a local container, and run tests where a claim
  is about them. Say for each conclusion whether you read, reasoned or ran it.
- **Judge the proposed fix, not only the finding:** does it change the end state? Does it break
  another case? A wrong fix is worse than none.
- **Apply the owner's rule to fixes and suggested tests:** an addition needs a one-sentence
  concrete value.
- Note what the reviewer missed, and where it was overconfident (a fix marked as if verified that
  wasn't).

## Step 3: one synthesis for the user

Group every finding as:

| Group | Meaning |
|---|---|
| Fix now | confirmed, with the fix you checked |
| Defend | correct as is; give the one-sentence answer for the interview |
| Defer | real, but next steps; README material |
| Rejected | with the reason, especially a wrong proposed fix |

End with a proposed batch of changes and ask before making it.

## Rules

- Nothing is posted to GitHub, committed or changed without the user's word. Draft PR comments
  first if the user asks for comments.
- When a review teaches something durable (a trap, a wrong assumption), propose an entry for
  `.claude/knowledge/pr-reviewer.md` in its v2 format and regenerate the index:
  `node .claude/context/engine/scripts/playbook-index.mjs pr-reviewer`.
