package cadence.web

import cadence.db.ItemDraft
import cadence.db.Store
import cadence.rules.Block
import cadence.rules.Goal
import cadence.rules.Item
import cadence.rules.OneOff
import cadence.rules.Settings
import cadence.rules.Size
import cadence.rules.View
import cadence.rules.moment
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DefaultValue
import jakarta.ws.rs.GET
import jakarta.ws.rs.POST
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.MultivaluedMap
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.core.UriInfo
import jakarta.ws.rs.ext.ExceptionMapper
import java.net.URI
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

private const val HTML = "text/html;charset=utf-8"

/** Everything a page needs, as of one moment. */
class Snapshot(
    val settings: Settings,
    val today: LocalDate,
    val block: Block,
    val items: List<Item>,
    val goals: List<Goal>,
    /** Names the confirmation to show, if the last change asked for one. */
    val msg: String?,
)

class UserErrorMapper : ExceptionMapper<UserError> {
    override fun toResponse(e: UserError): Response =
        Response.status(400).type(HTML).entity(errorPage(e.message.orEmpty())).build()
}

@Path("/")
@Produces(HTML)
class CadenceResource(private val store: Store, private val clock: Clock) {
    private fun context(uri: UriInfo? = null): Snapshot {
        val settings = store.settings()
        val (today, block) = moment(clock.instant(), settings)
        return Snapshot(
            settings,
            today,
            block,
            store.items(),
            store.goals(),
            uri?.queryParameters?.getFirst("msg"),
        )
    }

    private fun today(): LocalDate = moment(clock.instant(), store.settings()).first

    private fun Snapshot.item(id: String): Item =
        parseId(id).let { uuid -> items.find { it.id == uuid } }
            ?: throw UserError("That item doesn't exist.")

    // Pages

    @GET
    fun todayPage(@Context uri: UriInfo, @QueryParam("day") day: String?): String {
        val c = context(uri)
        val shown = Fields(mapOf("day" to listOfNotNull(day))).date("day") ?: c.today
        if (shown > c.today) throw UserError("That day hasn't come yet.")
        if (shown < c.today) return pastDayPage(c, shown)
        val views = store.views()
        val view = views[c.today] ?: views.maxByOrNull { it.key }?.value ?: View.LIST
        if (c.today !in views) store.setView(c.today, view)
        return todayPage(c, view)
    }

    @GET
    @Path("one")
    fun one(@Context uri: UriInfo, @QueryParam("n") @DefaultValue("0") n: Int): String =
        justOnePage(context(uri), n)

    @GET @Path("week") fun week(@Context uri: UriInfo): String = weekPage(context(uri))

    @GET @Path("backlog") fun backlog(@Context uri: UriInfo): String = backlogPage(context(uri))

    @GET
    @Path("backlog/pick")
    fun pick(
        @Context uri: UriInfo,
        @QueryParam("size") size: String?,
        @QueryParam("n") @DefaultValue("0") n: Int,
    ): String = pickPage(context(uri), Size.entries.find { it.name == size }, n)

    @GET @Path("items") fun items(@Context uri: UriInfo): String = itemsPage(context(uri))

    @GET
    @Path("items/new")
    fun newItem(@Context uri: UriInfo, @QueryParam("goal") goal: String?): String =
        itemFormPage(context(uri), null, Fields(mapOf("goal" to listOfNotNull(goal))), null)

    @GET
    @Path("items/{id}")
    fun item(@Context uri: UriInfo, @PathParam("id") id: String): String =
        context(uri).let { itemPage(it, it.item(id)) }

    @GET
    @Path("items/{id}/edit")
    fun editItem(@Context uri: UriInfo, @PathParam("id") id: String): String {
        val c = context(uri)
        return c.item(id).let { itemFormPage(c, it, fieldsOf(it), null) }
    }

    @GET @Path("goals") fun goals(@Context uri: UriInfo): String = goalsPage(context(uri))

    @GET
    @Path("history")
    fun history(@Context uri: UriInfo): String = historyPage(context(uri), store.views())

    @GET @Path("settings") fun settings(@Context uri: UriInfo): String = settingsPage(context(uri))

    // Changes. Each one ends by sending the browser back to a page.

    @POST
    @Path("capture")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun capture(form: MultivaluedMap<String, String>): Response {
        val f = Fields(form)
        val name = f.required("name", "Type something first.")
        val today = today()
        val now = f["when"] == "today"
        store.create(ItemDraft(name, OneOff(if (now) today else null), sorted = now), today)
        return if (now) goTo("/") else back(f, "captured")
    }

    @POST
    @Path("view")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun view(form: MultivaluedMap<String, String>): Response {
        store.setView(today(), Fields(form).choice<View>("view") ?: View.LIST)
        return goTo("/")
    }

    @POST
    @Path("items")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun create(form: MultivaluedMap<String, String>): Response {
        val c = context()
        val f = Fields(form)
        val draft =
            try {
                readDraft(f, null, c.today).also { c.check(it) }
            } catch (e: UserError) {
                return invalid(itemFormPage(c, null, f, e.message))
            }
        return goTo("/items/${store.create(draft, c.today)}")
    }

    @POST
    @Path("items/{id}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun update(@PathParam("id") id: String, form: MultivaluedMap<String, String>): Response {
        val c = context()
        val item = c.item(id)
        val f = Fields(form)
        val draft =
            try {
                readDraft(f, item, c.today).also { c.check(it) }
            } catch (e: UserError) {
                return invalid(itemFormPage(c, item, f, e.message))
            }
        store.update(item, draft, c.today)
        return goTo("/items/$id")
    }

    private fun Snapshot.check(draft: ItemDraft) {
        if (draft.goalId != null && goals.none { it.id == draft.goalId }) {
            throw UserError("That goal doesn't exist.")
        }
        val avoid = (draft.rule as? cadence.rules.PerWeek)?.avoid.orEmpty()
        if (!items.map { it.id }.containsAll(avoid)) {
            throw UserError("One of the items to avoid doesn't exist any more.")
        }
    }

    @POST
    @Path("items/{id}/{action}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun act(
        @PathParam("id") id: String,
        @PathParam("action") action: String,
        form: MultivaluedMap<String, String>,
    ): Response {
        val c = context()
        val item = c.item(id)
        val f = Fields(form)
        val day = f.date("day") ?: c.today
        if (day > c.today) throw UserError("That day hasn't come yet.")
        when (action) {
            "done" -> store.complete(item.id, day)
            "undo" -> store.undo(item.id, day)
            "skip" -> store.skip(item.id, day)
            "unskip" -> store.unskip(item.id, day)
            "today" ->
                if (item.rule is OneOff) store.setDoOn(item, c.today)
                else throw UserError("Only a one-off can be moved to today.")
            "keep" -> store.markReviewed(item.id, c.today)
            "step" ->
                store.setStep(
                    item.id,
                    f.uuid("step") ?: throw UserError("Which step?"),
                    if (f["done"] == "true") c.today else null,
                )
            "pause" -> {
                val until = f.date("until")
                if (until != null && until <= c.today)
                    throw UserError("Pick a later day to come back.")
                store.pause(item.id, c.today, until)
            }
            "resume" -> store.resume(item.id, c.today)
            "archive" -> store.archive(item.id, c.today)
            "unarchive" -> store.archive(item.id, null)
            "delete" -> {
                if (item.archivedOn == null) throw UserError("Archive it first.")
                store.delete(item.id)
                return goTo("/items")
            }
            else -> throw UserError("Unknown action.")
        }
        return back(f)
    }

    @POST
    @Path("goals")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun createGoal(form: MultivaluedMap<String, String>): Response {
        val f = Fields(form)
        store.createGoal(f.required("name", "The goal needs a name."), f["why"])
        return goTo("/goals")
    }

    @POST
    @Path("goals/{id}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun saveGoal(@PathParam("id") id: String, form: MultivaluedMap<String, String>): Response {
        val f = Fields(form)
        store.saveGoal(
            Goal(
                parseId(id),
                f.required("name", "The goal needs a name."),
                f["why"],
                f["active"] == "on",
            )
        )
        return goTo("/goals")
    }

    @POST
    @Path("settings")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    fun saveSettings(form: MultivaluedMap<String, String>): Response {
        val f = Fields(form)
        fun time(name: String) =
            try {
                LocalTime.parse(f[name])
            } catch (_: DateTimeParseException) {
                throw UserError("That time isn't one I can read.")
            }
        val zone =
            try {
                ZoneId.of(f["zone"])
            } catch (_: DateTimeException) {
                throw UserError("Unknown time zone. Use a name like America/New_York.")
            }
        val blank = "Each part of the day needs a name."
        val settings =
            Settings(
                zone,
                time("dayEnd"),
                f.required("morningName", blank),
                f.required("afternoonName", blank),
                time("afternoonStart"),
                f.required("eveningName", blank),
                time("eveningStart"),
            )
        if (
            settings.dayEnd >= settings.afternoonStart ||
                settings.afternoonStart >= settings.eveningStart
        ) {
            throw UserError("The times need to be in order: end of day, afternoon, evening.")
        }
        store.saveSettings(settings)
        return goTo("/settings?msg=saved")
    }

    private fun invalid(page: String): Response =
        Response.status(400).type(HTML).entity(page).build()

    private fun goTo(path: String): Response = Response.seeOther(URI(path)).build()

    /** Returns to the page the form was on, which it names in `back`. */
    private fun back(f: Fields, msg: String? = null): Response {
        val path =
            f["back"].takeIf {
                Regex("/[a-z0-9/-]*(\\?[a-zA-Z0-9=&-]*)?").matches(it) && !it.startsWith("//")
            } ?: "/"
        return goTo(if (msg == null) path else path + (if ('?' in path) "&" else "?") + "msg=$msg")
    }
}
