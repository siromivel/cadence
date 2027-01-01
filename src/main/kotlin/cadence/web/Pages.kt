package cadence.web

import cadence.rules.Block
import cadence.rules.Goal
import cadence.rules.Item
import cadence.rules.OneOff
import cadence.rules.PerWeek
import cadence.rules.Planner
import cadence.rules.SetDays
import cadence.rules.SinceLast
import cadence.rules.Size
import cadence.rules.View
import cadence.rules.chances
import cadence.rules.compareViews
import cadence.rules.streak
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.UL
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.hiddenInput
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.li
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.select
import kotlinx.html.small
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.textArea
import kotlinx.html.ul

private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val FULL_DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)
private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

private val SIZES =
    mapOf(Size.QUICK to "Quick", Size.HOUR to "About an hour", Size.BIG to "Half a day or more")

private fun short(day: DayOfWeek) = day.getDisplayName(TextStyle.SHORT, Locale.US)

private fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

private fun inDays(from: LocalDate, to: LocalDate): String =
    when (val n = to.toEpochDay() - from.toEpochDay()) {
        1L -> "tomorrow"
        else -> "in $n days"
    }

/** "Mon, Wed, Fri", "3 times a week", "every 6 months", or a one-off's dates. */
fun describe(item: Item): String =
    when (val rule = item.rule) {
        is SetDays ->
            if (rule.days.size == 7) "Every day"
            else rule.days.sorted().joinToString(", ", transform = ::short)
        is PerWeek -> if (rule.target == 1) "Once a week" else "${rule.target} times a week"
        is SinceLast -> {
            val unit = rule.unit.name.lowercase()
            if (rule.every == 1) "Every ${unit.dropLast(1)}" else "Every ${rule.every} $unit"
        }
        is OneOff ->
            listOfNotNull(
                    item.size?.let(SIZES::get),
                    rule.doOn?.let { "For ${it.format(DAY)}" },
                    rule.deadline?.let { "Deadline ${it.format(DAY)}" },
                )
                .joinToString(" · ")
                .ifEmpty { "One-off" }
    }

// Today

private fun FlowContent.check(item: Item, day: LocalDate, back: String, done: Boolean) {
    form("/items/${item.id}/${if (done) "undo" else "done"}", method = FormMethod.post) {
        hiddenInput(name = "back") { value = back }
        hiddenInput(name = "day") { value = day.toString() }
        button(type = ButtonType.submit, classes = if (done) "check checked" else "check") {
            attributes["aria-label"] = if (done) "Undo ${item.name}" else "Mark ${item.name} done"
        }
    }
}

private fun UL.openRow(c: Snapshot, planner: Planner, item: Item) {
    li("row") {
        check(item, c.today, "/", done = false)
        div("what") {
            a("/items/${item.id}") { +item.name }
            val rule = item.rule
            val facts =
                listOfNotNull(
                    item.nextStep()?.let { if (rule is OneOff) "Next: $it" else "Start: $it" },
                    (rule as? PerWeek)?.let {
                        planner.weekProgress(item, it, c.today).let { w ->
                            "${w.done} of ${w.target} this week"
                        }
                    },
                    (rule as? PerWeek)
                        ?.let { r ->
                            c.items.filter { it.id in r.avoid && planner.isOpen(it, c.today) }
                        }
                        ?.takeIf { it.isNotEmpty() }
                        ?.let {
                            "Better on a day without " + it.joinToString(" or ") { o -> o.name }
                        },
                    (rule as? OneOff)?.deadline?.let { "Deadline ${it.format(DAY)}" },
                    streakText(item, c.today),
                )
            if (facts.isNotEmpty()) small { +facts.joinToString(" · ") }
        }
        details("more") {
            summary {
                attributes["aria-label"] = "More for ${item.name}"
                +"⋯"
            }
            div {
                action("/items/${item.id}/skip", "Not today", "/")
                val yesterday = c.today.minusDays(1)
                if (yesterday !in item.done) {
                    action(
                        "/items/${item.id}/done",
                        "Did it yesterday",
                        "/",
                        "day" to yesterday.toString(),
                    )
                }
                a("/items/${item.id}/edit") { +"Edit" }
            }
        }
    }
}

private fun streakText(item: Item, today: LocalDate): String? =
    if (!item.streak) null
    else
        streak(item, today)
            ?.takeIf { it.best > 0 }
            ?.let { "${it.current} in a row, best ${it.best}" }

private fun FlowContent.openList(c: Snapshot, planner: Planner, items: List<Item>) {
    if (items.isNotEmpty()) ul("rows") { items.forEach { openRow(c, planner, it) } }
}

/** Open items in the order to do them: this part of the day, then any time, then later parts. */
private fun openInOrder(c: Snapshot, planner: Planner): List<Item> =
    c.items
        .filter { planner.isOpen(it, c.today) }
        .sortedWith(
            compareBy(
                { laneOf(it, c.block)?.let { b -> if (b == c.block) 0 else 2 + b.ordinal } ?: 1 },
                { it.name.lowercase() },
            )
        )

/**
 * The part of the day an open item sits in: what an earlier part left over moves to the current.
 */
private fun laneOf(item: Item, current: Block): Block? = item.block?.let { maxOf(it, current) }

fun todayPage(c: Snapshot, view: View): String =
    page("Today", "/", c.msg) {
        val planner = Planner(c.items)
        val open = openInOrder(c, planner)
        val done = c.items.filter { planner.isDone(it, c.today) }
        div("title") {
            h1 { +c.today.format(FULL_DAY) }
            form("/view", method = FormMethod.post, classes = "switch") {
                attributes["aria-label"] = "How to show today"
                View.entries.forEach { v ->
                    button(type = ButtonType.submit, name = "view") {
                        value = v.name
                        attributes["aria-pressed"] = (v == view).toString()
                        +v.name.lowercase().replaceFirstChar(Char::uppercase)
                    }
                }
            }
        }
        if (open.isEmpty()) {
            p("empty") {
                +if (done.isEmpty()) "Nothing is planned for today."
                else "That's everything for today."
            }
            if (planner.backlog(c.today).isNotEmpty()) {
                p { a("/backlog/pick") { +"Got some time? Pick something from the backlog" } }
            }
            if (c.items.isEmpty()) {
                p { a("/items/new") { +"Add a routine or a task" } }
            }
        } else if (view == View.LIST) {
            openList(c, planner, open.sortedBy { it.block?.ordinal ?: Block.entries.size })
        } else {
            val lanes = open.groupBy { laneOf(it, c.block) }
            (Block.entries + null).forEach { lane ->
                val here = lanes[lane].orEmpty()
                val doneHere = done.count { it.block == lane }
                if (here.isNotEmpty() || doneHere > 0 || lane == c.block) {
                    details("lane") {
                        attributes["open"] = ""
                        if (lane != c.block && (lane != null || lanes[c.block] != null))
                            attributes.remove("open")
                        summary {
                            span("name") { +(lane?.let(c.settings::nameOf) ?: "Any time") }
                            if (lane == c.block) span("now") { +"now" }
                            span("count") {
                                +listOfNotNull(
                                        here.size.takeIf { it > 0 }?.let { "$it to do" },
                                        doneHere.takeIf { it > 0 }?.let { "$it done" },
                                    )
                                    .joinToString(", ")
                                    .ifEmpty { "clear" }
                            }
                        }
                        openList(c, planner, here)
                    }
                }
            }
        }
        if (open.size > 1) p { a("/one", classes = "button") { +"Just show me one" } }
        if (done.isNotEmpty()) {
            section("done") {
                h2 { +"Done today: ${done.size}" }
                ul("rows") {
                    done.forEach {
                        li("row") {
                            check(it, c.today, "/", done = true)
                            div("what") { a("/items/${it.id}") { +it.name } }
                        }
                    }
                }
            }
        }
        val aside =
            c.items.filter {
                c.today in it.skipped && c.today !in it.done && !it.archivedBy(c.today)
            }
        if (aside.isNotEmpty()) {
            details("aside") {
                summary { +"Set aside for today: ${aside.size}" }
                ul("rows") {
                    aside.forEach {
                        li("row") {
                            div("what") { +it.name }
                            action("/items/${it.id}/unskip", "Bring back", "/")
                        }
                    }
                }
            }
        }
        p("foot") {
            a("/?day=${c.today.minusDays(1)}") { +"Forgot to check something off yesterday?" }
        }
    }

fun pastDayPage(c: Snapshot, day: LocalDate): String {
    val at = "/?day=$day"
    return page(day.format(DAY), at, c.msg) {
        val planner = Planner(c.items)
        h1 { +if (day == c.today.minusDays(1)) "Yesterday" else day.format(FULL_DAY) }
        val done = c.items.filter { planner.isDone(it, day) }
        val open =
            c.items.filter { planner.isOpen(it, day) || day in it.skipped && day !in it.done }
        p { +"Check off anything you did that day." }
        ul("rows") {
            (open + done).forEach {
                li("row") {
                    check(it, day, at, done = it in done)
                    div("what") { a("/items/${it.id}") { +it.name } }
                }
            }
        }
        if (open.isEmpty() && done.isEmpty()) p("empty") { +"Nothing was planned." }
        p("foot") {
            a("/?day=${day.minusDays(1)}") { +"The day before" }
            +" · "
            a("/") { +"Today" }
        }
    }
}

fun justOnePage(c: Snapshot, n: Int): String {
    val planner = Planner(c.items)
    val open = openInOrder(c, planner)
    return page("Just one", "/one", c.msg) {
        val item = open.getOrNull(n.mod(open.size.coerceAtLeast(1)))
        if (item == null) {
            h1 { +"That's everything for today." }
            if (planner.backlog(c.today).isNotEmpty()) {
                p { a("/backlog/pick", classes = "button") { +"Pick something from the backlog" } }
            }
        } else {
            section("one") {
                h1 { +item.name }
                item.nextStep()?.let {
                    p("start") {
                        +"Start with: "
                        +it
                    }
                }
                div("buttons") {
                    action("/items/${item.id}/done", "Done", "/one", classes = "")
                    if (open.size > 1)
                        a("/one?n=${n.mod(open.size) + 1}", classes = "button quiet") {
                            +"Show me another"
                        }
                    action("/items/${item.id}/skip", "Not today", "/one")
                }
            }
        }
        p("foot") { a("/") { +"See the whole day" } }
    }
}

// Week

fun weekPage(c: Snapshot): String =
    page("Week", "/week", c.msg) {
        val planner = Planner(c.items)
        h1 { +"This week" }
        val weekly =
            c.items.filter {
                it.rule is PerWeek && !it.archivedBy(c.today) && !it.pausedOn(c.today)
            }
        if (weekly.isNotEmpty()) {
            ul("rows") {
                weekly.forEach { item ->
                    val w = planner.weekProgress(item, item.rule as PerWeek, c.today)
                    li("row") {
                        div("what") {
                            a("/items/${item.id}") { +item.name }
                            small {
                                +if (w.remaining == 0) "Done for the week"
                                else if (w.daysLeft.isEmpty())
                                    "${w.done} of ${w.target}, no days left"
                                else
                                    "${w.remaining} left · good days: " +
                                        w.daysLeft.joinToString(", ") {
                                            if (it == c.today) "today" else short(it.dayOfWeek)
                                        }
                            }
                        }
                        dots(
                            List(maxOf(w.target, w.done)) { it < w.done },
                            "${w.done} of ${w.target}",
                        )
                    }
                }
            }
        } else {
            p("empty") {
                +"Nothing has a weekly target. Items set to a number of times per week show up here."
            }
        }
        section {
            h2 { +"Coming up" }
            val coming = planner.comingUp(c.today)
            if (coming.isEmpty()) p("empty") { +"Nothing in the next two weeks." }
            ul("rows") {
                coming.forEach { (date, item) ->
                    li("row") {
                        div("what") {
                            a("/items/${item.id}") { +item.name }
                            small { +"${date.format(DAY)}, ${inDays(c.today, date)}" }
                        }
                        action("/items/${item.id}/done", "Did it", "/week")
                    }
                }
            }
        }
        val look = planner.worthALook(c.today).take(3)
        if (look.isNotEmpty()) {
            section {
                h2 { +"Still want to do these?" }
                p {
                    +"They've been in the backlog for a while. Keeping one is fine: it will ask again in two weeks."
                }
                ul("rows") { look.forEach { backlogRow(c, planner, it, "/week") } }
            }
        }
    }

private fun FlowContent.dots(values: List<Boolean>, label: String) {
    span("dots") {
        attributes["role"] = "img"
        attributes["aria-label"] = label
        values.forEach { span(if (it) "dot full" else "dot") {} }
    }
}

// Backlog

private fun UL.backlogRow(c: Snapshot, planner: Planner, item: Item, back: String) {
    li("row") {
        div("what") {
            a("/items/${item.id}") { +item.name }
            val rule = item.rule as OneOff
            val facts =
                listOfNotNull(
                    if (planner.hasReturned(item, c.today)) "Back from Today" else null,
                    item.size?.let(SIZES::get),
                    rule.deadline?.let { "Deadline ${it.format(DAY)}" },
                    item.steps
                        .takeIf { it.isNotEmpty() }
                        ?.let { s ->
                            "${s.count { it.doneOn != null }} of ${count(s.size, "step")} done"
                        },
                    item.nextStep()?.let { "Next: $it" },
                )
            if (facts.isNotEmpty()) small { +facts.joinToString(" · ") }
        }
        action("/items/${item.id}/today", "Do today", back)
        action("/items/${item.id}/keep", "Keep", back)
        action("/items/${item.id}/archive", "Drop", back)
    }
}

fun backlogPage(c: Snapshot): String =
    page("Backlog", "/backlog", c.msg) {
        val planner = Planner(c.items)
        val (sorted, captured) = planner.backlog(c.today).partition { it.sorted }
        h1 { +"Backlog" }
        p { +"Things to do sometime. Nothing here is late." }
        if (sorted.isEmpty() && captured.isEmpty()) {
            p("empty") { +"Empty. Use the box at the top whenever something comes to mind." }
        } else {
            p { a("/backlog/pick", classes = "button") { +"I've got some time: pick one for me" } }
        }
        if (captured.isNotEmpty()) {
            section {
                h2 { +"Just captured" }
                ul("rows") { captured.forEach { backlogRow(c, planner, it, "/backlog") } }
            }
        }
        if (sorted.isNotEmpty()) {
            section {
                h2 { +"Waiting" }
                ul("rows") { sorted.forEach { backlogRow(c, planner, it, "/backlog") } }
            }
        }
    }

fun pickPage(c: Snapshot, size: Size?, n: Int): String =
    page("Pick one", "/backlog/pick", c.msg) {
        val planner = Planner(c.items)
        val fits = planner.backlog(c.today).filter { size == null || it.size == size }
        val filter = size?.let { "size=$it&" }.orEmpty()
        h1 { +"Got some time?" }
        div("switch") {
            (listOf(null) + Size.entries).forEach {
                a(if (it == null) "/backlog/pick" else "/backlog/pick?size=$it") {
                    if (it == size) attributes["aria-current"] = "true"
                    +(SIZES[it] ?: "Any size")
                }
            }
        }
        val item = fits.getOrNull(n.mod(fits.size.coerceAtLeast(1)))
        if (item == null) {
            p("empty") {
                +if (size == null) "The backlog is empty."
                else "Nothing in the backlog is marked that size."
            }
        } else {
            section("one") {
                h1 { +item.name }
                item.nextStep()?.let {
                    p("start") {
                        +"Start with: "
                        +it
                    }
                }
                div("buttons") {
                    action("/items/${item.id}/today", "Do it today", "/", classes = "")
                    if (fits.size > 1)
                        a(
                            "/backlog/pick?${filter}n=${n.mod(fits.size) + 1}",
                            classes = "button quiet",
                        ) {
                            +"Show me another"
                        }
                }
            }
        }
        p("foot") { a("/backlog") { +"See the whole backlog" } }
    }

// Items

fun itemsPage(c: Snapshot): String =
    page("All items", "/items", c.msg) {
        div("title") {
            h1 { +"All items" }
            a("/items/new", classes = "button") { +"Add an item" }
        }
        val (archived, live) = c.items.partition { it.archivedBy(c.today) }
        val (finished, active) = live.partition { it.rule is OneOff && it.done.isNotEmpty() }
        itemGroup(c, "Set days", active.filter { it.rule is SetDays })
        itemGroup(c, "Times per week", active.filter { it.rule is PerWeek })
        itemGroup(c, "Since last done", active.filter { it.rule is SinceLast })
        itemGroup(c, "One-offs", active.filter { it.rule is OneOff })
        if (active.isEmpty()) p("empty") { +"Nothing yet." }
        itemGroup(c, "Finished", finished, folded = true)
        itemGroup(c, "Archived", archived, folded = true)
    }

private fun FlowContent.itemGroup(
    c: Snapshot,
    name: String,
    items: List<Item>,
    folded: Boolean = false,
) {
    if (items.isEmpty()) return
    val list: FlowContent.() -> Unit = {
        ul("rows") {
            items
                .sortedBy { it.name.lowercase() }
                .forEach {
                    li("row") {
                        div("what") {
                            a("/items/${it.id}") { +it.name }
                            small {
                                +(describe(it) + if (it.pausedOn(c.today)) " · Paused" else "")
                            }
                        }
                    }
                }
        }
    }
    if (folded) {
        details("aside") {
            summary { +"$name: ${items.size}" }
            list()
        }
    } else {
        section {
            h2 { +name }
            list()
        }
    }
}

fun itemPage(c: Snapshot, item: Item): String {
    val at = "/items/${item.id}"
    return page(item.name, at, c.msg) {
        div("title") {
            h1 { +item.name }
            a("$at/edit", classes = "button quiet") { +"Edit" }
        }
        val rule = item.rule
        val archived = item.archivedBy(c.today)
        val finished = rule is OneOff && item.done.isNotEmpty()
        p {
            +describe(item)
            if (rule is SinceLast)
                +" · next ${Planner(c.items).dueOn(item, rule, c.today).format(DATE)}"
            item.goalId?.let { id -> c.goals.find { it.id == id } }?.let { +" · for “${it.name}”" }
            streakText(item, c.today)?.let { +" · $it" }
        }
        item.pauses
            .find { c.today in it }
            ?.let {
                p("note") {
                    +("Paused" + (it.until?.let { u -> " until ${u.format(DAY)}" } ?: "") + ".")
                }
            }
        if (archived) p("note") { +"Archived. Its history is kept." }
        if (item.firstStep.isNotEmpty()) p { +"First step: ${item.firstStep}" }
        if (item.notes.isNotEmpty()) p("notes") { +item.notes }
        if (item.steps.isNotEmpty()) {
            section {
                h2 { +"Steps" }
                ul("rows") {
                    item.steps.forEach { step ->
                        li(if (step.doneOn != null) "row ticked" else "row") {
                            if (rule is OneOff && !finished) {
                                form("$at/step", method = FormMethod.post) {
                                    hiddenInput(name = "back") { value = at }
                                    hiddenInput(name = "step") { value = step.id.toString() }
                                    hiddenInput(name = "done") {
                                        value = (step.doneOn == null).toString()
                                    }
                                    button(
                                        type = ButtonType.submit,
                                        classes =
                                            if (step.doneOn != null) "check checked" else "check",
                                    ) {
                                        attributes["aria-label"] =
                                            if (step.doneOn != null) "Undo ${step.text}"
                                            else "Mark ${step.text} done"
                                    }
                                }
                            }
                            div("what") { +step.text }
                        }
                    }
                }
                if (rule is OneOff && !finished && item.steps.all { it.doneOn != null }) {
                    p("note") { +"Every step is done. Is the whole thing finished?" }
                }
            }
        }
        if (!archived) {
            div("buttons") {
                if (!finished) {
                    action(
                        "$at/done",
                        if (rule is OneOff) "Finished it" else "Did it",
                        at,
                        classes = "",
                    ) {
                        label {
                            +"on "
                            input(InputType.date, name = "day") {
                                value = c.today.toString()
                                max = c.today.toString()
                            }
                        }
                    }
                    if (rule is OneOff) action("$at/today", "Do today", "/")
                }
            }
        }
        if (item.done.isNotEmpty()) {
            section {
                h2 { +if (finished) "Finished" else "Done ${count(item.done.size, "time")}" }
                ul("rows") {
                    item.done.sortedDescending().take(20).forEach {
                        li("row") {
                            div("what") { +it.format(DATE) }
                            action("$at/undo", "Remove", at, "day" to it.toString())
                        }
                    }
                }
            }
        }
        section("manage") {
            if (archived) {
                action("$at/unarchive", "Bring it back", at)
                form("$at/delete", method = FormMethod.post, classes = "action") {
                    attributes["hx-confirm"] = "Delete it and its history for good?"
                    button(type = ButtonType.submit, classes = "quiet") { +"Delete for good" }
                }
            } else {
                if (item.pausedOn(c.today)) action("$at/resume", "Resume", at)
                else if (!finished)
                    action("$at/pause", "Pause", at) {
                        label {
                            +"until "
                            input(InputType.date, name = "until") {
                                min = c.today.plusDays(1).toString()
                            }
                            small { +" (optional)" }
                        }
                    }
                action("$at/archive", "Archive", at)
            }
        }
    }
}

private fun FlowContent.field(
    name: String,
    text: String,
    f: Fields,
    type: InputType = InputType.text,
    hint: String? = null,
    set: kotlinx.html.INPUT.() -> Unit = {},
) {
    label("field") {
        span { +text }
        input(type, name = name) {
            value = f[name]
            set()
        }
        hint?.let { small { +it } }
    }
}

private fun FlowContent.choice(
    name: String,
    text: String,
    f: Fields,
    options: List<Pair<String, String>>,
    hint: String? = null,
) {
    label("field") {
        span { +text }
        select {
            this.name = name
            options.forEach { (v, shown) ->
                option {
                    value = v
                    selected = f[name] == v
                    +shown
                }
            }
        }
        hint?.let { small { +it } }
    }
}

fun itemFormPage(c: Snapshot, item: Item?, f: Fields, error: String?): String {
    val title = if (item == null) "Add an item" else "Edit"
    val path = if (item == null) "/items" else "/items/${item.id}"
    return page(title, if (item == null) "/items/new" else "$path/edit", c.msg) {
        h1 { +title }
        error?.let {
            p("note") {
                attributes["role"] = "alert"
                +it
            }
        }
        form(path, method = FormMethod.post, classes = "edit") {
            field("name", "Name", f) {
                required = true
                maxLength = "300"
                attributes["autocomplete"] = "off"
            }
            fieldSet("kinds") {
                legend { +"How often?" }
                val kinds =
                    listOfNotNull(
                        ("ONE_OFF" to "Once").takeIf { item == null || item.rule is OneOff },
                        "DAILY" to "Every day",
                        "SET_DAYS" to "On set days",
                        "PER_WEEK" to "Some number of times a week",
                        "SINCE_LAST" to "Some time after it was last done",
                    )
                kinds.forEach { (v, text) ->
                    label {
                        input(InputType.radio, name = "kind") {
                            value = v
                            checked = f["kind"].ifEmpty { "ONE_OFF" } == v
                        }
                        +text
                    }
                }
            }
            div("kind SET_DAYS") {
                fieldSet("days") {
                    legend { +"Days" }
                    DayOfWeek.entries.forEach { d ->
                        label {
                            input(InputType.checkBox, name = "weekdays") {
                                value = d.value.toString()
                                checked = d.value.toString() in f.all("weekdays")
                            }
                            +short(d)
                        }
                    }
                }
            }
            div("kind PER_WEEK") {
                field("target", "Times per week", f, InputType.number) {
                    min = "1"
                    max = "7"
                    if (value.isEmpty()) value = "3"
                }
                val others =
                    c.items.filter {
                        val rule = it.rule
                        val some = rule is PerWeek || rule is SetDays && rule.days.size < 7
                        // One it already avoids stays listed, so saving can't drop it.
                        (some && it.id != item?.id && !it.archivedBy(c.today)) ||
                            it.id.toString() in f.all("avoid")
                    }
                if (others.isNotEmpty()) {
                    fieldSet {
                        legend { +"Better on days without" }
                        others
                            .sortedBy { it.name.lowercase() }
                            .forEach {
                                label {
                                    input(InputType.checkBox, name = "avoid") {
                                        value = it.id.toString()
                                        checked = value in f.all("avoid")
                                    }
                                    +it.name
                                }
                            }
                    }
                }
            }
            div("kind SINCE_LAST") {
                field("every", "Every", f, InputType.number) {
                    min = "1"
                    max = "999"
                    if (value.isEmpty()) value = "6"
                }
                choice(
                    "unit",
                    "Days, weeks or months",
                    f,
                    listOf("MONTHS" to "months", "WEEKS" to "weeks", "DAYS" to "days"),
                )
                if (item == null || item.done.isEmpty()) {
                    field("lastDone", "Last done, if you know", f, InputType.date) {
                        max = c.today.toString()
                    }
                    field(
                        "firstDue",
                        "If not, first due",
                        f,
                        InputType.date,
                        "Left empty, it's due now.",
                    )
                }
            }
            div("kind ONE_OFF") {
                field("doOn", "Do it on", f, InputType.date, "Left empty, it waits in the backlog.")
                field(
                    "deadline",
                    "Real deadline",
                    f,
                    InputType.date,
                    "Only if something happens when you miss it.",
                )
                choice(
                    "size",
                    "How big is it?",
                    f,
                    listOf("" to "Not sure") + SIZES.map { it.key.name to it.value },
                )
            }
            div("kind STREAK") {
                label("tick") {
                    input(InputType.checkBox, name = "streak") { checked = f["streak"] == "on" }
                    +"Keep a streak"
                }
            }
            details("extras") {
                if (item != null) attributes["open"] = ""
                summary { +"More, if it helps" }
                div {
                    field(
                        "firstStep",
                        "First step",
                        f,
                        hint = "The smallest thing that gets you moving.",
                    )
                    label("field") {
                        span { +"Steps" }
                        textArea {
                            name = "steps"
                            rows = "4"
                            +f["steps"]
                        }
                        small { +"One per line. You can tick off a one-off's steps one by one." }
                    }
                    choice(
                        "block",
                        "Part of the day",
                        f,
                        listOf("" to "Any time") +
                            Block.entries.map { it.name to c.settings.nameOf(it) },
                    )
                    choice(
                        "goal",
                        "Goal",
                        f,
                        listOf("" to "None") +
                            c.goals
                                .filter { it.active || it.id.toString() == f["goal"] }
                                .map { it.id.toString() to it.name },
                    )
                    label("field") {
                        span { +"Notes" }
                        textArea {
                            name = "notes"
                            rows = "3"
                            +f["notes"]
                        }
                    }
                }
            }
            div("buttons") {
                button(type = ButtonType.submit) { +"Save" }
                a(if (item == null) "/items" else path, classes = "button quiet") { +"Cancel" }
            }
        }
    }
}

// Goals

fun goalsPage(c: Snapshot): String =
    page("Goals", "/goals", c.msg) {
        h1 { +"Goals" }
        val (active, past) = c.goals.partition { it.active }
        if (active.isEmpty()) p("empty") { +"What do you want your days to add up to?" }
        active.forEach { goalSection(c, it) }
        details("aside") {
            if (active.isEmpty()) attributes["open"] = ""
            summary { +"Add a goal" }
            goalForm(null)
        }
        if (past.isNotEmpty()) {
            details("aside") {
                summary { +"Not active: ${past.size}" }
                past.forEach { goalSection(c, it) }
            }
        }
    }

private fun FlowContent.goalSection(c: Snapshot, goal: Goal) {
    val items = c.items.filter { it.goalId == goal.id }
    val live = items.filter {
        !it.archivedBy(c.today) && !(it.rule is OneOff && it.done.isNotEmpty())
    }
    section("goal") {
        h2 { +goal.name }
        if (goal.why.isNotEmpty()) p("why") { +goal.why }
        val since = c.today.minusDays(27)
        val lately = items.sumOf { i -> i.done.count { it in since..c.today } }
        if (lately > 0) p { +"You worked on this ${count(lately, "time")} in the last four weeks." }
        if (live.isNotEmpty()) {
            ul("rows") {
                live.forEach {
                    li("row") {
                        div("what") {
                            a("/items/${it.id}") { +it.name }
                            small { +describe(it) }
                        }
                    }
                }
            }
        } else if (goal.active) {
            p { +"Nothing is moving this along yet. What's one small thing you could do?" }
        }
        if (goal.active) p { a("/items/new?goal=${goal.id}") { +"Add something for this goal" } }
        details("aside") {
            summary { +"Change this goal" }
            goalForm(goal)
        }
    }
}

private fun FlowContent.goalForm(goal: Goal?) {
    form(
        if (goal == null) "/goals" else "/goals/${goal.id}",
        method = FormMethod.post,
        classes = "edit",
    ) {
        val f =
            Fields(mapOf("name" to listOfNotNull(goal?.name), "why" to listOfNotNull(goal?.why)))
        field("name", "Goal", f) { required = true }
        field("why", "Why it matters to you", f)
        if (goal != null) {
            label("tick") {
                input(InputType.checkBox, name = "active") { checked = goal.active }
                +"Active"
            }
        }
        button(type = ButtonType.submit) { +"Save" }
    }
}

// History

fun historyPage(c: Snapshot, views: Map<LocalDate, View>): String =
    page("History", "/history", c.msg) {
        h1 { +"History" }
        val routines =
            c.items.filter { !it.archivedBy(c.today) && (it.rule is SetDays || it.rule is PerWeek) }
        val rows =
            routines
                .map { it to chances(it, c.today).takeLast(12) }
                .filter { it.second.isNotEmpty() }
        if (rows.isEmpty()) p("empty") { +"This fills in as you check things off." }
        ul("rows") {
            rows.forEach { (item, kept) ->
                val unit = if (item.rule is PerWeek) " weeks" else ""
                val text = "${kept.count { it }} of the last ${kept.size}$unit"
                li("row") {
                    div("what") {
                        a("/items/${item.id}") { +item.name }
                        small { +text }
                    }
                    dots(kept, text)
                }
            }
        }
        val finished =
            c.items
                .filter { it.rule is OneOff && it.done.isNotEmpty() }
                .sortedByDescending { it.done.max() }
                .take(20)
        if (finished.isNotEmpty()) {
            section {
                h2 { +"Finished" }
                ul("rows") {
                    finished.forEach {
                        li("row") {
                            div("what") {
                                a("/items/${it.id}") { +it.name }
                                small { +it.done.max().format(DATE) }
                            }
                        }
                    }
                }
            }
        }
        val compared = compareViews(c.items, views, c.today)
        if (compared.isNotEmpty()) {
            section {
                h2 { +"List or blocks?" }
                ul {
                    compared.forEach { (view, r) ->
                        li {
                            +"${view.name.lowercase().replaceFirstChar(Char::uppercase)}: ${count(r.days, "day")}"
                            if (r.planned > 0)
                                +", ${r.done * 100 / r.planned}% of set-day items done (${r.done} of ${r.planned})"
                        }
                    }
                }
                small {
                    +"Only days you opened Today count. Weeks differ, so treat this as a hint, and trust which one feels better too."
                }
            }
        }
    }

// Settings

fun settingsPage(c: Snapshot): String =
    page("Settings", "/settings", c.msg) {
        val s = c.settings
        val f =
            Fields(
                mapOf(
                        "zone" to s.zone.id,
                        "dayEnd" to s.dayEnd.toString(),
                        "morningName" to s.morningName,
                        "afternoonName" to s.afternoonName,
                        "afternoonStart" to s.afternoonStart.toString(),
                        "eveningName" to s.eveningName,
                        "eveningStart" to s.eveningStart.toString(),
                    )
                    .mapValues { listOf(it.value) }
            )
        h1 { +"Settings" }
        form("/settings", method = FormMethod.post, classes = "edit") {
            field(
                "dayEnd",
                "The day ends at",
                f,
                InputType.time,
                "Anything you finish before this counts for the day before.",
            )
            field("morningName", "First part of the day", f)
            field("afternoonName", "Second part", f)
            field("afternoonStart", "Starts at", f, InputType.time)
            field("eveningName", "Third part", f)
            field("eveningStart", "Starts at", f, InputType.time)
            field("zone", "Time zone", f)
            button(type = ButtonType.submit) { +"Save" }
        }
    }
