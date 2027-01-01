# cadence

A to-do app built for people with ADHD: daily routines, weekly targets, long-interval upkeep, one-off
tasks and a backlog, in one place, without guilt when a day goes badly.

- **Today** is one list or blocks of the day, switchable any time, or just one thing at a time.
- **Routines** come up on set days, a number of times a week, or some time after they were last done.
- **The backlog** keeps what won't happen this week, and offers one that fits when there's time.
- **Streaks** are off unless you turn them on for an item. Nothing is ever shown as overdue.

[`docs/spec.md`](docs/spec.md) has the design and the reasons behind it.

> **There's no sign-in yet.** The app listens on this machine only. Don't expose it to a network.

## Run it

Needs Docker and [mise](https://mise.jdx.dev) (or Java 21).

```sh
mise install
mise run dev       # starts Postgres, then http://localhost:8090
mise run check     # compile, test, check formatting
mise run backup    # dump the database to data/, which git ignores
```

`config.yml` lists the settings, each with its `CADENCE_*` variable.

## Code

Kotlin on Java 21: Dropwizard, JDBI, Flyway and PostgreSQL 18, with server-rendered pages (kotlinx.html)
and htmx.

| Where | What |
|---|---|
| `rules/` | What's due, streaks and the backlog: plain functions, no database or clock |
| `db/` | Reads and writes the records |
| `web/` | Pages, forms and the request guard |
| `src/main/resources/db/migration` | The schema. Never edit an applied migration; add one |

What's due is calculated on each request and never stored. Real items and history live in the database,
never in this repo; examples and test data are made up.

htmx (`src/main/resources/assets/htmx.min.js`, 2.0.11) is included under its Zero-Clause BSD license.
