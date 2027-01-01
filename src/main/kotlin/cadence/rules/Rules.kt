package cadence.rules

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/** How long an undone one-off stays on Today before it goes back to the backlog. */
const val ONE_OFF_DAYS = 7L

/** How far ahead Coming up looks. */
const val COMING_UP_DAYS = 14L

/** How long a backlog item waits before the app asks about it again. */
const val REVIEW_DAYS = 14L

/** The day [now] belongs to and the block it's in: late evening lasts until the day ends. */
fun moment(now: Instant, settings: Settings): Pair<LocalDate, Block> {
    val local = now.atZone(settings.zone).toLocalDateTime()
    val time = local.toLocalTime()
    return when {
        time < settings.dayEnd -> local.toLocalDate().minusDays(1) to Block.EVENING
        time < settings.afternoonStart -> local.toLocalDate() to Block.MORNING
        time < settings.eveningStart -> local.toLocalDate() to Block.AFTERNOON
        else -> local.toLocalDate() to Block.EVENING
    }
}

fun weekStart(day: LocalDate): LocalDate =
    day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

/** The seven days of the week [day] is in, Monday first. */
fun weekOf(day: LocalDate): List<LocalDate> =
    weekStart(day).let { m -> List(7) { m.plusDays(it.toLong()) } }

/** A weekly item's week: what's done, and the days left that suit it. */
data class WeekProgress(val done: Int, val target: Int, val daysLeft: List<LocalDate>) {
    val remaining
        get() = (target - done).coerceAtLeast(0)
}

/** What's due and where things stand, worked out from every item's record. */
class Planner(val items: List<Item>) {
    private val byId = items.associateBy { it.id }

    fun isOpen(item: Item, day: LocalDate): Boolean =
        day !in item.done && day !in item.skipped && isOffered(item, day)

    fun isDone(item: Item, day: LocalDate): Boolean = day in item.done

    private fun isOffered(item: Item, day: LocalDate): Boolean {
        if (item.archivedBy(day) || item.pausedOn(day)) return false
        return when (val rule = item.ruleOn(day) ?: return false) {
            is SetDays -> day.dayOfWeek in rule.days
            is PerWeek ->
                weekProgress(item, rule, day).let { it.remaining > 0 && day in it.daysLeft }
            is SinceLast -> dueOn(item, rule, day) <= day
            is OneOff -> isOneOffOnToday(item, rule, day)
        }
    }

    /**
     * [day]'s view of its week. The days left are the good ones, or all of them once there are too
     * few good ones to reach the target.
     */
    fun weekProgress(item: Item, rule: PerWeek, day: LocalDate): WeekProgress {
        val week = weekOf(day)
        val done = week.count { it in item.done }
        val possible = week.filter {
            it >= day && it !in item.done && it !in item.skipped && !item.pausedOn(it)
        }
        val good = possible.filter { rule.avoid.none { other -> isTaken(other, it) } }
        val remaining = rule.target - done
        return WeekProgress(done, rule.target, if (good.size >= remaining) good else possible)
    }

    /**
     * Whether the item to avoid is done on [day], or scheduled for it. One with a weekly target has
     * no days of its own, so it only takes the days it's done on.
     */
    private fun isTaken(avoid: UUID, day: LocalDate): Boolean {
        val other = byId[avoid] ?: return false
        if (day in other.done) return true
        if (other.archivedBy(day) || other.pausedOn(day) || day in other.skipped) return false
        return (other.ruleOn(day) as? SetDays)?.days?.contains(day.dayOfWeek) == true
    }

    /** When it's next due, as known on [asOf]. */
    fun dueOn(item: Item, rule: SinceLast, asOf: LocalDate): LocalDate =
        item.done.filter { it <= asOf }.maxOrNull()?.let { rule.unit.after(it, rule.every) }
            ?: rule.firstDue

    private fun isOneOffOnToday(item: Item, rule: OneOff, day: LocalDate): Boolean {
        if (item.done.isNotEmpty()) return false
        val start = listOfNotNull(rule.doOn, rule.deadline).minOrNull() ?: return false
        return start <= day && !hasReturned(item, day)
    }

    /**
     * Whether its turn on Today ran out. Ticking a step starts the count again, and a deadline
     * keeps it on Today.
     */
    fun hasReturned(item: Item, day: LocalDate): Boolean {
        val rule = item.rule as? OneOff ?: return false
        if (rule.doOn == null || rule.deadline != null) return false
        val lastTouched = (item.steps.mapNotNull { it.doneOn } + rule.doOn).max()
        return day >= lastTouched.plusDays(ONE_OFF_DAYS)
    }

    /** Waiting one-offs: no day chosen, or their turn on Today ran out. Longest-waiting first. */
    fun backlog(day: LocalDate): List<Item> =
        items
            .filter { item ->
                val rule = item.rule as? OneOff
                rule != null &&
                    item.done.isEmpty() &&
                    !item.archivedBy(day) &&
                    !item.pausedOn(day) &&
                    (hasReturned(item, day) ||
                        rule.doOn == null && (rule.deadline == null || rule.deadline > day))
            }
            .sortedWith(compareBy({ it.reviewedOn }, { it.createdOn }, { it.name }))

    /** Backlog items nobody has looked at for a while. */
    fun worthALook(day: LocalDate): List<Item> =
        backlog(day).filter { it.reviewedOn <= day.minusDays(REVIEW_DAYS) }

    /** What arrives in the next two weeks, other than routines, by date. */
    fun comingUp(day: LocalDate): List<Pair<LocalDate, Item>> =
        items
            .filter { !it.archivedBy(day) && !it.pausedOn(day) }
            .mapNotNull { item ->
                val date =
                    when (val rule = item.rule) {
                        is SinceLast -> dueOn(item, rule, day)
                        is OneOff ->
                            if (item.done.isNotEmpty()) null
                            else
                                listOfNotNull(rule.doOn, rule.deadline)
                                    .filter { it > day }
                                    .minOrNull()
                        else -> null
                    }
                date?.let { it to item }
            }
            .filter { (date, _) -> date > day && date <= day.plusDays(COMING_UP_DAYS) }
            .sortedWith(compareBy({ it.first }, { it.second.name }))
}

data class Streak(val current: Int, val best: Int)

/** How the last few chances went, oldest first: days for set days, weeks for weekly targets. */
fun chances(item: Item, today: LocalDate): List<Boolean> =
    when (item.rule) {
        is SetDays -> dayChances(item, today)
        is PerWeek -> weekChances(item, today)
        else -> emptyList()
    }

/** Null for the kinds that don't have one. */
fun streak(item: Item, today: LocalDate): Streak? {
    if (item.rule !is SetDays && item.rule !is PerWeek) return null
    var run = 0
    var best = 0
    for (kept in chances(item, today)) {
        run = if (kept) run + 1 else 0
        best = maxOf(best, run)
    }
    return Streak(run, best)
}

/** The day the item became the kind it is now; what came before counts for nothing. */
private fun kindSince(item: Item): LocalDate =
    item.rules.takeLastWhile { it.rule::class == item.rule::class }.first().from

private fun dayChances(item: Item, today: LocalDate): List<Boolean> =
    days(kindSince(item), today)
        .filter { day -> (item.ruleOn(day) as? SetDays)?.days?.contains(day.dayOfWeek) == true }
        .filter { !item.pausedOn(it) }
        // Today isn't over, so it only counts once it's done.
        .filter { it != today || it in item.done }
        .map { it in item.done }
        .toList()

private fun weekChances(item: Item, today: LocalDate): List<Boolean> {
    val since = kindSince(item)
    return days(weekStart(since), today)
        .filter { it.dayOfWeek == DayOfWeek.MONDAY }
        .mapNotNull { monday ->
            val week = weekOf(monday)
            val rule = item.ruleOn(minOf(week.last(), today)) as PerWeek
            val met = week.count { it in item.done } >= rule.target
            // A week that isn't over, began before the item did, or had a pause can't break it.
            val excused = week.last() >= today || monday < since || week.any(item::pausedOn)
            if (met) true else if (excused) null else false
        }
        .toList()
}

private fun days(from: LocalDate, to: LocalDate): Sequence<LocalDate> =
    generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }

/** Set-day items planned and done on the days Today was shown one way. */
data class ViewResult(val days: Int, val planned: Int, val done: Int)

/**
 * Compares the two ways of showing Today on finished days, by the set-day items: their plan for a
 * past day can be worked out exactly.
 */
fun compareViews(
    items: List<Item>,
    views: Map<LocalDate, View>,
    today: LocalDate,
): Map<View, ViewResult> =
    views.entries
        .filter { it.key < today }
        .groupBy({ it.value }, { it.key })
        .mapValues { (_, days) ->
            val planned = days.flatMap { day ->
                items
                    .filter { !it.archivedBy(day) && !it.pausedOn(day) }
                    .filter {
                        (it.ruleOn(day) as? SetDays)?.days?.contains(day.dayOfWeek) == true
                    }
                    .map { day in it.done }
            }
            ViewResult(days.size, planned.size, planned.count { it })
        }
