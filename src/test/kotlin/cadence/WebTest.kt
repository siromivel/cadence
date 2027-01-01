package cadence

import io.dropwizard.testing.ConfigOverride
import io.dropwizard.testing.DropwizardTestSupport
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * The running app, over HTTP, on a real database. Monday, January 4, 2027, until a test moves it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebTest {
    private val postgres = PostgreSQLContainer("postgres:18-alpine")
    private lateinit var app: DropwizardTestSupport<CadenceConfiguration>
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
    private var now = Instant.EPOCH

    private val clock =
        object : Clock() {
            override fun instant() = now

            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId) = this
        }

    @BeforeAll
    fun start() {
        postgres.start()
        app =
            object :
                DropwizardTestSupport<CadenceConfiguration>(
                    CadenceApplication::class.java,
                    "config.yml",
                    ConfigOverride.config("server.applicationConnectors[0].port", "0"),
                    ConfigOverride.config("database.url", postgres.jdbcUrl),
                    ConfigOverride.config("database.user", postgres.username),
                    ConfigOverride.config("database.password", postgres.password),
                ) {
                override fun newApplication() = CadenceApplication(clock)
            }
        app.before()
    }

    @AfterAll
    fun stop() {
        app.after()
        postgres.stop()
    }

    @BeforeEach
    fun reset() {
        at(4)
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use {
            it.createStatement().execute("TRUNCATE item, goal, day_view, settings CASCADE")
            it.createStatement().execute("INSERT INTO settings (zone) VALUES ('UTC')")
        }
    }

    private fun at(day: Int, time: String = "10:00") {
        now =
            LocalDate.of(2027, 1, day)
                .atTime(java.time.LocalTime.parse(time))
                .toInstant(ZoneOffset.UTC)
    }

    private val base
        get() = "http://localhost:${app.localPort}"

    private fun send(path: String, build: HttpRequest.Builder.() -> Unit = {}) =
        http.send(
            HttpRequest.newBuilder(URI(base + path)).apply(build).build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun get(path: String): String =
        send(path).also { assertEquals(200, it.statusCode(), path) }.body()

    private fun post(path: String, vararg fields: Pair<String, String>, origin: String? = base) =
        send(path) {
            val body =
                fields.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
            POST(HttpRequest.BodyPublishers.ofString(body))
            header("Content-Type", "application/x-www-form-urlencoded")
            origin?.let { header("Origin", it) }
        }

    private fun ok(path: String, vararg fields: Pair<String, String>) =
        post(path, *fields).also { assertEquals(200, it.statusCode(), it.body()) }

    /** Creates an item and returns its path. */
    private fun add(vararg fields: Pair<String, String>) = ok("/items", *fields).uri().path

    private fun hasDoneButton(path: String, item: String) = "$item/done\"" in get(path)

    @Test
    fun `every page works when there's nothing`() {
        listOf(
                "/",
                "/one",
                "/week",
                "/backlog",
                "/backlog/pick",
                "/items",
                "/items/new",
                "/goals",
                "/history",
                "/settings",
                "/?day=2027-01-03",
            )
            .forEach(::get)
    }

    @Test
    fun `a captured thought goes to the backlog and then to Today`() {
        assertTrue(
            "in the backlog" in
                ok("/capture", "name" to "Fix <b>screen</b>", "back" to "/week").body()
        )
        val backlog = get("/backlog")
        assertTrue("Just captured" in backlog)
        assertTrue("Fix &lt;b&gt;screen" in backlog)
        val item = Regex("/items/[0-9a-f-]{36}").find(backlog)!!.value
        assertFalse(hasDoneButton("/", item))
        ok("$item/today", "back" to "/")
        assertTrue(hasDoneButton("/", item))
        assertFalse(item in get("/backlog"))
        at(11)
        assertFalse(hasDoneButton("/", item))
        assertTrue("Back from Today" in get("/backlog"))
    }

    @Test
    fun `capturing for today puts it on Today`() {
        assertTrue(
            "Call dentist" in ok("/capture", "name" to "Call dentist", "when" to "today").body()
        )
    }

    @Test
    fun `check off, undo and not today`() {
        val item =
            add("name" to "Stretch", "kind" to "SET_DAYS", "weekdays" to "1", "weekdays" to "2")
        assertTrue(hasDoneButton("/", item))
        assertTrue("Done today: 1" in ok("$item/done", "back" to "/").body())
        ok("$item/undo", "back" to "/")
        assertTrue(hasDoneButton("/", item))
        assertTrue("Set aside for today: 1" in ok("$item/skip", "back" to "/").body())
        ok("$item/unskip", "back" to "/")
        assertTrue(hasDoneButton("/", item))
        at(6)
        assertFalse(item in get("/"))
    }

    @Test
    fun `a daily item comes up every day and stays daily when edited`() {
        val item = add("name" to "Brush teeth", "kind" to "DAILY", "streak" to "on")
        (4..11).forEach {
            at(it)
            assertTrue(hasDoneButton("/", item), "day $it")
        }
        assertTrue("Every day" in get(item))
        assertTrue(Regex("""value="DAILY" checked""") in get("$item/edit"))
    }

    @Test
    fun `yesterday can be filled in, the future can't`() {
        val item = add("name" to "Lift", "kind" to "SET_DAYS", "weekdays" to "1", "streak" to "on")
        at(5)
        assertFalse(hasDoneButton("/", item))
        assertTrue(hasDoneButton("/?day=2027-01-04", item))
        ok("$item/done", "day" to "2027-01-04", "back" to "/?day=2027-01-04")
        assertTrue("1 in a row" in get(item))
        assertEquals(400, post("$item/done", "day" to "2027-01-06").statusCode())
    }

    @Test
    fun `after midnight it's still the same day`() {
        val item = add("name" to "Lift", "kind" to "SET_DAYS", "weekdays" to "1")
        at(5, "02:00")
        assertTrue(hasDoneButton("/", item))
        at(5, "03:00")
        assertFalse(hasDoneButton("/", item))
    }

    @Test
    fun `a weekly item avoids another's days and shows its week`() {
        val lift = add("name" to "Lift", "kind" to "SET_DAYS", "weekdays" to "1")
        val strength =
            add(
                "name" to "Strength",
                "kind" to "PER_WEEK",
                "target" to "3",
                "avoid" to lift.substringAfterLast('/'),
            )
        assertFalse(hasDoneButton("/", strength))
        assertTrue("3 left · good days: Tue, Wed, Thu, Fri, Sat, Sun" in get("/week"))
        at(5)
        assertTrue(hasDoneButton("/", strength))
    }

    @Test
    fun `a weekly item can avoid another weekly item`() {
        val lift = add("name" to "Lift", "kind" to "PER_WEEK", "target" to "3")
        val daily = add("name" to "Teeth", "kind" to "DAILY")
        val form = get("/items/new")
        assertTrue("""value="${lift.substringAfterLast('/')}"""" in form)
        assertFalse(daily.substringAfterLast('/') in form)
        val hands =
            add(
                "name" to "Hands",
                "kind" to "PER_WEEK",
                "target" to "3",
                "avoid" to lift.substringAfterLast('/'),
            )
        assertTrue("Better on a day without Lift" in get("/"))
        assertTrue(hasDoneButton("/", hands))
        ok("$lift/done", "back" to "/")
        assertFalse(hasDoneButton("/", hands))
        at(5)
        assertTrue(hasDoneButton("/", hands))
        // Friday, nothing done: three days left for three sessions, so lifting doesn't hide it.
        at(8)
        ok("$lift/done", "back" to "/")
        assertTrue(hasDoneButton("/", hands))
    }

    @Test
    fun `a weekly item can avoid several others, and editing changes them`() {
        val (lift, climb) =
            listOf("Lift", "Climb").map { add("name" to it, "kind" to "PER_WEEK", "target" to "2") }
        val (liftId, climbId) = listOf(lift, climb).map { it.substringAfterLast('/') }
        val fields = arrayOf("name" to "Hands", "kind" to "PER_WEEK", "target" to "2")
        val hands = add(*fields, "avoid" to liftId, "avoid" to climbId)
        assertTrue("Better on a day without Lift or Climb" in get("/"))
        ok("$climb/done", "back" to "/")
        assertFalse(hasDoneButton("/", hands))
        val ticked = Regex("""name="avoid" value="[^"]+" checked""")
        assertEquals(2, ticked.findAll(get("$hands/edit")).count())
        ok(hands, *fields, "avoid" to liftId)
        assertTrue(hasDoneButton("/", hands))
        ok("$lift/archive")
        ok("$lift/delete")
        assertTrue(hasDoneButton("/", hands))
    }

    @Test
    fun `a filter comes back after its interval`() {
        val item =
            add(
                "name" to "Filter",
                "kind" to "SINCE_LAST",
                "every" to "2",
                "unit" to "WEEKS",
                "lastDone" to "2027-01-01",
            )
        assertFalse(hasDoneButton("/", item))
        assertTrue("Fri, Jan 15, in 11 days" in get("/week"))
        at(20)
        assertTrue(hasDoneButton("/", item))
        ok("$item/done", "back" to "/")
        assertTrue("next Feb 3, 2027" in get(item))
    }

    @Test
    fun `a project keeps its ticked steps when the list is edited`() {
        val item =
            add(
                "name" to "Repair screen",
                "kind" to "ONE_OFF",
                "steps" to "Measure\nBuy mesh\n\nFit it",
            )
        assertTrue("Next: Measure" in get("/backlog"))
        val step = Regex("""name="step" value="([0-9a-f-]+)"""").find(get(item))!!.groupValues[1]
        ok("$item/step", "step" to step, "done" to "true", "back" to item)
        ok(
            item,
            "name" to "Repair screen",
            "kind" to "ONE_OFF",
            "steps" to "Measure\nOrder mesh\nFit it",
        )
        val backlog = get("/backlog")
        assertTrue("1 of 3 steps done" in backlog)
        assertTrue("Next: Order mesh" in backlog)
    }

    @Test
    fun `the backlog can be picked by size`() {
        add("name" to "Small one", "kind" to "ONE_OFF", "size" to "QUICK")
        add("name" to "Large one", "kind" to "ONE_OFF", "size" to "BIG")
        assertTrue("Large one" in get("/backlog/pick?size=BIG"))
        assertFalse("Small one" in get("/backlog/pick?size=BIG"))
    }

    @Test
    fun `old backlog items are asked about until someone answers`() {
        val item = add("name" to "Sort photos", "kind" to "ONE_OFF")
        at(18)
        assertTrue(item in get("/week"))
        ok("$item/keep", "back" to "/week")
        assertFalse(item in get("/week"))
        assertTrue(item in get("/backlog"))
    }

    @Test
    fun `blocks carry unfinished items forward and remember the choice`() {
        val item =
            add(
                "name" to "Meds",
                "kind" to "SET_DAYS",
                "weekdays" to "1",
                "weekdays" to "2",
                "block" to "MORNING",
            )
        ok("/view", "view" to "BLOCKS")
        at(4, "13:00")
        val page = get("/")
        assertTrue(
            Regex(
                """<span class="name">Afternoon</span><span class="now">now</span><span class="count">1 to do"""
            ) in page
        )
        assertFalse("""<span class="name">Morning""" in page)
        assertTrue(hasDoneButton("/", item))
        at(5)
        assertTrue("""<span class="name">Morning""" in get("/"))
        assertTrue("Blocks: 1 day, 0% of set-day items done (0 of 1)" in get("/history"))
    }

    @Test
    fun `just one goes through what's open`() {
        add("name" to "Alpha", "kind" to "SET_DAYS", "weekdays" to "1", "firstStep" to "Shoes on")
        add("name" to "Beta", "kind" to "SET_DAYS", "weekdays" to "1")
        assertTrue("Alpha" in get("/one") && "Shoes on" in get("/one"))
        assertTrue("Beta" in get("/one?n=1"))
        assertTrue("Alpha" in get("/one?n=2"))
    }

    @Test
    fun `pause, resume, archive and delete`() {
        val item = add("name" to "Lift", "kind" to "SET_DAYS", "weekdays" to "1")
        ok("$item/pause", "until" to "2027-01-12", "back" to item)
        assertFalse(hasDoneButton("/", item))
        ok("$item/resume", "back" to item)
        assertTrue(hasDoneButton("/", item))
        assertEquals(400, post("$item/delete").statusCode())
        ok("$item/archive", "back" to item)
        assertFalse(hasDoneButton("/", item))
        ok("$item/delete")
        assertFalse(item in get("/items"))
    }

    @Test
    fun `editing keeps the values and history, and a mistake keeps what was typed`() {
        val item =
            add("name" to "Lift", "kind" to "SET_DAYS", "weekdays" to "1", "notes" to "Bring water")
        ok("$item/done", "back" to item)
        val bad = post(item, "name" to "Lift more", "kind" to "SET_DAYS")
        assertEquals(400, bad.statusCode())
        assertTrue("Pick at least one day" in bad.body() && "Lift more" in bad.body())
        assertTrue("Bring water" in get("$item/edit"))
        at(5)
        ok(item, "name" to "Lift", "kind" to "PER_WEEK", "target" to "3")
        assertTrue("3 times a week" in get(item) && "Done 1 time" in get(item))
        assertEquals(400, post(item, "name" to "Lift", "kind" to "ONE_OFF").statusCode())
    }

    @Test
    fun `a goal asks for a step until something works towards it`() {
        ok("/goals", "name" to "Climb again", "why" to "I miss it")
        val page = get("/goals")
        assertTrue("one small thing" in page)
        val goal = Regex("goal=([0-9a-f-]+)").find(page)!!.groupValues[1]
        val item = add("name" to "Hang", "kind" to "PER_WEEK", "target" to "2", "goal" to goal)
        ok("$item/done", "back" to "/goals")
        assertTrue("worked on this 1 time" in get("/goals"))
        ok("/goals/$goal", "name" to "Climb again", "why" to "")
        assertTrue("Not active: 1" in get("/goals"))
    }

    @Test
    fun `settings are saved and checked`() {
        val times =
            arrayOf(
                "dayEnd" to "04:00",
                "afternoonName" to "Midday",
                "afternoonStart" to "11:00",
                "eveningName" to "Night",
                "eveningStart" to "18:00",
                "zone" to "UTC",
            )
        assertTrue("Saved." in ok("/settings", "morningName" to "Early", *times).body())
        assertTrue("Early" in get("/items/new"))
        assertEquals(
            400,
            post("/settings", "zone" to "Nowhere", "morningName" to "Early", *times).statusCode(),
        )
    }

    @Test
    fun `other sites and unknown hosts are refused`() {
        assertEquals(
            403,
            post("/capture", "name" to "x", origin = "https://example.com").statusCode(),
        )
        assertEquals(403, post("/capture", "name" to "x", origin = null).statusCode())
        java.net.Socket("localhost", app.localPort).use {
            it.getOutputStream()
                .write(
                    "GET / HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                )
            assertTrue(it.getInputStream().bufferedReader().readLine().contains("403"))
        }
        assertFalse(
            "evil" in ok("/capture", "name" to "x", "back" to "//evil.example/").uri().toString()
        )
    }
}
