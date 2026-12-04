# CLAUDE.md

Guidance for Claude Code sessions in this repository.

## What this is

A solution to the home assignment **"Mini Database Monitor"**. A collector reads PostgreSQL's
`pg_stat_statements`, stores per-interval deltas in a `monitoring` schema, and a one-page React
UI shows the top queries and how one query behaves over time. The author must be able to
explain and change every line.

## Read before working

1. `docs/BRIEF.md` - the assignment, verbatim. **The brief is the spec's source; every
   requirement in it is a checkbox in `docs/PLAN.md`.**
2. `docs/DESIGN.md` - the delta and restart rule, own-query exclusion, tables, read side, UI.
   Sections are **Decided** (with date) or **Proposed**; nothing is coded against a proposal.
3. `docs/PLAN.md` - phases, checklist, current state. **Update it as work lands.**
4. `docs/adr/` - one short ADR per decision a reviewer would ask "why?" about.
5. `docs/AI-LOG.md` - every real case where an AI tool was wrong or misleading, as it happens.

Reference only (not part of the submission): `../assignment-upstream/` holds the load
generator (`load/load.js`) and `db/schema.sql`. **Never change or "fix" `schema.sql`;** its
flaws are the test data.

## How to work here

- **Small, clean, correct, well explained beats big.** The brief says 3-4 hours. Extra effort
  goes into correctness of the delta logic, tests of the right cases and the README's
  reasoning, **not** into more features. Exactly one bonus item (window selector with
  auto-refresh).
- **Design first, then code.** Propose; the author decides; then implement. Explain
  non-obvious choices briefly as you go.
- **Small commits with clear messages**, each one reviewable on its own. Never push unless
  asked.
- **Readable over clever.** Plain Java, few dependencies, short methods, names from the
  domain (poll, reading, last snapshot, delta). A change should touch one file plus a test.
- **Tests for the things that are easy to get wrong** (brief §3): the delta function as a pure
  unit with one named case per rule, plus one integration test against a real PostgreSQL with
  `pg_stat_statements` (Testcontainers) that performs a real reset.
- **Review before merge: `/pr-review`.** An independent `pr-reviewer` agent reviews the PR, then
  the main agent checks every finding (running what depends on PostgreSQL) before anything is
  changed. Traps learned go into `.claude/knowledge/pr-reviewer.md`.
- **AI-LOG.md is genuine only.** Record an AI mistake when it actually happens (what was
  wrong, how it was noticed, what fixed it). Never invent or stage one.

## Guardrails

- No passwords or keys in git. `DATABASE_URL` and keys come from the environment (`.env`,
  gitignored; `.env.example` documents them). The Supabase anon key is public but still read
  from config.
- The `monitoring` schema is readable with the public key. Nothing that can hold a secret is
  copied into it (role DDL text is skipped by the collector).
- The UI reads `monitoring` only, read-only. The collector's connection string never reaches
  the browser.
- No company branding in the product. The README may say it is a home assignment.

## Stack (DESIGN.md §6-7)

- **Collector:** Java 21, plain Java (no framework), pgjdbc, a poll-and-sleep loop on the main
  thread, Maven wrapper; JUnit 5, Testcontainers (`postgres:17` with
  `shared_preload_libraries=pg_stat_statements`).
- **UI:** React + TypeScript + Vite, local-first (ADR 0006): one `feed` call through
  `@supabase/postgrest-js`, the last hour held in the browser, pure derivations, TanStack Query,
  our own SVG chart; Vitest for the pure functions.
- **Database:** Supabase free tier (session pooler), one SQL file `db/monitoring.sql`.

## Context system — how knowledge reaches a session

**What loads when.** This file, `.claude/rules/*.md` and the memory index load in every session. A
directory's `CLAUDE.md` loads when a file under it is read. Everything else — sibling docs, the
wiki, playbooks, tracks — is pulled on demand. Keep auto-loaded files inside their budgets
(`.claude/context/budgets.json`); move narrative to a pulled sibling or the wiki.

**Layers** (trust rises down the list, authority rises up it):
- **Canon** — the `CLAUDE.md` tree + `.claude/rules/`. Maintained by `/context-loop:update-knowledge`.
- **Wiki** `.claude/wiki/` — concept-level synthesis; start at `index.md` for any "how does X
  work end-to-end" question. After shipping something non-trivial: `/context-loop:wiki ingest`.
- **Tracks** `.claude/tracks/` — multi-session work; check `index.md` before non-trivial work,
  `/context-loop:track handoff` before stopping.
- **Playbooks** `.claude/knowledge/<agent>.md` — each dev agent's curated lessons;
  `/context-loop:groom <agent>` curates them.

**Engine.** The `context-loop` plugin. Each session links `.claude/context/engine` to it, so
scripts run as `node .claude/context/engine/scripts/<script>.mjs`; specs are in
`.claude/context/engine/specs/`.

**Health.** A one-line summary prints at session start; `/context-loop:context check` is the
full report with a fix command per finding. Nothing blocks.
