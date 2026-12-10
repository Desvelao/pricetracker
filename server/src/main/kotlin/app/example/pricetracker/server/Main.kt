package app.example.pricetracker.server

import dev.synckit.server.syncServer

/** Configuration comes from environment variables (see server/README.md); `admin ...` runs the admin CLI. */
fun main(args: Array<String>) = syncServer(args) { priceTracker() }
