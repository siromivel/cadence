package cadence.db

import cadence.rules.Block
import cadence.rules.DatedRule
import cadence.rules.Goal
import cadence.rules.IntervalUnit
import cadence.rules.Item
import cadence.rules.OneOff
import cadence.rules.Pause
import cadence.rules.PerWeek
import cadence.rules.Rule
import cadence.rules.SetDays
import cadence.rules.Settings
import cadence.rules.SinceLast
import cadence.rules.Size
import cadence.rules.Step
import cadence.rules.View
import java.sql.ResultSet
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import org.jdbi.v3.core.Handle
import org.jdbi.v3.core.Jdbi
import org.jdbi.v3.core.kotlin.KotlinPlugin
import org.jdbi.v3.core.statement.StatementExceptions
import org.jdbi.v3.postgres.PostgresPlugin

/** What an item's form sets. */
data class ItemDraft(
    val name: String,
    val rule: Rule,
    val notes: String = "",
    val firstStep: String = "",
    val block: Block? = null,
    val size: Size? = null,
    val goalId: UUID? = null,
    val streak: Boolean = false,
    val steps: List<String> = emptyList(),
    val lastDone: LocalDate? = null,
    val sorted: Boolean = true,
)

/** Plugins every JDBI instance needs. Errors leave out the values, which can be private. */
fun configureJdbi(jdbi: Jdbi): Jdbi =
    jdbi.installPlugin(KotlinPlugin()).installPlugin(PostgresPlugin()).also {
        it.getConfig(StatementExceptions::class.java).messageRendering =
            StatementExceptions.MessageRendering.NONE
    }

/**
 * Reads and writes the records. One person's whole history is small, so pages load all of it and
 * work out the rest in memory.
 */
class Store(private val jdbi: Jdbi) {
    private fun <T> tx(block: (Handle) -> T): T = jdbi.inTransaction<T, Exception> { block(it) }

    fun settings(): Settings = tx { h ->
        h.createUpdate("INSERT INTO settings (zone) VALUES (:zone) ON CONFLICT DO NOTHING")
            .bind("zone", ZoneId.systemDefault().id)
            .execute()
        h.createQuery("SELECT * FROM settings")
            .map { rs, _ ->
                Settings(
                    ZoneId.of(rs.getString("zone")),
                    rs.time("day_end"),
                    rs.getString("morning_name"),
                    rs.getString("afternoon_name"),
                    rs.time("afternoon_start"),
                    rs.getString("evening_name"),
                    rs.time("evening_start"),
                )
            }
            .one()
    }

    fun saveSettings(s: Settings): Unit = tx { h ->
        h.execute(
            """
            UPDATE settings SET zone = ?, day_end = ?, morning_name = ?, afternoon_name = ?,
                afternoon_start = ?, evening_name = ?, evening_start = ?
            """,
            s.zone.id,
            s.dayEnd,
            s.morningName,
            s.afternoonName,
            s.afternoonStart,
            s.eveningName,
            s.eveningStart,
        )
    }

    fun items(): List<Item> = tx { h ->
        val rules =
            h.byItem(
                """
                SELECT *, ARRAY(SELECT avoid_id FROM schedule_avoid a
                    WHERE a.item_id = s.item_id AND a.from_day = s.from_day) AS avoid
                FROM schedule s ORDER BY from_day
                """
            ) {
                DatedRule(it.day("from_day")!!, it.rule())
            }
        val steps =
            h.byItem("SELECT * FROM step ORDER BY position") {
                Step(it.uuid("id")!!, it.getString("text"), it.day("done_on"))
            }
        val done = h.byItem("SELECT item_id, day FROM completion") { it.day("day")!! }
        val skipped = h.byItem("SELECT item_id, day FROM skip") { it.day("day")!! }
        val pauses =
            h.byItem("SELECT * FROM pause ORDER BY from_day") {
                Pause(it.day("from_day")!!, it.day("until_day"))
            }
        h.createQuery("SELECT * FROM item ORDER BY id")
            .map { rs, _ ->
                val id = rs.uuid("id")!!
                Item(
                    id,
                    rs.getString("name"),
                    rules.getValue(id),
                    rs.day("created_on")!!,
                    rs.day("reviewed_on")!!,
                    rs.day("archived_on"),
                    rs.getBoolean("sorted"),
                    rs.getString("notes"),
                    rs.getString("first_step"),
                    rs.getString("block")?.let(Block::valueOf),
                    rs.getString("size")?.let(Size::valueOf),
                    rs.uuid("goal_id"),
                    rs.getBoolean("streak"),
                    steps[id].orEmpty(),
                    done[id].orEmpty().toSet(),
                    skipped[id].orEmpty().toSet(),
                    pauses[id].orEmpty(),
                )
            }
            .list()
    }

    fun create(draft: ItemDraft, today: LocalDate): UUID = tx { h ->
        val id =
            h.createQuery(
                    """
                    INSERT INTO item (name, sorted, created_on, reviewed_on)
                    VALUES (:name, :sorted, :today, :today) RETURNING id
                    """
                )
                .bind("name", draft.name)
                .bind("sorted", draft.sorted)
                .bind("today", today)
                .mapTo(UUID::class.java)
                .one()
        h.writeFields(id, draft)
        h.writeRule(id, today, draft.rule)
        h.writeSteps(id, emptyList(), draft.steps)
        draft.lastDone?.let { h.complete(id, it) }
        id
    }

    /** Saves the form. A new rule applies from [today]; the days before keep the old one. */
    fun update(item: Item, draft: ItemDraft, today: LocalDate): Unit = tx { h ->
        h.writeFields(item.id, draft)
        h.review(item.id, today)
        if (draft.rule != item.rule) {
            h.writeRule(item.id, maxOf(today, item.rules.last().from), draft.rule)
        }
        h.writeSteps(item.id, item.steps, draft.steps)
        draft.lastDone?.let { h.complete(item.id, it) }
    }

    fun setDoOn(item: Item, today: LocalDate): Unit = tx { h ->
        h.review(item.id, today)
        val rule = (item.rule as OneOff).copy(doOn = today)
        h.writeRule(item.id, maxOf(today, item.rules.last().from), rule)
        // It may have been set aside earlier today.
        h.execute("DELETE FROM skip WHERE item_id = ? AND day = ?", item.id, today)
    }

    fun markReviewed(id: UUID, today: LocalDate): Unit = tx { it.review(id, today) }

    fun complete(id: UUID, day: LocalDate): Unit = tx { it.complete(id, day) }

    fun undo(id: UUID, day: LocalDate): Unit = tx {
        it.execute("DELETE FROM completion WHERE item_id = ? AND day = ?", id, day)
    }

    fun skip(id: UUID, day: LocalDate): Unit = tx {
        it.execute("INSERT INTO skip VALUES (?, ?) ON CONFLICT DO NOTHING", id, day)
    }

    fun unskip(id: UUID, day: LocalDate): Unit = tx {
        it.execute("DELETE FROM skip WHERE item_id = ? AND day = ?", id, day)
    }

    fun setStep(itemId: UUID, stepId: UUID, doneOn: LocalDate?): Unit = tx { h ->
        h.createUpdate("UPDATE step SET done_on = :day WHERE id = :id AND item_id = :item")
            .bind("day", doneOn)
            .bind("id", stepId)
            .bind("item", itemId)
            .execute()
    }

    fun pause(id: UUID, today: LocalDate, until: LocalDate?): Unit = tx { h ->
        h.endPause(id, today)
        h.createUpdate("INSERT INTO pause VALUES (:id, :today, :until)")
            .bind("id", id)
            .bind("today", today)
            .bind("until", until)
            .execute()
    }

    fun resume(id: UUID, today: LocalDate): Unit = tx { it.endPause(id, today) }

    fun archive(id: UUID, on: LocalDate?): Unit = tx { h ->
        h.createUpdate("UPDATE item SET archived_on = :on, sorted = true WHERE id = :id")
            .bind("on", on)
            .bind("id", id)
            .execute()
    }

    /** Deletes an archived item and its history. */
    fun delete(id: UUID): Unit = tx {
        it.execute("DELETE FROM item WHERE id = ? AND archived_on IS NOT NULL", id)
    }

    fun goals(): List<Goal> = tx { h ->
        h.createQuery("SELECT * FROM goal ORDER BY active DESC, id")
            .map { rs, _ ->
                Goal(
                    rs.uuid("id")!!,
                    rs.getString("name"),
                    rs.getString("why"),
                    rs.getBoolean("active"),
                )
            }
            .list()
    }

    fun createGoal(name: String, why: String): UUID = tx { h ->
        h.createQuery("INSERT INTO goal (name, why) VALUES (:name, :why) RETURNING id")
            .bind("name", name)
            .bind("why", why)
            .mapTo(UUID::class.java)
            .one()
    }

    fun saveGoal(goal: Goal): Unit = tx {
        it.execute(
            "UPDATE goal SET name = ?, why = ?, active = ? WHERE id = ?",
            goal.name,
            goal.why,
            goal.active,
            goal.id,
        )
    }

    fun views(): Map<LocalDate, View> = tx { h ->
        h.createQuery("SELECT * FROM day_view")
            .map { rs, _ -> rs.day("day")!! to View.valueOf(rs.getString("view")) }
            .list()
            .toMap()
    }

    fun setView(day: LocalDate, view: View): Unit = tx {
        it.execute(
            "INSERT INTO day_view VALUES (?, ?) ON CONFLICT (day) DO UPDATE SET view = EXCLUDED.view",
            day,
            view.name,
        )
    }
}

private fun Handle.review(id: UUID, today: LocalDate) {
    execute("UPDATE item SET reviewed_on = ?, sorted = true WHERE id = ?", today, id)
}

private fun Handle.complete(id: UUID, day: LocalDate) {
    execute("INSERT INTO completion (item_id, day) VALUES (?, ?) ON CONFLICT DO NOTHING", id, day)
    execute("DELETE FROM skip WHERE item_id = ? AND day = ?", id, day)
}

private fun Handle.endPause(id: UUID, today: LocalDate) {
    execute("DELETE FROM pause WHERE item_id = ? AND from_day >= ?", id, today)
    execute(
        "UPDATE pause SET until_day = ? WHERE item_id = ? AND (until_day IS NULL OR until_day > ?)",
        today,
        id,
        today,
    )
}

private fun Handle.writeFields(id: UUID, d: ItemDraft) {
    createUpdate(
            """
            UPDATE item SET name = :name, notes = :notes, first_step = :firstStep, block = :block,
                size = :size, goal_id = :goal, streak = :streak
            WHERE id = :id
            """
        )
        .bind("name", d.name)
        .bind("notes", d.notes)
        .bind("firstStep", d.firstStep)
        .bind("block", d.block?.name)
        .bind("size", d.size?.name)
        .bind("goal", d.goalId)
        .bind("streak", d.streak)
        .bind("id", id)
        .execute()
}

private fun Handle.writeRule(id: UUID, from: LocalDate, rule: Rule) {
    execute("DELETE FROM schedule WHERE item_id = ? AND from_day = ?", id, from)
    createUpdate(
            """
            INSERT INTO schedule (item_id, from_day, kind, weekdays, target, every, unit,
                first_due, do_on, deadline)
            VALUES (:id, :from, :kind, :weekdays, :target, :every, :unit,
                :firstDue, :doOn, :deadline)
            """
        )
        .bind("id", id)
        .bind("from", from)
        .bind("kind", kindOf(rule))
        .bindArray(
            "weekdays",
            Short::class.javaObjectType,
            (rule as? SetDays)?.days?.map { it.value.toShort() },
        )
        .bind("target", (rule as? PerWeek)?.target)
        .bind("every", (rule as? SinceLast)?.every)
        .bind("unit", (rule as? SinceLast)?.unit?.name)
        .bind("firstDue", (rule as? SinceLast)?.firstDue)
        .bind("doOn", (rule as? OneOff)?.doOn)
        .bind("deadline", (rule as? OneOff)?.deadline)
        .execute()
    (rule as? PerWeek)?.avoid?.forEach {
        execute("INSERT INTO schedule_avoid VALUES (?, ?, ?)", id, from, it)
    }
}

/** Replaces the steps, keeping the tick on each one whose text is unchanged. */
private fun Handle.writeSteps(id: UUID, old: List<Step>, texts: List<String>) {
    if (old.map { it.text } == texts) return
    val ticks = old.groupBy({ it.text }, { it.doneOn }).mapValues { it.value.toMutableList() }
    execute("DELETE FROM step WHERE item_id = ?", id)
    texts.forEachIndexed { i, text ->
        createUpdate(
                "INSERT INTO step (item_id, position, text, done_on) VALUES (:id, :i, :text, :done)"
            )
            .bind("id", id)
            .bind("i", i)
            .bind("text", text)
            .bind("done", ticks[text]?.removeFirstOrNull())
            .execute()
    }
}

fun kindOf(rule: Rule): String =
    when (rule) {
        is SetDays -> "SET_DAYS"
        is PerWeek -> "PER_WEEK"
        is SinceLast -> "SINCE_LAST"
        is OneOff -> "ONE_OFF"
    }

private fun ResultSet.rule(): Rule =
    when (val kind = getString("kind")) {
        "SET_DAYS" ->
            SetDays(
                (getArray("weekdays").array as Array<*>)
                    .map { DayOfWeek.of((it as Number).toInt()) }
                    .toSet()
            )
        "PER_WEEK" ->
            PerWeek(
                getInt("target"),
                (getArray("avoid").array as Array<*>).map { it as UUID }.toSet(),
            )
        "SINCE_LAST" ->
            SinceLast(getInt("every"), IntervalUnit.valueOf(getString("unit")), day("first_due")!!)
        "ONE_OFF" -> OneOff(day("do_on"), day("deadline"))
        else -> error("unknown kind $kind")
    }

private fun ResultSet.uuid(column: String): UUID? = getObject(column, UUID::class.java)

private fun ResultSet.day(column: String): LocalDate? = getObject(column, LocalDate::class.java)

private fun ResultSet.time(column: String): LocalTime = getObject(column, LocalTime::class.java)

private fun <T> Handle.byItem(sql: String, read: (ResultSet) -> T): Map<UUID, List<T>> =
    createQuery(sql)
        .map { rs, _ -> rs.uuid("item_id")!! to read(rs) }
        .list()
        .groupBy({ it.first }, { it.second })
