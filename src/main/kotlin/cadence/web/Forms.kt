package cadence.web

import cadence.db.ItemDraft
import cadence.db.kindOf
import cadence.rules.Block
import cadence.rules.IntervalUnit
import cadence.rules.Item
import cadence.rules.OneOff
import cadence.rules.PerWeek
import cadence.rules.Rule
import cadence.rules.SetDays
import cadence.rules.SinceLast
import cadence.rules.Size
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID

private val EVERY_DAY = SetDays(DayOfWeek.entries.toSet())

/** Something the person can put right; the message is shown to them. */
class UserError(message: String) : RuntimeException(message)

/** A form's fields as strings, whether submitted or filled in from what's saved. */
class Fields(private val values: Map<String, List<String>>) {
    operator fun get(name: String): String = values[name]?.firstOrNull()?.trim().orEmpty()

    fun all(name: String): List<String> = values[name].orEmpty()

    fun required(name: String, message: String): String =
        get(name).ifEmpty { throw UserError(message) }

    fun date(name: String): LocalDate? =
        get(name)
            .ifEmpty { null }
            ?.let {
                try {
                    LocalDate.parse(it)
                } catch (_: DateTimeException) {
                    throw UserError("That date isn't one I can read.")
                }
            }

    fun number(name: String, range: IntRange, message: String): Int =
        get(name).toIntOrNull()?.takeIf { it in range } ?: throw UserError(message)

    fun uuid(name: String): UUID? = get(name).ifEmpty { null }?.let(::parseId)

    inline fun <reified E : Enum<E>> choice(name: String): E? =
        get(name)
            .ifEmpty { null }
            ?.let { value ->
                enumValues<E>().find { it.name == value } ?: throw UserError("Unknown $name.")
            }
}

fun parseId(text: String): UUID =
    try {
        UUID.fromString(text)
    } catch (_: IllegalArgumentException) {
        throw UserError("That doesn't exist.")
    }

fun fieldsOf(item: Item): Fields {
    val rule = item.rule
    val values =
        mutableMapOf(
            "name" to item.name,
            // "Every day" is its own choice in the form, and all seven set days underneath.
            "kind" to if (rule == EVERY_DAY) "DAILY" else kindOf(rule),
            "notes" to item.notes,
            "firstStep" to item.firstStep,
            "block" to item.block?.name.orEmpty(),
            "size" to item.size?.name.orEmpty(),
            "goal" to item.goalId?.toString().orEmpty(),
            "streak" to if (item.streak) "on" else "",
            "steps" to item.steps.joinToString("\n") { it.text },
        )
    when (rule) {
        is SetDays -> {}
        is PerWeek -> {
            values["target"] = rule.target.toString()
        }
        is SinceLast -> {
            values["every"] = rule.every.toString()
            values["unit"] = rule.unit.name
            values["firstDue"] = rule.firstDue.toString()
        }
        is OneOff -> {
            values["doOn"] = rule.doOn?.toString().orEmpty()
            values["deadline"] = rule.deadline?.toString().orEmpty()
        }
    }
    val days = (rule as? SetDays)?.days.orEmpty().map { it.value.toString() }
    val avoid = (rule as? PerWeek)?.avoid.orEmpty().map { it.toString() }
    return Fields(values.mapValues { listOf(it.value) } + ("weekdays" to days) + ("avoid" to avoid))
}

/** Reads the item form. [old] is the item being edited. */
fun readDraft(f: Fields, old: Item?, today: LocalDate): ItemDraft {
    val name = f.required("name", "It needs a name.")
    val lastDone = f.date("lastDone").takeIf { f["kind"] == "SINCE_LAST" }
    if (lastDone != null && lastDone > today) throw UserError("Last done can't be in the future.")
    val rule: Rule =
        when (f["kind"]) {
            "DAILY" -> EVERY_DAY
            "SET_DAYS" -> {
                val days = f.all("weekdays").mapNotNull { it.toIntOrNull() }.filter { it in 1..7 }
                if (days.isEmpty()) throw UserError("Pick at least one day.")
                SetDays(days.map(DayOfWeek::of).toSet())
            }
            "PER_WEEK" ->
                PerWeek(
                    f.number("target", 1..7, "Times per week is a number from 1 to 7."),
                    f.all("avoid").map(::parseId).toSet() - setOfNotNull(old?.id),
                )
            "SINCE_LAST" ->
                SinceLast(
                    f.number("every", 1..999, "The interval is a number from 1 to 999."),
                    f.choice<IntervalUnit>("unit") ?: IntervalUnit.MONTHS,
                    f.date("firstDue") ?: (old?.rule as? SinceLast)?.firstDue ?: today,
                )
            "ONE_OFF" -> OneOff(f.date("doOn"), f.date("deadline"))
            else -> throw UserError("Pick how often it comes up.")
        }
    if (old != null && old.rule !is OneOff && rule is OneOff) {
        throw UserError("A repeating item can't become a one-off. Archive it and add a new one.")
    }
    return ItemDraft(
        name,
        rule,
        f["notes"],
        f["firstStep"],
        f.choice<Block>("block"),
        f.choice<Size>("size"),
        f.uuid("goal"),
        f["streak"] == "on",
        f["steps"].lines().map { it.trim() }.filter { it.isNotEmpty() },
        lastDone,
    )
}
