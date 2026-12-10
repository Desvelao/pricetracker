package app.example.pricetracker.server

import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.http.content.staticResources
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route

/**
 * The web app at /web/ (resources `pricetracker-web/`): any user signs in and manages their data, households and
 * price feeds. It is static files only: everything it reads and writes goes through synckit's normal API under /api
 * (sync, spaces, members, invites, feeds), so the server checks it like any phone, and phones get its edits on their
 * next sync.
 * WEB_UI=false turns it off.
 */
object WebUi {
    const val PATH = "/web"
    private const val RESOURCES = "pricetracker-web"

    fun enabled(env: (String) -> String? = System::getenv): Boolean = env("WEB_UI")?.trim()?.lowercase() != "false"

    /** Same policy as synckit's admin and account pages: no inline scripts, nothing from other origins. */
    private val Headers = createRouteScopedPlugin("PriceTrackerWebHeaders") {
        onCall { call ->
            val h = call.response.headers
            h.append(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self' blob:; style-src 'self'; script-src 'self'; " +
                    "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
            )
            h.append("X-Content-Type-Options", "nosniff")
            h.append("Referrer-Policy", "no-referrer")
            h.append("X-Frame-Options", "DENY")
            h.append("Cache-Control", "no-store")
        }
    }

    fun Route.webUi() {
        get(PATH) { call.respondRedirect("$PATH/") }
        route(PATH) {
            install(Headers)
            staticResources("", RESOURCES)
        }
    }
}
