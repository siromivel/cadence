-- What's due is calculated from these tables and never stored (cadence.rules).

CREATE TABLE settings (
    id              boolean PRIMARY KEY DEFAULT true CHECK (id),
    zone            text NOT NULL,
    day_end         time NOT NULL DEFAULT '03:00',
    morning_name    text NOT NULL DEFAULT 'Morning',
    afternoon_name  text NOT NULL DEFAULT 'Afternoon',
    afternoon_start time NOT NULL DEFAULT '12:00',
    evening_name    text NOT NULL DEFAULT 'Evening',
    evening_start   time NOT NULL DEFAULT '17:00',
    CHECK (day_end < afternoon_start AND afternoon_start < evening_start)
);

CREATE TABLE goal (
    id     uuid PRIMARY KEY DEFAULT uuidv7(),
    name   text NOT NULL CHECK (name <> ''),
    why    text NOT NULL DEFAULT '',
    active boolean NOT NULL DEFAULT true
);

CREATE TABLE item (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    name        text NOT NULL CHECK (name <> ''),
    notes       text NOT NULL DEFAULT '',
    first_step  text NOT NULL DEFAULT '',
    block       text CHECK (block IN ('MORNING', 'AFTERNOON', 'EVENING')),
    size        text CHECK (size IN ('QUICK', 'HOUR', 'BIG')),
    goal_id     uuid REFERENCES goal,
    streak      boolean NOT NULL DEFAULT false,
    -- False for something just captured that nobody has looked at since.
    sorted      boolean NOT NULL DEFAULT true,
    created_on  date NOT NULL,
    -- When someone last decided what to do with it; the backlog offers the longest-waiting first.
    reviewed_on date NOT NULL,
    archived_on date
);
CREATE INDEX ON item (goal_id);

-- An item's rule from a day on. A change adds a row, so history keeps the rule it was made under.
CREATE TABLE schedule (
    item_id   uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    from_day  date NOT NULL,
    kind      text NOT NULL CHECK (kind IN ('SET_DAYS', 'PER_WEEK', 'SINCE_LAST', 'ONE_OFF')),
    weekdays  smallint[],
    target    smallint CHECK (target BETWEEN 1 AND 7),
    avoid_id  uuid REFERENCES item ON DELETE SET NULL,
    every     smallint CHECK (every BETWEEN 1 AND 999),
    unit      text CHECK (unit IN ('DAYS', 'WEEKS', 'MONTHS')),
    first_due date,
    do_on     date,
    deadline  date,
    PRIMARY KEY (item_id, from_day),
    CHECK (avoid_id <> item_id),
    CHECK (kind <> 'SET_DAYS' OR (cardinality(weekdays) > 0
        AND weekdays <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]) IS TRUE),
    CHECK (kind <> 'PER_WEEK' OR target IS NOT NULL),
    CHECK (kind <> 'SINCE_LAST' OR (every IS NOT NULL AND unit IS NOT NULL AND first_due IS NOT NULL))
);

CREATE TABLE step (
    id       uuid PRIMARY KEY DEFAULT uuidv7(),
    item_id  uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    position integer NOT NULL,
    text     text NOT NULL CHECK (text <> ''),
    -- Only a one-off's steps are ticked; a routine's are a guide.
    done_on  date
);
CREATE INDEX ON step (item_id);

CREATE TABLE completion (
    item_id   uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    day       date NOT NULL,
    logged_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (item_id, day)
);

-- "Not today".
CREATE TABLE skip (
    item_id uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    day     date NOT NULL,
    PRIMARY KEY (item_id, day)
);

-- until_day is the first day back; null while it's open-ended.
CREATE TABLE pause (
    item_id   uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    from_day  date NOT NULL,
    until_day date CHECK (until_day > from_day),
    PRIMARY KEY (item_id, from_day)
);

-- Which way Today was shown, to compare the two.
CREATE TABLE day_view (
    day  date PRIMARY KEY,
    view text NOT NULL CHECK (view IN ('LIST', 'BLOCKS'))
);
