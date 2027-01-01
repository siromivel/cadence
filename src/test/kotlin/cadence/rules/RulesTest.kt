package cadence.rules

import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** January 2027: the 1st is a Friday, and Mondays are the 4th, 11th, 18th and 25th. */
private fun jan(day: Int): LocalDate = LocalDate.of(2027, 1, 1).plusDays(day - 1L)

private val MWF = SetDays(setOf(MONDAY, WEDNESDAY, FRIDAY))

private fun item(rule: Rule, from: Int = 4, done: Set<Int> = emptySet()) =
    Item(
        UUID.randomUUID(),
        "item",
        listOf(DatedRule(jan(from), rule)),
        createdOn = jan(from),
        done = done.map(::jan).toSet(),
    )

/** The January days from [range] on which [item] is open. */
private fun openDays(item: Item, range: IntRange, vararg others: Item) =
    Planner(listOf(item, *others)).let { p -> range.filter { p.isOpen(item, jan(it)) } }

class MomentTest {
    private val settings = Settings(ZoneId.of("America/New_York"))

    private fun at(time: String) = moment(Instant.parse("${time}-05:00"), settings)

    @Test
    fun `a day lasts until its end, not midnight`() {
        assertEquals(jan(5) to Block.EVENING, at("2027-01-06T02:59:59"))
        assertEquals(jan(6) to Block.MORNING, at("2027-01-06T03:00:00"))
    }

    @Test
    fun `blocks start on time`() {
        assertEquals(jan(6) to Block.MORNING, at("2027-01-06T11:59:59"))
        assertEquals(jan(6) to Block.AFTERNOON, at("2027-01-06T12:00:00"))
        assertEquals(jan(6) to Block.EVENING, at("2027-01-06T17:00:00"))
    }
}

class DueTest {
    @Test
    fun `set days come up on their days and a missed one doesn't carry over`() {
        assertEquals(listOf(4, 6, 8, 11), openDays(item(MWF), 4..12))
    }

    @Test
    fun `nothing is open before the item exists, while paused, skipped or archived`() {
        val item = item(MWF, from = 6)
        assertEquals(listOf(6, 8, 11), openDays(item, 1..12))
        assertEquals(
            listOf(11),
            openDays(item.copy(pauses = listOf(Pause(jan(6), jan(11)))), 1..12),
        )
        assertEquals(listOf(6), openDays(item.copy(pauses = listOf(Pause(jan(8), null))), 1..12))
        assertEquals(listOf(6, 11), openDays(item.copy(skipped = setOf(jan(8))), 1..12))
        assertEquals(listOf(6), openDays(item.copy(archivedOn = jan(8)), 1..12))
    }

    @Test
    fun `a changed schedule applies from its day`() {
        val item =
            item(MWF).let {
                it.copy(rules = it.rules + DatedRule(jan(8), SetDays(setOf(SATURDAY))))
            }
        assertEquals(listOf(4, 6, 9), openDays(item, 4..12))
    }

    @Test
    fun `a weekly item avoids the other item's days`() {
        val lift = item(MWF)
        assertEquals(listOf(5, 7, 9, 10), openDays(item(PerWeek(2, setOf(lift.id))), 4..10, lift))
    }

    @Test
    fun `a weekly item stops once the target is met and starts again on Monday`() {
        assertEquals(listOf(11), openDays(item(PerWeek(3), done = setOf(4, 5, 6)), 4..11))
    }

    @Test
    fun `a weekly item is offered on any day once the good ones can't reach the target`() {
        val lift = item(MWF)
        // Nothing done by Friday: three days left for three sessions, so Friday counts too.
        assertEquals(
            listOf(5, 7, 8, 9, 10),
            openDays(item(PerWeek(3, setOf(lift.id))), 4..10, lift),
        )
    }

    @Test
    fun `lifting on another day takes that day, and a skipped lift frees its own`() {
        val lift = item(MWF, done = setOf(5)).copy(skipped = setOf(jan(6)))
        assertEquals(listOf(6, 7, 9, 10), openDays(item(PerWeek(2, setOf(lift.id))), 4..10, lift))
    }

    @Test
    fun `a weekly item can avoid several others`() {
        val lift = item(MWF)
        val climb = item(SetDays(setOf(SATURDAY)))
        val avoid = setOf(lift.id, climb.id)
        assertEquals(listOf(5, 7, 10), openDays(item(PerWeek(1, avoid)), 4..10, lift, climb))
        // Three sessions don't fit after Tuesday, so from then on any day will do.
        val three = item(PerWeek(3, avoid))
        assertEquals(listOf(5, 6, 7, 8, 9, 10), openDays(three, 4..10, lift, climb))
    }

    @Test
    fun `an interval counts from when it was last done, and stays until it's done again`() {
        val filter = SinceLast(1, IntervalUnit.WEEKS, jan(6))
        assertEquals(listOf(6, 7, 8), openDays(item(filter), 4..8))
        assertEquals(listOf(6, 7, 15, 16), openDays(item(filter, done = setOf(8)), 4..16))
    }

    @Test
    fun `months keep to the end of the month`() {
        assertEquals(LocalDate.of(2027, 2, 28), IntervalUnit.MONTHS.after(jan(31), 1))
    }
}

class OneOffTest {
    private fun backlogDays(item: Item, range: IntRange) = range.filter {
        item in Planner(listOf(item)).backlog(jan(it))
    }

    @Test
    fun `it waits in the backlog without a day`() {
        val item = item(OneOff())
        assertEquals(emptyList<Int>(), openDays(item, 4..20))
        assertEquals((4..20).toList(), backlogDays(item, 4..20))
    }

    @Test
    fun `it stays on Today for a week and then returns to the backlog`() {
        val item = item(OneOff(doOn = jan(5)))
        assertEquals((5..11).toList(), openDays(item, 4..20))
        assertEquals((12..20).toList(), backlogDays(item, 4..20))
    }

    @Test
    fun `ticking a step keeps it on Today for another week`() {
        val item =
            item(OneOff(doOn = jan(5))).copy(steps = listOf(Step(UUID.randomUUID(), "a", jan(10))))
        assertEquals((5..16).toList(), openDays(item, 4..20))
    }

    @Test
    fun `a deadline brings it to Today and keeps it there`() {
        val item = item(OneOff(deadline = jan(8)))
        assertEquals((8..30).toList(), openDays(item, 4..30))
        assertEquals((4..7).toList(), backlogDays(item, 4..30))
    }

    @Test
    fun `once done it's gone from everywhere`() {
        val item = item(OneOff(doOn = jan(5)), done = setOf(6))
        assertEquals(emptyList<Int>(), openDays(item, 4..20))
        assertEquals(emptyList<Int>(), backlogDays(item, 4..20))
    }

    @Test
    fun `the backlog offers the longest-waiting first and asks again after two weeks`() {
        val old = item(OneOff())
        val new = item(OneOff(), from = 10)
        val planner = Planner(listOf(new, old))
        assertEquals(listOf(old, new), planner.backlog(jan(18)))
        assertEquals(listOf(old), planner.worthALook(jan(18)))
        assertEquals(emptyList<Item>(), planner.worthALook(jan(17)))
    }

    @Test
    fun `coming up looks two weeks ahead`() {
        val soon = item(SinceLast(6, IntervalUnit.MONTHS, jan(18)))
        val later = item(OneOff(doOn = jan(19)))
        val deadline = item(OneOff(deadline = jan(5)))
        val planner = Planner(listOf(soon, later, deadline))
        assertEquals(listOf(jan(5) to deadline, jan(18) to soon), planner.comingUp(jan(4)))
    }

    @Test
    fun `its next step is the first one not done`() {
        val steps = listOf(Step(UUID.randomUUID(), "a", jan(4)), Step(UUID.randomUUID(), "b", null))
        assertEquals("b", item(OneOff()).copy(steps = steps, firstStep = "z").nextStep())
        assertEquals("z", item(MWF).copy(steps = steps, firstStep = "z").nextStep())
        assertNull(item(MWF).nextStep())
    }
}

class StreakTest {
    private fun streakOn(day: Int, item: Item) = streak(item, jan(day))

    @Test
    fun `days off don't break it and a missed day does`() {
        assertEquals(Streak(3, 3), streakOn(10, item(MWF, done = setOf(4, 6, 8))))
        assertEquals(Streak(1, 2), streakOn(11, item(MWF, done = setOf(4, 6, 11))))
    }

    @Test
    fun `today can't break it until it's over`() {
        val item = item(MWF, done = setOf(4, 6))
        assertEquals(Streak(2, 2), streakOn(8, item))
        assertEquals(Streak(0, 2), streakOn(9, item))
    }

    @Test
    fun `logging late repairs it`() {
        assertEquals(Streak(0, 1), streakOn(7, item(MWF, done = setOf(4))))
        assertEquals(Streak(2, 2), streakOn(7, item(MWF, done = setOf(4, 6))))
    }

    @Test
    fun `a pause freezes it and not today breaks it`() {
        val item = item(MWF, done = setOf(4, 11))
        assertEquals(Streak(2, 2), streakOn(12, item.copy(pauses = listOf(Pause(jan(5), jan(9))))))
        assertEquals(Streak(1, 1), streakOn(12, item.copy(skipped = setOf(jan(6), jan(8)))))
    }

    @Test
    fun `weeks count when the target is met`() {
        val item = item(PerWeek(2), done = setOf(4, 5, 11, 12, 13))
        assertEquals(Streak(2, 2), streakOn(18, item))
        assertEquals(Streak(2, 2), streakOn(24, item))
        assertEquals(Streak(0, 2), streakOn(25, item))
    }

    @Test
    fun `a part week or a week with a pause can't break it`() {
        assertEquals(Streak(1, 1), streakOn(18, item(PerWeek(2), from = 8, done = setOf(11, 12))))
        val item = item(PerWeek(1), done = setOf(4, 18))
        assertEquals(
            Streak(2, 2),
            streakOn(19, item.copy(pauses = listOf(Pause(jan(13), jan(15))))),
        )
    }

    @Test
    fun `changing the days keeps it and changing the kind starts it over`() {
        val item = item(MWF, done = setOf(4, 6, 9))
        val moved = item.copy(rules = item.rules + DatedRule(jan(8), SetDays(setOf(SATURDAY))))
        assertEquals(Streak(3, 3), streakOn(10, moved))
        val weekly = item.copy(rules = item.rules + DatedRule(jan(7), PerWeek(1)))
        assertEquals(Streak(1, 1), streakOn(10, weekly))
    }

    @Test
    fun `filters and one-offs have none`() {
        assertNull(streakOn(5, item(OneOff())))
        assertNull(streakOn(5, item(SinceLast(1, IntervalUnit.DAYS, jan(4)))))
    }
}

class CompareViewsTest {
    @Test
    fun `only finished days and planned set days count`() {
        val items = listOf(item(MWF, done = setOf(4, 5)), item(PerWeek(1)))
        val views = mapOf(4 to View.LIST, 5 to View.LIST, 6 to View.BLOCKS, 8 to View.BLOCKS)
        val result = compareViews(items, views.mapKeys { jan(it.key) }, jan(8))
        assertEquals(ViewResult(2, 1, 1), result[View.LIST])
        assertEquals(ViewResult(1, 1, 0), result[View.BLOCKS])
        assertTrue(result.size == 2)
        assertFalse(compareViews(items, emptyMap(), jan(8)).any())
    }
}
