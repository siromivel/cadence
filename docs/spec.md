# cadence: MVP spec

Draft, 2027-01-01, for review.

## Purpose

Help people with ADHD get through ordinary days and make progress on long-term goals. Where a
feature would be powerful but adds upkeep, choices or guilt, leave it out.

One user for now. The MVP runs in a browser and should fit a phone screen; a native app comes later.

## Design principles

These are design bets, not medical claims. We keep the ones that help in real use.

| Difficulty | What the app does |
|---|---|
| Things out of sight are forgotten | One box on every page captures a thought in one step. Only a name is required. |
| Starting is hard | An item can have a **first step** ("put shoes on"). **Just one** shows a single item and nothing else. |
| Time is hard to feel | Today can be split into blocks, with the current one open. |
| Long lists overwhelm | Today holds only what belongs to today. The rest is one tap away, and "Not today" is always available. |
| Falling behind leads to avoidance | No red, no overdue counts. After time away, Today looks like any other day. |
| Distant rewards don't motivate | Checking off responds at once, and what's done today stays visible. |
| Systems become a chore, or a way to procrastinate | Good defaults, few settings, and no setup needed before first use. |

## Kinds of item

| Kind | Example | On Today when | If not done |
|---|---|---|---|
| **Set days** | Lift Mon/Wed/Fri; stretches daily | It's one of its days | Recorded as missed; doesn't carry over |
| **Times per week** | Strength 3x, not on lifting days | The target isn't met and it's a good day | Offered on another day until the week ends |
| **Since last done** | Water filter, every 6 months | The interval has passed | Stays; the next one counts from the day it's done |
| **One-off** | Call the dentist | Its day has come | Stays for 7 days, then returns to the Inbox |

Details:

- **Times per week.** Weeks start on Monday, and a day counts once. An item can name another item to
  avoid: a day is good if that other item is neither scheduled nor done on it. When the days left
  equal the sessions left, every day is offered.
- **Since last done.** Appears in Coming up before it's due (14 days by default). If nobody knows when
  it was last done, the app asks for a first due date.
- **One-off.** With no date it goes to the Inbox, not Today. It may also have a real deadline; one with
  a deadline never returns to the Inbox by itself. An item that does return is marked as having come
  back, so it isn't lost silently.
- **Steps.** An item can have a list of steps, which are a guide. One tap completes the whole item.

Every item can be edited, paused and archived. Changing a schedule applies from today and never
rewrites history.

## Screens

### Today

The same items, shown in one of two ways. A switch on the page changes it at any time.

**List**

    Friday                            [List] Blocks
      ○ Stretches
      ○ Skin care
      ○ Lift
      ○ Call dentist
    Done today: 1                     [Just one]

**Blocks**

    Friday                            List [Blocks]
      Morning     2 of 2 done
    > Afternoon   now
        ○ Lift
        ○ Call dentist
      Evening     1 to do
      Any time    1 to do

- The default blocks are morning, afternoon and evening. Their names and start times can be changed.
- Assigning an item to a block is optional. The rest sit under Any time.
- When a block ends, its open items join the current block. They aren't marked late.
- Each item offers: done, undo, did it yesterday, and not today.
- The day ends at 03:00 by default, so finishing something after midnight still counts.

**Comparing the two.** The app records which view was in use each day. After a few weeks of each,
History shows the share of planned items completed under both. That's a hint, not proof: weeks differ,
and which one *feels* better counts as much.

**Just one** suggests one item (the current block first) with its first step. Done or "another" moves on.

### Others

- **Week:** weekly targets ("2 of 3, Sat or Sun left") and Coming up.
- **Inbox:** captured items without a date.
- **Items:** add, edit, pause, archive.
- **Goals:** see below.
- **History:** for each item, what was done and when, as "10 of the last 12".

## Goals

A goal has a name and a sentence on why it matters. Items can belong to a goal, and its page shows
the work done towards it. No percentages or target dates in the MVP. An active goal with no linked
items asks for one small next step.

## Streaks

Off by default, switched on per recurring item.

- **Set days:** scheduled days done in a row. Days that aren't scheduled don't matter.
- **Times per week:** weeks in a row that met the target.
- **Since last done** and **one-off:** none.
- Pauses freeze a streak, and logging something late repairs it. The current day or week can't break
  a streak until it's over. "Not today" counts as not done.
- Shown as a small number with the best so far. No points, badges or warnings about losing it.

## Stack

| Part | Choice |
|---|---|
| Server | Kotlin on Java 21, Dropwizard, JDBI, Flyway |
| Database | PostgreSQL, its own container |
| Pages | Server-rendered (kotlinx.html) with htmx; no separate frontend build |
| Tests | JUnit; Testcontainers for the database |
| Memory | Targets: 512 MB container limit for the server, 256 MB for Postgres; measured before deploy |

The schedule and streak rules are plain Kotlin functions with no database or clock inside, so they can
be tested exhaustively. Pages and a later JSON or MCP interface call the same services.

## Data

- `item`: name, kind, block, goal, first step, streak on/off, archived
- `schedule`: an item's rule, with the date it applies from
- `step`: an item's steps, in order
- `completion`: item, the day it counts for, when it was logged
- `skip`: item and day, for "not today"
- `pause`: item, from, until
- `goal`: name, why, state
- `day`: date and the view used
- `settings`: time zone, end of day, blocks

What's due is calculated from these and never stored. IDs are UUIDv7, so an offline app can create
records later.

## Privacy

Items can reveal health information. Data stays on the owner's hardware, item names stay out of logs,
and any AI features use local models only. Development binds to localhost. **Before it's reachable from
any other device: a sign-in, and nightly database backups.**

## Build order

1. Project skeleton, schema, and the schedule and streak rules with tests
2. Capture, Inbox and Items
3. Today: list, blocks, done/undo/yesterday/not today
4. Week, History, streaks
5. Goals and Just one
6. Sign-in, backups, deploy

It can be used locally from step 3, and real use should shape what follows.

## Not in the MVP

Reminders and notifications, natural-language entry, agent access (MCP), native mobile and offline use,
calendars, more than one user.

## Is it working?

- Still opened most days after six weeks.
- After a bad week, coming back is easy.
- Looking after the app takes a couple of minutes a day at most.
