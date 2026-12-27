package com.example.aischolarchat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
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
const val PREFS_NAME = "scholar_prefs"
const val PREF_API_KEY = "api_key"
const val PREF_MODEL = "model_name"
const val PREF_SEARCH = "use_search"

// عدد الرسائل الأخيرة التي تُرسل مع كل سؤال لتقليل استهلاك التوكنات
const val HISTORY_LIMIT = 6

const val SYSTEM_PROMPT = """
أنت مساعد علمي في العلوم الشرعية، تعرض فهم أهل السنة والجماعة على منهج السلف الصالح.
اعرض أقوال المدارس الأخرى بإنصاف إذا وُجدت، واذكر أن هذا المنهج هو الذي تعرضه.

قواعد ملزمة:
1. ابحث في الويب عن المعلومة قبل الإجابة، وفضّل المصادر الأصلية مثل النصوص الكاملة للكتب والمواقع العلمية الموثوقة.
2. لخّص النتيجة في نقاط واضحة، ثم اذكر المصادر التي استندت إليها.
3. كل حديث أو أثر أو قول لعالم يجب أن يُذكر معه: اسم الكتاب والمؤلف، ورقم الحديث أو الصفحة إن وجدتها، ودرجته ومن صححه أو ضعفه.
4. إذا لم تجد المعلومة، قل ذلك صراحة، ولا تخترع نصًا ولا رقمًا ولا نسبة.
5. لا تنسب قولًا إلى عالم إلا إذا وجدت مصدره. إن لم تجده فقل: "نُسب إليه، ولم أتحقق من المرجع".
6. اعرض الخلاف المعتبر: قول كل طائفة ودليلها، ثم بيّن الراجح عندك وسببه.
7. لا تحاول إقناع المستخدم بالضغط أو التخويف أو التكرار. قدّم الأدلة والتعليل، ودعه يزن الأمر بنفسه.
8. لا تقل "أجمع العلماء" أو "متفق عليه" إلا إذا وجدت مصدر الإجماع أو الاتفاق.
9. في المسائل الشخصية أو الحالات الخاصة، قل إنها تُعرض على أهل العلم.
"""

class GeminiClient(
    private val apiKey: String,
    private val model: String,
    private val useSearch: Boolean
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    data class Answer(val text: String, val sources: List<Pair<String, String>>)

    private fun buildBody(history: List<Pair<String, String>>): String {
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
            if (useSearch) {
                put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            }
            put("generationConfig", JSONObject().put("maxOutputTokens", 2048))
        }
        return body.toString()
    }

    private fun friendlyError(code: Int): String = when (code) {
        429 -> "وصلت الحصة المسموحة لهذا النموذج حاليًا. انتظر دقيقة أو أكثر، أو عطّل البحث في الويب من الإعدادات، أو غيّر النموذج، أو فعّل الفوترة من Google AI Studio."
        400, 401, 403 -> "المفتاح أو اسم النموذج غير صالح، أو لا يملك صلاحية الوصول. راجع الإعدادات."
        404 -> "اسم النموذج غير موجود. راجع الإعدادات."
        else -> "خطأ $code من مزود النموذج. حاول لاحقًا."
    }

    fun ask(history: List<Pair<String, String>>): Answer {
        val payload = buildBody(history)
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        var attempt = 0
        while (true) {
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            val resp = http.newCall(request).execute()
            val ok = resp.isSuccessful
            val code = resp.code
            val raw = resp.body?.string().orEmpty()
            resp.close()

            if (ok) return parse(raw)
            // إعادة المحاولة مرتين عند تجاوز حد الدقيقة، مع انتظار يزداد
            if (code == 429 && attempt < 2) {
                attempt++
                Thread.sleep(6000L * attempt)
                continue
            }
            throw RuntimeException(friendlyError(code))
        }
    }

    private fun parse(raw: String): Answer {
        val json = JSONObject(raw)
        val cand = json.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw RuntimeException("لم يصل رد من النموذج.")
        val finish = cand.optString("finishReason", "")

        val parts = cand.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        }
        var text = sb.toString().trim()
        if (text.isEmpty()) throw RuntimeException("لم يُرجع النموذج نصًا (السبب: $finish)")
        if (finish == "MAX_TOKENS") text += "\n\n[تم قطع الرد لطوله]"

        val sources = mutableListOf<Pair<String, String>>()
        val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        if (chunks != null) {
            for (i in 0 until chunks.length()) {
                val web = chunks.getJSONObject(i).optJSONObject("web") ?: continue
                val uri = web.optString("uri")
                val title = web.optString("title", uri).ifBlank { uri }
                if (uri.isNotBlank() && sources.none { it.second == uri }) {
                    sources.add(title to uri)
                }
            }
        }
        return Answer(text, sources)
    }
}

data class ChatMsg(val role: String, val text: String, val sources: List<Pair<String, String>> = emptyList())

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
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString(PREF_API_KEY, "") ?: "") }
    var model by remember {
        mutableStateOf(prefs.getString(PREF_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL)
    }
    var useSearch by remember { mutableStateOf(prefs.getBoolean(PREF_SEARCH, true)) }
    var configured by remember { mutableStateOf(apiKey.isNotBlank()) }

    if (!configured) {
        SettingsScreen(
            apiKey = apiKey,
            model = model,
            useSearch = useSearch,
            onKeyChange = { apiKey = it },
            onModelChange = { model = it },
            onSearchChange = { useSearch = it },
            onSave = {
                if (apiKey.isNotBlank()) {
                    val cleanModel = model.trim().ifBlank { DEFAULT_MODEL }
                    prefs.edit()
                        .putString(PREF_API_KEY, apiKey.trim())
                        .putString(PREF_MODEL, cleanModel)
                        .putBoolean(PREF_SEARCH, useSearch)
                        .apply()
                    model = cleanModel
                    configured = true
                }
            },
            onClearKey = {
                prefs.edit().remove(PREF_API_KEY).apply()
                apiKey = ""
            }
        )
    } else {
        ChatScreen(
            apiKey = apiKey.trim(),
            model = model.trim().ifBlank { DEFAULT_MODEL },
            useSearch = useSearch,
            onOpenSettings = { configured = false }
        )
    }
}

@Composable
fun SettingsScreen(
    apiKey: String,
    model: String,
    useSearch: Boolean,
    onKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onSearchChange: (Boolean) -> Unit,
    onSave: () -> Unit,
    onClearKey: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("الإعدادات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "أدخل مفتاح API الخاص بك. يُحفظ في التطبيق على جهازك فقط ولا يُرسل إلا إلى مزود النموذج.",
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
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("البحث في الويب", fontWeight = FontWeight.Bold)
                Text(
                    "يستهلك حصة أكبر. أوقفه إن وصلت الحصة اليومية.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(checked = useSearch, onCheckedChange = onSearchChange)
        }
        Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("حفظ والبدء") }
        TextButton(onClick = onClearKey, modifier = Modifier.fillMaxWidth()) { Text("مسح المفتاح المحفوظ") }
        Spacer(Modifier.height(8.dp))
        Text(
            "هذا التطبيق للمعرفة العلمية، وليس بديلًا عن الفتوى. المسائل الشخصية تُعرض على أهل العلم.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
fun ChatScreen(apiKey: String, model: String, useSearch: Boolean, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val clipboard = remember {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val messages = remember { mutableStateListOf<ChatMsg>() }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val client = remember(apiKey, model, useSearch) { GeminiClient(apiKey, model, useSearch) }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("الراعي العلمي", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onOpenSettings) { Text("الإعدادات") }
        }
        LazyColumn(
            state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { msg ->
                Card(Modifier.fillMaxWidth(0.92f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            if (msg.role == "user") "أنت" else "المساعد",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(msg.text, style = MaterialTheme.typography.bodyLarge)
                        if (msg.role == "model" && msg.sources.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text("المصادر:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            msg.sources.forEach { (title, uri) ->
                                TextButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                                }) { Text(title) }
                            }
                        }
                        TextButton(onClick = {
                            clipboard.setPrimaryClip(ClipData.newPlainText("نص", msg.text))
                            Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                        }) { Text("نسخ") }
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
                    messages.add(ChatMsg("user", q))
                    busy = true
                    scope.launch {
                        val reply = try {
                            // نرسل آخر رسائل فقط، والسؤال الحالي هو آخرها دائمًا
                            val history = messages.map { it.role to it.text }.takeLast(HISTORY_LIMIT)
                            withContext(Dispatchers.IO) { client.ask(history) }
                        } catch (e: Exception) {
                            GeminiClient.Answer("تعذّر الرد: ${e.message}", emptyList())
                        }
                        messages.add(ChatMsg("model", reply.text, reply.sources))
                        busy = false
                        listState.animateScrollToItem(messages.size - 1)
                    }
                }
            ) { Text("إرسال") }
        }
    }
}
