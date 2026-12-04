# Home Assignment: Mini Database Monitor

## The story

A team runs an online shop on PostgreSQL. Lately the database is "sometimes slow" and nobody can say
**which queries** are to blame or **since when**. Your task is to build a small tool that answers that.

You will build:

1. **A collector** that periodically reads PostgreSQL's query statistics and stores them in a
   `monitoring` schema.
2. **A React page** that shows the top queries and how one query behaves over time.

**Time budget:** about **3–4 hours**. Please don't spend much more. A small solution that is clean,
correct and well explained beats a big one that is rough. If you run out of time, write down what you
would do next.

**Stack:** we prefer **Java** (any framework, or plain Java) for the collector and **React** (TypeScript
preferred) for the UI. If you're much stronger in another stack, use it and tell us why in the README.

---

## 1. Database setup (~20 min)

### Recommended: Supabase (free tier)

Create a free project at supabase.com. Supabase is the recommended option because the React UI can read
your `monitoring` schema directly through Supabase's built-in API (`supabase-js`), so **you don't need
to write a backend API**.

- Use the **Session pooler** connection string (IPv4). The direct connection may be IPv6-only. Avoid the
  *Transaction* pooler (port 6543): it breaks session-level behavior and prepared statements.
- `pg_stat_statements` is already enabled (in the `extensions` schema).

### Any other provider (Neon, Aiven, ...)

That's fine too, as long as it runs PostgreSQL 14+ with `pg_stat_statements` available. In that case
you also write a small read-only API (see 2.2). Note that Neon's free tier suspends the database when
idle, which resets the statistics counters. Your collector must cope with that.

### Seed the database and start the workload

The helper scripts are in this public repository:
**https://github.com/maayanosh/mini-database-monitor-assignment**

Node.js 18+ is needed for these helper scripts only:

```bash
git clone https://github.com/maayanosh/mini-database-monitor-assignment.git
cd mini-database-monitor-assignment/load
npm install
export DATABASE_URL='postgresql://USER:PASSWORD@HOST:PORT/postgres'

node load.js check     # verifies connectivity and pg_stat_statements access
node load.js seed      # creates a demo shop schema + data (~190 MB, 1–5 min)
node load.js run       # simulates application traffic until Ctrl+C (or --minutes N)
```

The workload is a realistic mix: many fast queries, some slow ones and some bad patterns. Your tool
should make the expensive ones obvious. Please don't change or "fix" `db/schema.sql`. Its flaws are
intentional.

Helpers for testing:

```bash
node load.js regress   # drops an index -> one query suddenly gets much slower
node load.js heal      # puts the index back
node load.js reset     # resets pg_stat_statements counters (if your provider allows it)
```

---

## 2. What to build

### 2.1 Collector

- Poll `pg_stat_statements` every **N seconds** (configurable, default 15 s).
- `pg_stat_statements` counters are **cumulative since the last reset**. Store what happened
  **between two polls** (per-interval deltas), not the raw totals.
- Your numbers must stay correct when:
  - counters **reset** (server restart, idle suspend, manual reset),
  - a statement appears **for the first time**.
- Ignore the collector's own queries.
- Write the results into tables in a **`monitoring` schema** in the same database. You design the
  tables. Something like one row per statement per interval with calls, total time and mean time is
  enough.

### 2.2 Reading the data

- **Supabase:** run `db/supabase-expose-monitoring.sql` and follow the comment at its top (one setting
  in the dashboard). React can then read `monitoring` with `supabase-js` and the project's public
  (anon / publishable) key. You may add SQL views if it makes the UI simpler.
- **Other providers:** write a small **read-only** API with two endpoints: *top queries* and *time
  series for one query*. Keep the database credentials on the server.

### 2.3 React UI: one page

- **Top queries table** for the **last 15 minutes**, sortable by **total time, mean time and calls**.
  Long SQL must stay readable.
- **Clicking a row** shows a **chart of mean latency and calls per interval** for that query.
- Proper **loading, empty and error states**.
- A refresh button is enough. Auto-refresh is a bonus.

Visual polish matters less than clarity. Imagine an on-call engineer opening this at 3 AM.

### 2.4 Bonus (only if you have time, pick at most one)

- Time-window selector (5 / 15 / 60 min) and auto-refresh.
- A small "current sessions" view from `pg_stat_activity`.
- A UI component test.

---

## 3. Testing (required)

- **Automated tests for the delta logic**, at least: a normal interval, a **counter reset**, and a
  **statement seen for the first time**.
- In your README, list **3–5 use cases** as short user stories, for example: *"As an on-call engineer,
  I can see which query consumed the most database time in the last 15 minutes."* For each one, say
  **how you verified it**: automated test, a manual scenario with `load.js`, or both.

We care more about testing the right things than about coverage numbers.

---

## 4. Use of AI tools

**AI coding tools are allowed.** We use them too. But **you own every line you submit.** In the follow-up
interview we'll go through your code with you and ask you to change something live. "The AI wrote it" is
not an answer.

In your README, say which tools you used **and for what**, and give one example where the AI was **wrong
or misleading** and how you noticed.

---

## 5. What to submit

Your **own** Git repository (GitHub or GitLab, public or shared with us; please don't open pull requests
against the assignment repo) with:

- [ ] Source code for the collector and UI (and the API, if you're not on Supabase)
- [ ] A short **README** with:
  - [ ] how to run it
  - [ ] which database provider you used
  - [ ] key decisions and trade-offs (especially the delta and reset logic, and your table design)
  - [ ] use cases and how each was verified (section 3)
  - [ ] AI usage (section 4)
  - [ ] what you would do next with more time
- [ ] **No passwords or keys in the repo.** Use environment variables. (The Supabase anon/publishable
      key is meant to be public. Still, please read it from config.)

Please keep your database available until the interview. We may ask you to show the tool live.

---

## 6. The follow-up interview

About **60–90 minutes**, together with two engineers:

1. A short demo and walkthrough of your code (~10 min).
2. Discussion of your decisions, tests and AI usage (~25 min).
3. A small live change to your own code, with your own tools, AI included (~25 min). Please have your
   development environment ready.
4. Your questions for us.

Questions about the assignment? Email us. Asking good questions is a plus.

Good luck, and have fun!
