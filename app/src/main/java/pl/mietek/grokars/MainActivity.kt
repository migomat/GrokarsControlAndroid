package pl.mietek.grokars

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var tvStatus: TextView
    private lateinit var tvTranscript: TextView
    private lateinit var etServerIp: EditText
    private lateinit var etNodeMcuIp: EditText
    
    private lateinit var btnContinuous: Button
    private lateinit var btnSingle: Button
    private lateinit var btnStop: Button

    private var isContinuousListening = false
    private val httpClient = OkHttpClient()
    private lateinit var sharedPrefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        sharedPrefs = getSharedPreferences("GrokarsPrefs", Context.MODE_PRIVATE)

        // Inicjalizacja widoków
        tvStatus = findViewById(R.id.tvStatus)
        tvTranscript = findViewById(R.id.tvTranscript)
        etServerIp = findViewById(R.id.etServerIp)
        etNodeMcuIp = findViewById(R.id.etNodeMcuIp)
        
        btnContinuous = findViewById(R.id.btnContinuous)
        btnSingle = findViewById(R.id.btnSingle)
        btnStop = findViewById(R.id.btnStop)

        // Ładowanie zapisanych adresów IP
        etServerIp.setText(sharedPrefs.getString("server_ip", "192.168.1.XXX"))
        etNodeMcuIp.setText(sharedPrefs.getString("nodemcu_ip", "192.168.1.YYY"))

        setupTextWatchers()

        // Inicjalizacja Text-To-Speech
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale("pl", "PL"))
            }
        }

        // Inicjalizacja SpeechRecognizer
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { tvStatus.text = "Słucham..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { tvStatus.text = "Przetwarzam..." }

            override fun onError(error: Int) {
                tvStatus.text = "Błąd mowy"
                if (isContinuousListening) {
                    startVoiceRecognition()
                }
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    val userText = matches[0]
                    tvTranscript.text = "Ty: $userText"
                    sendToRobot(userText)
                } else if (isContinuousListening) {
                    startVoiceRecognition()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        btnSingle.setOnClickListener {
            isContinuousListening = false
            if (checkPermission()) startVoiceRecognition() else requestPermission()
        }

        btnContinuous.setOnClickListener {
            isContinuousListening = true
            if (checkPermission()) startVoiceRecognition() else requestPermission()
        }

        btnStop.setOnClickListener {
            isContinuousListening = false
            speechRecognizer.stopListening()
            speechRecognizer.cancel()
            tvStatus.text = "System Gotowy (Zatrzymano)"
        }
    }

    private fun setupTextWatchers() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                sharedPrefs.edit().apply {
                    putString("server_ip", etServerIp.text.toString().trim())
                    putString("nodemcu_ip", etNodeMcuIp.text.toString().trim())
                    apply()
                }
            }
        }
        etServerIp.addTextChangedListener(watcher)
        etNodeMcuIp.addTextChangedListener(watcher)
    }

    private fun getGrokarsApi(): GrokarsApi? {
        val ip = etServerIp.text.toString().trim()
        if (ip.isEmpty()) return null
        val baseUrl = if (ip.startsWith("http")) ip else "http://$ip:5000/"
        val finalUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return try {
            Retrofit.Builder()
                .baseUrl(finalUrl)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(GrokarsApi::class.java)
        } catch (e: Exception) { null }
    }

    private fun sendToRobot(text: String) {
        val api = getGrokarsApi() ?: return
        tvStatus.text = "Wysyłanie do AI..."
        api.processSpeech(SpeechRequest(text)).enqueue(object : Callback<RobotResponse> {
            override fun onResponse(call: Call<RobotResponse>, response: Response<RobotResponse>) {
                if (response.isSuccessful) {
                    val robotText = response.body()?.response ?: "Brak odpowiedzi"
                    tvTranscript.append("\n\nGROKARS: $robotText")
                    
                    speakOutCleaned(robotText)
                    checkAndSendMovementCommand(robotText)
                    
                    tvStatus.text = "System Gotowy"
                    
                    if (isContinuousListening) {
                        startVoiceRecognition()
                    }
                } else if (isContinuousListening) {
                    startVoiceRecognition()
                }
            }

            override fun onFailure(call: Call<RobotResponse>, t: Throwable) {
                if (isContinuousListening) startVoiceRecognition()
            }
        })
    }

    private fun speakOutCleaned(fullText: String) {
        val lines = fullText.split("\n")
        val cleanedText = lines.filter { !it.trim().startsWith("COMMAND:", ignoreCase = true) }
            .joinToString(" ")
            .replace("*", "")
            .trim()
            
        if (cleanedText.isNotEmpty()) {
            tts.speak(cleanedText, TextToSpeech.QUEUE_FLUSH, null, null)
        }
    }

    private fun checkAndSendMovementCommand(text: String) {
        val lowerText = text.lowercase()
        val command = when {
            lowerText.contains("przód") || lowerText.contains("forward") || lowerText.contains("do przodu") -> "forward"
            lowerText.contains("tył") || lowerText.contains("back") || lowerText.contains("do tyłu") -> "back"
            lowerText.contains("lewo") || lowerText.contains("left") -> "left"
            lowerText.contains("prawo") || lowerText.contains("right") -> "right"
            lowerText.contains("stop") || lowerText.contains("stój") || lowerText.contains("zatrzymaj") -> "stop"
            else -> null
        }

        val ip = etNodeMcuIp.text.toString().trim()
        if (command != null && ip.isNotEmpty()) {
            val url = if (ip.startsWith("http")) "$ip/$command" else "http://$ip/$command"
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    private fun startVoiceRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        speechRecognizer.startListening(intent)
    }

    private fun checkPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun requestPermission() = ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 100)

    override fun onDestroy() {
        super.onDestroy()
        speechRecognizer.destroy()
        tts.shutdown()
    }
}
