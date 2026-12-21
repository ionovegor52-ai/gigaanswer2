package com.example.gigaanswer

import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private val OAUTH = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
    private val API = "https://gigachat.devices.sberbank.ru/api/v1"
    private val MODEL = "GigaChat-2"
    private val VISIBLE = 8
    private val WIDTH = 22

    private val client = OkHttpClient()
    private var photoUri: Uri? = null
    private var lines: List<String> = emptyList()
    private var top = 0

    private lateinit var keyInput: EditText
    private lateinit var textInput: EditText
    private lateinit var status: TextView
    private lateinit var screen: TextView

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        photoUri = uri
        status.text = if (uri != null) "Фото выбрано" else "Фото не выбрано"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        keyInput = findViewById(R.id.keyInput)
        textInput = findViewById(R.id.textInput)
        status = findViewById(R.id.status)
        screen = findViewById(R.id.screen)
        screen.typeface = Typeface.MONOSPACE

        findViewById<Button>(R.id.pickPhoto).setOnClickListener { pickPhoto.launch("image/*") }
        findViewById<Button>(R.id.solve).setOnClickListener { solve() }
        findViewById<Button>(R.id.up).setOnClickListener { top = maxOf(0, top - 1); render() }
        findViewById<Button>(R.id.down).setOnClickListener {
            top = minOf(maxOf(0, lines.size - VISIBLE), top + 1); render()
        }
    }

    private fun solve() {
        val key = keyInput.text.toString().trim()
        val text = textInput.text.toString().trim()
        val uri = photoUri

        if (key.isEmpty()) { status.text = "Вставь Authorization key"; return }
        if (text.isEmpty() && uri == null) { status.text = "Напиши текст или выбери фото"; return }

        status.text = "Получаю токен..."
        lifecycleScope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    val token = getToken(key)
                    var fileId: String? = null
                    if (uri != null) {
                        withContext(Dispatchers.Main) { status.text = "Загружаю фото..." }
                        fileId = uploadPhoto(token, uri)
                    }
                    withContext(Dispatchers.Main) { status.text = "Жду ответ модели..." }
                    ask(token, text, fileId)
                }
                lines = wrap(answer)
                top = 0
                render()
                status.text = "Готово"
            } catch (e: Exception) {
                status.text = "Ошибка: ${e.message}"
            }
        }
    }

    private fun getToken(key: String): String {
        val req = Request.Builder()
            .url(OAUTH)
            .header("Authorization", "Basic $key")
            .header("RqUID", UUID.randomUUID().toString())
            .post(FormBody.Builder().add("scope", "GIGACHAT_API_PERS").build())
            .build()
        return JSONObject(execute("шаг 1 (токен)", req)).getString("access_token")
    }

    private fun uploadPhoto(token: String, uri: Uri): String {
        val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val mime = contentResolver.getType(uri) ?: "image/jpeg"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("purpose", "general")
            .addFormDataPart("file", "task.jpg", bytes.toRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url("$API/files")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        return JSONObject(execute("шаг 2 (фото)", req)).getString("id")
    }

    private fun ask(token: String, text: String, fileId: String?): String {
        val msg = JSONObject()
            .put("role", "user")
            .put("content", (if (text.isNotEmpty()) "$text\n" else "") +
                "Реши задание. Ответ короткий, на русском, без markdown.")
        if (fileId != null) msg.put("attachments", JSONArray().put(fileId))

        val payload = JSONObject()
            .put("model", MODEL)
            .put("messages", JSONArray().put(msg))

        val req = Request.Builder()
            .url("$API/chat/completions")
            .header("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return JSONObject(execute("шаг 3 (ответ модели)", req))
            .getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }

    private fun execute(step: String, req: Request): String {
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("$step: HTTP ${resp.code} $body")
            return body
        }
    }

    private fun wrap(text: String): List<String> {
        val out = mutableListOf<String>()
        for (para in text.split("\n")) {
            var line = ""
            for (word in para.split(" ")) {
                val candidate = "$line $word".trim()
                if (candidate.length > WIDTH) { out.add(line); line = word } else line = candidate
            }
            out.add(line)
        }
        return out
    }

    private fun render() {
        screen.text = lines.drop(top).take(VISIBLE).joinToString("\n")
            .ifEmpty { "Здесь будет ответ" }
    }
}

