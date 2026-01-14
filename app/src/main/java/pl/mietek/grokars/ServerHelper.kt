package pl.mietek.grokars

import android.app.Activity
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.IOException

class ServerHelper(private val activity: Activity, private val tts: (String) -> Unit, private val capture: () -> Unit) : NanoHTTPD(8080) {

    override fun serve(session: IHTTPSession): Response {
        val method = session.method
        val uri = session.uri

        return when {
            method == Method.GET && uri == "/snap" -> handleSnapRequest()
            method == Method.POST && uri == "/speak" -> handleSpeakRequest(session)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not Found")
        }
    }

    private fun handleSnapRequest(): Response {
        return try {
            activity.runOnUiThread { capture() }
            newFixedLengthResponse(Response.Status.OK, "text/plain", "Snap request initiated.")
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Error initiating snap: ${e.message}")
        }
    }

    private fun handleSpeakRequest(session: IHTTPSession): Response {
        return try {
            val body = mutableMapOf<String, String>()
            session.parseBody(body)
            val postData = body["postData"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "No body")
            val json = JSONObject(postData)
            val text = json.optString("text", "")
            if (text.isNotEmpty()) {
                tts(text)
            }
            newFixedLengthResponse(Response.Status.OK, "text/plain", "Speak request received.")
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Error processing speak request: ${e.message}")
        }
    }
}