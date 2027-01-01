package cadence.rules

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** When an item comes up. Each kind treats a missed day differently. */
sealed interface Rule

/** On these weekdays. A missed day is gone. */
data class SetDays(val days: Set<DayOfWeek>) : Rule

/** Some number of days a week, preferably not the ones with any of [avoid] on them. */
data class PerWeek(val target: Int, val avoid: Set<UUID> = emptySet()) : Rule

/** An interval after it was last done, or on [firstDue] if it never was. */
data class SinceLast(val every: Int, val unit: IntervalUnit, val firstDue: LocalDate) : Rule

/** Once. With neither date, it waits in the backlog. */
data class OneOff(val doOn: LocalDate? = null, val deadline: LocalDate? = null) : Rule

enum class IntervalUnit {
    DAYS,
    WEEKS,
    MONTHS;

    fun after(day: LocalDate, count: Int): LocalDate =
        when (this) {
            DAYS -> day.plusDays(count.toLong())
            WEEKS -> day.plusWeeks(count.toLong())
            MONTHS -> day.plusMonths(count.toLong())
        }
}

enum class Block {
    MORNING,
    AFTERNOON,
    EVENING,
}

enum class Size {
    QUICK,
    HOUR,
    BIG,
}

enum class View {
    LIST,
    BLOCKS,
}

data class DatedRule(val from: LocalDate, val rule: Rule)

/** Paused from [from] up to, not including, [until]; open-ended while [until] is null. */
data class Pause(val from: LocalDate, val until: LocalDate?) {
    operator fun contains(day: LocalDate) = day >= from && (until == null || day < until)
}

data class Step(val id: UUID, val text: String, val doneOn: LocalDate?)

data class Goal(val id: UUID, val name: String, val why: String, val active: Boolean)

/** An item with everything ever recorded about it. [rules] is oldest first and never empty. */
data class Item(
    val id: UUID,
    val name: String,
    val rules: List<DatedRule>,
    val createdOn: LocalDate,
    val reviewedOn: LocalDate = createdOn,
    val archivedOn: LocalDate? = null,
    val sorted: Boolean = true,
    val notes: String = "",
    val firstStep: String = "",
    val block: Block? = null,
    val size: Size? = null,
    val goalId: UUID? = null,
    val streak: Boolean = false,
    val steps: List<Step> = emptyList(),
    val done: Set<LocalDate> = emptySet(),
    val skipped: Set<LocalDate> = emptySet(),
    val pauses: List<Pause> = emptyList(),
) {
    /** The rule in force now. */
    val rule: Rule
        get() = rules.last().rule

    fun ruleOn(day: LocalDate): Rule? = rules.lastOrNull { it.from <= day }?.rule

    fun pausedOn(day: LocalDate) = pauses.any { day in it }

    fun archivedBy(day: LocalDate) = archivedOn != null && archivedOn <= day

    /** What to do to get going: a project's next step, or the item's own first step. */
    fun nextStep(): String? =
        steps.firstOrNull { rule is OneOff && it.doneOn == null }?.text
            ?: firstStep.ifEmpty { null }
}

data class Settings(
    val zone: ZoneId,
    val dayEnd: LocalTime = LocalTime.of(3, 0),
    val morningName: String = "Morning",
    val afternoonName: String = "Afternoon",
    val afternoonStart: LocalTime = LocalTime.NOON,
    val eveningName: String = "Evening",
    val eveningStart: LocalTime = LocalTime.of(17, 0),
) {
    fun nameOf(block: Block) =
        when (block) {
            Block.MORNING -> morningName
            Block.AFTERNOON -> afternoonName
            Block.EVENING -> eveningName
        }
}
