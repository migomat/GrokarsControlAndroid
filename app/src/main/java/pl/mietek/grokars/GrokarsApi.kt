package pl.mietek.grokars

import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST

data class SpeechRequest(
    val text: String,
    val image_b64: String? = null
)

data class RobotResponse(val response: String)

interface GrokarsApi {
    @POST("process")
    fun processSpeech(@Body request: SpeechRequest): Call<RobotResponse>
}
