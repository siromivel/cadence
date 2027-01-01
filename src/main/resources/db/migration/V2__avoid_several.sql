-- A weekly item can avoid several others, where schedule.avoid_id held one.
CREATE TABLE schedule_avoid (
    item_id  uuid NOT NULL,
    from_day date NOT NULL,
    avoid_id uuid NOT NULL REFERENCES item ON DELETE CASCADE,
    PRIMARY KEY (item_id, from_day, avoid_id),
    FOREIGN KEY (item_id, from_day) REFERENCES schedule ON DELETE CASCADE,
    CHECK (avoid_id <> item_id)
);

INSERT INTO schedule_avoid
SELECT item_id, from_day, avoid_id FROM schedule WHERE avoid_id IS NOT NULL;

ALTER TABLE schedule DROP COLUMN avoid_id;
