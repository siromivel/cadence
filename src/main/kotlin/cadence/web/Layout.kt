package cadence.web

import kotlinx.html.ButtonType
import kotlinx.html.FORM
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.MAIN
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.hiddenInput
import kotlinx.html.html
import kotlinx.html.input
import kotlinx.html.lang
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.script
import kotlinx.html.stream.appendHTML
import kotlinx.html.title

/**
 * htmx swaps pages in place, so checking something off doesn't jump or flash. Without JavaScript
 * the same links and forms still work. Nothing is cached in the browser: pages can be private.
 */
private const val HTMX =
    """{"scrollIntoViewOnBoost":false,"includeIndicatorStyles":false,"allowEval":false,""" +
        """"historyCacheSize":0,"refreshOnHistoryMiss":true,"responseHandling":[{"code":"...","swap":true}]}"""

private val NAV =
    listOf(
        "/" to "Today",
        "/week" to "Week",
        "/backlog" to "Backlog",
        "/goals" to "Goals",
        "/history" to "History",
        "/items" to "All items",
        "/settings" to "Settings",
    )

/** A whole page. [at] is its address: the navigation highlights it and forms return to it. */
fun page(title: String, at: String, msg: String? = null, content: MAIN.() -> Unit): String =
    buildString {
        append("<!DOCTYPE html>")
        appendHTML(prettyPrint = false).html {
            lang = "en"
            head {
                meta(charset = "utf-8")
                meta("viewport", "width=device-width, initial-scale=1")
                meta("color-scheme", "light dark")
                meta("htmx-config", HTMX)
                title("$title · cadence")
                link("/assets/cadence.css", "stylesheet")
                script(src = "/assets/htmx.min.js") { attributes["defer"] = "" }
            }
            body {
                attributes["hx-boost"] = "true"
                header {
                    nav {
                        attributes["hx-swap"] = "innerHTML show:window:top"
                        NAV.forEach { (path, name) ->
                            a(path) {
                                if (at.substringBefore('?') == path)
                                    attributes["aria-current"] = "page"
                                +name
                            }
                        }
                    }
                    form("/capture", method = FormMethod.post, classes = "capture") {
                        hiddenInput(name = "back") { value = at }
                        input(InputType.text, name = "name") {
                            placeholder = "What's on your mind?"
                            required = true
                            maxLength = "300"
                            attributes["aria-label"] = "Add something"
                            attributes["autocomplete"] = "off"
                        }
                        button(type = ButtonType.submit) { +"Save for later" }
                        button(type = ButtonType.submit, name = "when", classes = "quiet") {
                            value = "today"
                            +"Do today"
                        }
                    }
                }
                main {
                    when (msg) {
                        "captured" ->
                            p("note") {
                                attributes["role"] = "status"
                                +"Got it. It's in the backlog."
                            }
                        "saved" ->
                            p("note") {
                                attributes["role"] = "status"
                                +"Saved."
                            }
                    }
                    content()
                }
            }
        }
    }

fun errorPage(message: String): String =
    page("Something's off", "/") {
        h1 { +"That didn't work" }
        p { +message }
        p { a("/") { +"Back to Today" } }
    }

/** A form that is one button, or more with [extra]. */
fun FlowContent.action(
    path: String,
    label: String,
    back: String,
    vararg fields: Pair<String, String>,
    classes: String = "quiet",
    extra: FORM.() -> Unit = {},
) {
    form(path, method = FormMethod.post, classes = "action") {
        hiddenInput(name = "back") { value = back }
        fields.forEach { (name, v) -> hiddenInput(name = name) { value = v } }
        extra()
        button(type = ButtonType.submit, classes = classes) { +label }
    }
}
