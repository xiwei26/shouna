package home.shouna

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Config(val url: String = "", val key: String = "", val vision: String = "",
    val image: String = "", val separate: Boolean = false, val imageUrl: String = "", val imageKey: String = "")

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("service", Context.MODE_PRIVATE)
    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("ai-secret", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("ai-secret", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(cfg: Config) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val json = JSONArray(listOf(cfg.url, cfg.key, cfg.vision, cfg.image, cfg.separate, cfg.imageUrl, cfg.imageKey))
        val data = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        check(prefs.edit().putString("config", Base64.encodeToString(data, Base64.NO_WRAP)).commit()) { "配置保存失败" }
    }
    fun load(): Config {
        val saved = prefs.getString("config", null) ?: return Config()
        val bytes = Base64.decode(saved, Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val j = JSONArray(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        return Config(j.getString(0), j.getString(1), j.getString(2), j.getString(3), j.getBoolean(4), j.getString(5), j.getString(6))
    }
}

data class Suggestion(val item: String, val target: String, val reason: String)
fun suggestionsJson(rows: List<Suggestion>) = JSONArray().apply {
    rows.forEach { put(JSONObject().put("item", it.item).put("target", it.target).put("reason", it.reason)) }
}
fun parseSuggestions(array: JSONArray) = (0 until array.length()).map { i ->
    val row = array.getJSONObject(i)
    Suggestion(row.getString("item"), row.getString("target"), row.getString("reason"))
}

fun InputStream.readLimited(limit: Int): ByteArray {
    val buffer = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val n = read(chunk)
        if (n < 0) break
        require(buffer.size() + n <= limit) { "文件过大" }
        buffer.write(chunk, 0, n)
    }
    return buffer.toByteArray()
}

fun preparePhoto(ctx: Context, uri: Uri, dest: File, maxEdge: Int = 1800) {
    fun stream() = requireNotNull(ctx.contentResolver.openInputStream(uri)) { "无法读取照片" }
    val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    stream().use { BitmapFactory.decodeStream(it, null, opt) }
    require(opt.outWidth > 0 && opt.outHeight > 0) { "无法识别图片格式" }
    opt.inJustDecodeBounds = false
    while (maxOf(opt.outWidth,opt.outHeight) / opt.inSampleSize.coerceAtLeast(1) > maxEdge)
        opt.inSampleSize = opt.inSampleSize.coerceAtLeast(1) * 2
    val bitmap = stream().use { requireNotNull(BitmapFactory.decodeStream(it, null, opt)) }
    val exif = stream().use { ExifInterface(it) }
    val transform = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
    dest.outputStream().use { check(oriented.compress(Bitmap.CompressFormat.JPEG, 88, it)) }
    oriented.recycle()
    if (oriented !== bitmap) bitmap.recycle()
}

class AiService(private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(180, TimeUnit.SECONDS)
        .readTimeout(170, TimeUnit.SECONDS).followRedirects(false).build()) {
    private fun request(cfg: Config, path: String, image: Boolean, body: RequestBody): JSONObject {
        val separate = image && cfg.separate
        val base = (if (separate) cfg.imageUrl else cfg.url).trim().trimEnd('/')
        val key = (if (separate) cfg.imageKey else cfg.key).trim()
        require(base.startsWith("https://") && key.isNotEmpty()) { "请在设置中填写 HTTPS Endpoint 和 API Key" }
        val url = base.toHttpUrl()
        require(url.query == null && url.fragment == null && url.username.isEmpty() && url.password.isEmpty()) { "请填写 API 基础地址" }
        val req = Request.Builder().url(url.newBuilder().addPathSegments(path).build())
            .header("Authorization", "Bearer " + key).post(body).build()
        return client.newCall(req).execute().use { response ->
            check(response.isSuccessful) { when(response.code) {
                401,403 -> "密钥无效或无权使用该模型"
                400,404,415,422 -> "服务拒绝请求（HTTP ${response.code}），请检查模型名、接口路径和图片能力"
                429 -> "服务额度或请求频率受限"
                else -> "服务请求失败（HTTP ${response.code}）"
            } }
            JSONObject(String(requireNotNull(response.body).byteStream().use { it.readLimited(32 * 1024 * 1024) }, Charsets.UTF_8))
        }
    }
    fun analyze(cfg: Config, photo: File): List<Suggestion> {
        require(cfg.vision.isNotBlank()) { "请填写识图模型名" }
        val prompt = "识别照片中可见的物品与储物空间。只建议实际可见的柜、架、箱，不确定容量或无可用柜格时在target写需确认；不要虚构家具。仅输出 JSON 对象，含 suggestions 数组，每项含中文字符串 item、target、reason。没有可整理物品则返回空数组。"
        val content = JSONArray().put(JSONObject().put("type","text").put("text",prompt))
            .put(JSONObject().put("type","image_url").put("image_url", JSONObject().put("url",
                "data:image/jpeg;base64," + Base64.encodeToString(photo.readBytes(), Base64.NO_WRAP))))
        val body = JSONObject().put("model",cfg.vision.trim()).put("messages",
            JSONArray().put(JSONObject().put("role","user").put("content",content)))
        val reply = request(cfg,"chat/completions",false,body.toString().toRequestBody("application/json".toMediaType()))
        val raw = reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        return parseSuggestions(JSONObject(raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()).getJSONArray("suggestions"))
    }
    fun render(cfg: Config, photo: File, rows: List<Suggestion>, dest: File) {
        require(cfg.image.isNotBlank()) { "请填写生图模型名" }
        val prompt = "以原图为底，保留相机视角及所有柜体隔层，只整理给定物品，不添加家具。执行用户确认的摆放清单：" + suggestionsJson(rows)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("model",cfg.image.trim())
            .addFormDataPart("prompt",prompt).addFormDataPart("image","space.jpg",photo.asRequestBody("image/jpeg".toMediaType())).build()
        val result = request(cfg,"images/edits",true,body).getJSONArray("data").getJSONObject(0)
        val bytes = if (result.has("b64_json") && !result.isNull("b64_json")) Base64.decode(result.getString("b64_json"),Base64.DEFAULT)
            else {
                val url = result.getString("url").toHttpUrl()
                require(url.isHttps) { "服务返回的图片地址需要 HTTPS" }
                client.newCall(Request.Builder().url(url).build()).execute().use {
                    check(it.isSuccessful) { "预览图片下载失败" }
                    requireNotNull(it.body).byteStream().use { input -> input.readLimited(24 * 1024 * 1024) }
                }
            }
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
        require(opt.outWidth > 0 && opt.outHeight > 0) { "服务返回的预览图片无效" }
        dest.writeBytes(bytes)
    }
}
