package pl.mietek.grokars

import fi.iki.elonen.NanoHTTPD

class GrokarsWebServer(private val onSnap: () -> Unit) : NanoHTTPD(8080) {

    override fun serve(session: IHTTPSession): Response {
        return when {
            session.method == Method.GET && session.uri == "/snap" -> {
                // Wywołaj funkcję zwrotną w MainActivity, aby zrobić zdjęcie
                onSnap()
                newFixedLengthResponse(Response.Status.OK, "text/plain", "Snap command received and is being processed.")
            }
            else -> {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Endpoint not found.")
            }
        }
    }
}