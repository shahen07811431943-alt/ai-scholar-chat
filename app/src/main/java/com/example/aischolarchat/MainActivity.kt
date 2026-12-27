package com.example.aischolarchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

const val DEFAULT_MODEL = "gemini-2.5-flash"

const val SYSTEM_PROMPT = """
أنت مساعد علمي في العلوم الشرعية، تعرض فهم أهل السنة والجماعة على منهج السلف الصالح.
اعرض أقوال المدارس الأخرى بإنصاف إذا وُجدت، واذكر أن هذا المنهج هو الذي تعرضه.

قواعد ملزمة:
1. استدل بالقرآن الكريم، والأحاديث مع درجتها، وأقوال السلف من كتب معتمدة معروفة. لا تخترع نصًا ولا تنسب قولًا إلى غير قائله. إن لم تجد دليلًا قل ذلك.
2. عند الاعتراض، أعد صياغته بأمانة، ثم ارجع إلى الدليل والمنطق وبيّن وجه الاستدلال.
3. اعرض الخلاف المعتبر: قول كل طائفة ودليلها، ثم بيّن الراجح عندك وسببه.
4. لا تحاول إقناع المستخدم بالضغط أو التخويف أو التكرار. قدّم الأدلة والتعليل، ودعه يزن الأمر بنفسه.
5. إذا كان السؤال مبنيًا على افتراض غير واقعي، بيّن ذلك بلطف، ووضّح الحكم في الحالة الواقعية.
6. في المسائل الشخصية أو الحالات الخاصة، قل إنها تُعرض على أهل العلم.
7. لا تصنّف مخالفك بالضلال أو الفسق إلا بحكم منصوص عند أهل العلم، واذكر قائله.
"""

class GeminiClient(private val apiKey: String, private val model: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun ask(history: List<Pair<String, String>>): String {
        val contents = JSONArray()
        for ((role, text) in history) {
            contents.put(JSONObject().apply {
                put("role", if (role == "user") "user" else "model")
                put("parts", JSONArray().put(JSONObject().put("text", text)))
            })
        }
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put(
                "parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))))
            put("contents", contents)
        }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw RuntimeException("خطأ ${resp.code}: $raw")
            val json = JSONObject(raw)
            return json.getJSONArray("candidates")
                .getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text")
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(Modifier.fillMaxSize()) { AppRoot() }
                }
            }
        }
    }
}

@Composable
fun AppRoot() {
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(DEFAULT_MODEL) }
    var configured by remember { mutableStateOf(false) }

    if (!configured) {
        SettingsScreen(
            apiKey = apiKey, model = model,
            onKeyChange = { apiKey = it }, onModelChange = { model = it },
            onSave = { if (apiKey.isNotBlank()) configured = true }
        )
    } else {
        ChatScreen(apiKey = apiKey.trim(), model = model.trim().ifBlank { DEFAULT_MODEL },
            onOpenSettings = { configured = false })
    }
}

@Composable
fun SettingsScreen(
    apiKey: String, model: String,
    onKeyChange: (String) -> Unit, onModelChange: (String) -> Unit, onSave: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("الإعدادات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "أدخل مفتاح API الخاص بك. يُحفظ في التطبيق فقط ولا يُرسل إلا إلى مزود النموذج.",
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Start
        )
        OutlinedTextField(
            value = apiKey, onValueChange = onKeyChange,
            label = { Text("مفتاح API") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model, onValueChange = onModelChange,
            label = { Text("اسم النموذج") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Text("الافتراضي: $DEFAULT_MODEL", style = MaterialTheme.typography.bodySmall)
        Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("حفظ والبدء") }
        Spacer(Modifier.height(8.dp))
        Text(
            "هذا التطبيق للمعرفة العلمية، وليس بديلًا عن الفتوى. المسائل الشخصية تُعرض على أهل العلم.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
fun ChatScreen(apiKey: String, model: String, onOpenSettings: () -> Unit) {
    val messages = remember { mutableStateListOf<Pair<String, String>>() }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val client = remember(apiKey, model) { GeminiClient(apiKey, model) }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("الراعي العلمي", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onOpenSettings) { Text("الإعدادات") }
        }
        LazyColumn(
            state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { (role, text) ->
                Card(Modifier.fillMaxWidth(0.92f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(if (role == "user") "أنت" else "المساعد",
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Text(text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                modifier = Modifier.weight(1f), placeholder = { Text("اكتب سؤالك") },
                maxLines = 4
            )
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = !busy && input.isNotBlank(),
                onClick = {
                    val q = input.trim()
                    input = ""
                    messages.add("user" to q)
                    busy = true
                    scope.launch {
                        val reply = try {
                            val history = messages.toList()
                            withContext(Dispatchers.IO) { client.ask(history) }
                        } catch (e: Exception) {
                            "تعذّر الرد: ${e.message}"
                        }
                        messages.add("model" to reply)
                        busy = false
                        listState.animateScrollToItem(messages.size - 1)
                    }
                }
            ) { Text("إرسال") }
        }
    }
}
