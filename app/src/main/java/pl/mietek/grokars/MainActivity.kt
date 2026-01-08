package pl.mietek.grokars

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var tvStatus: TextView
    private lateinit var tvTranscript: TextView
    private lateinit var etServerIp: EditText
    private lateinit var etNodeMcuIp: EditText
    private lateinit var switchVision: Switch
    private lateinit var ivThumbnail: ImageView
    
    private lateinit var btnContinuous: Button
    private lateinit var btnSingle: Button
    private lateinit var btnStop: Button

    private var isContinuousListening = false
    private val httpClient = OkHttpClient()
    private lateinit var sharedPrefs: SharedPreferences
    
    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService
    private var webServer: GrokarsWebServer? = null

    private val inactivityHandler = Handler(Looper.getMainLooper())
    private val turnScreenOffRunnable = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private val INACTIVITY_TIMEOUT = 2 * 60 * 1000L // 2 minuty

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        sharedPrefs = getSharedPreferences("GrokarsPrefs", Context.MODE_PRIVATE)
        cameraExecutor = Executors.newSingleThreadExecutor()

        // Inicjalizacja widoków
        tvStatus = findViewById(R.id.tvStatus)
        tvTranscript = findViewById(R.id.tvTranscript)
        etServerIp = findViewById(R.id.etServerIp)
        etNodeMcuIp = findViewById(R.id.etNodeMcuIp)
        switchVision = findViewById(R.id.switchVision)
        ivThumbnail = findViewById(R.id.ivThumbnail)
        
        btnContinuous = findViewById(R.id.btnContinuous)
        btnSingle = findViewById(R.id.btnSingle)
        btnStop = findViewById(R.id.btnStop)

        etServerIp.setText(sharedPrefs.getString("server_ip", "192.168.1.XXX"))
        etNodeMcuIp.setText(sharedPrefs.getString("nodemcu_ip", "192.168.1.YYY"))
        switchVision.isChecked = sharedPrefs.getBoolean("vision_enabled", false)

        setupTextWatchers()
        
        switchVision.setOnCheckedChangeListener { _, isChecked ->
            sharedPrefs.edit().putBoolean("vision_enabled", isChecked).apply()
            if (isChecked && !checkCameraPermission()) requestCameraPermission() else startCamera()
        }

        if (switchVision.isChecked && checkCameraPermission()) startCamera()

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts.setLanguage(Locale("pl", "PL"))
        }

        setupSpeechRecognizer()
        setupButtons()
        startWebServer()
        resetInactivityTimer()
    }
    
    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { tvStatus.text = "Słucham..." }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { tvStatus.text = "Przetwarzam..." }
            override fun onError(error: Int) {
                if (isContinuousListening) startVoiceRecognition()
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) {
                    processSpeechWithVision(matches[0])
                } else if (isContinuousListening) {
                    startVoiceRecognition()
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun setupButtons() {
        btnSingle.setOnClickListener {
            isContinuousListening = false
            if (checkAudioPermission()) startVoiceRecognition() else requestAudioPermission()
        }
        btnContinuous.setOnClickListener {
            isContinuousListening = true
            if (checkAudioPermission()) startVoiceRecognition() else requestAudioPermission()
        }
        btnStop.setOnClickListener {
            isContinuousListening = false
            speechRecognizer.stopListening()
            tvStatus.text = "Zatrzymano"
        }
    }
    
    private fun startWebServer() {
        try {
            webServer = GrokarsWebServer { 
                runOnUiThread { triggerRemoteCapture() }
            }
            webServer?.start()
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    fun triggerRemoteCapture() {
        resetInactivityTimer()
        if (switchVision.isChecked) {
            processSpeechWithVision("zdalne wyzwolenie")
        } else {
            Toast.makeText(this, "Vision is disabled", Toast.LENGTH_SHORT).show()
        }
    }

    private fun processSpeechWithVision(text: String) {
        resetInactivityTimer()
        runOnUiThread { tvTranscript.text = "Ty: $text" }
        if (switchVision.isChecked && imageCapture != null) {
            tvStatus.text = "Robię zdjęcie..."
            imageCapture?.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = imageProxyToBitmap(image)
                    image.close()
                    runOnUiThread { 
                        ivThumbnail.setImageBitmap(bitmap)
                        sendToRobot(text, bitmapToBase64(bitmap)) 
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Błąd kamery", Toast.LENGTH_SHORT).show()
                        sendToRobot(text, null)
                    }
                }
            })
        } else {
            sendToRobot(text, null)
        }
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val scaled = Bitmap.createScaledBitmap(bitmap, 640, 480, true)
        val matrix = Matrix()
        matrix.postRotate(image.imageInfo.rotationDegrees.toFloat())
        return Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
    }

    private fun bitmapToBase64(bitmap: Bitmap): String {
        val outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 70, outputStream)
        return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            imageCapture = ImageCapture.Builder().build()
            val cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, cameraSelector, imageCapture)
            } catch (e: Exception) {
                Toast.makeText(this, "Nie udało się uruchomić kamery", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun sendToRobot(text: String, imageB64: String?) {
        val api = getGrokarsApi() ?: return
        tvStatus.text = "Wysyłanie do AI..."
        api.processSpeech(SpeechRequest(text, imageB64)).enqueue(object : Callback<RobotResponse> {
            override fun onResponse(call: Call<RobotResponse>, response: Response<RobotResponse>) {
                if (response.isSuccessful) {
                    val robotText = response.body()?.response ?: "Brak odpowiedzi"
                    tvTranscript.append("\n\nGROKARS: $robotText")
                    speakOutCleaned(robotText)
                    checkAndSendMovementCommand(robotText)
                    tvStatus.text = "System Gotowy"
                    if (isContinuousListening) startVoiceRecognition()
                } else if (isContinuousListening) startVoiceRecognition()
            }
            override fun onFailure(call: Call<RobotResponse>, t: Throwable) {
                if (isContinuousListening) startVoiceRecognition()
            }
        })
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
            Retrofit.Builder().baseUrl(finalUrl).addConverterFactory(GsonConverterFactory.create()).build().create(GrokarsApi::class.java)
        } catch (e: Exception) { null }
    }

    private fun speakOutCleaned(fullText: String) {
        val lines = fullText.split("\n")
        val cleanedText = lines.filter { !it.trim().startsWith("COMMAND:", ignoreCase = true) }
            .joinToString(" ")
            .replace("*", "")
            .trim()
        if (cleanedText.isNotEmpty()) tts.speak(cleanedText, TextToSpeech.QUEUE_FLUSH, null, null)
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
            httpClient.newCall(Request.Builder().url(url).build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    private fun startVoiceRecognition() {
        resetInactivityTimer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL")
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        speechRecognizer.startListening(intent)
    }
    
    private fun resetInactivityTimer() {
        inactivityHandler.removeCallbacks(turnScreenOffRunnable)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        inactivityHandler.postDelayed(turnScreenOffRunnable, INACTIVITY_TIMEOUT)
    }

    private fun checkAudioPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun requestAudioPermission() = ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 100)
    private fun checkCameraPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun requestCameraPermission() = ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)

    override fun onDestroy() {
        super.onDestroy()
        webServer?.stop()
        speechRecognizer.destroy()
        tts.shutdown()
        cameraExecutor.shutdown()
        inactivityHandler.removeCallbacks(turnScreenOffRunnable) 
    }
}
