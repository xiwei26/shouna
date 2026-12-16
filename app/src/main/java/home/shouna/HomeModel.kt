package home.shouna

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Draft(val photo: String = "", val rows: List<Suggestion> = emptyList(), val preview: String = "", val analyzed: Boolean = false)

class HomeModel(val app: Application) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app, Store::class.java, "shouna.db").addMigrations(photoMigration).build()
    val inventory = db.inventory()
    private val settings = Settings(app)
    private val service = AiService()
    private val history = app.getSharedPreferences("ai-draft", 0)
    val photos = File(app.filesDir, "photos").apply { mkdirs() }
    var message by mutableStateOf("")
    var busy by mutableStateOf("")
        private set
    var config by mutableStateOf(runCatching { settings.load() }.getOrElse {
        message = "无法读取 AI 配置，请重新填写"; Config()
    })
        private set
    var draft by mutableStateOf(runCatching {
        val j = JSONObject(history.getString("latest", "{}") ?: "{}")
        Draft(j.optString("photo"),parseSuggestions(j.optJSONArray("rows") ?: JSONArray()),j.optString("preview"),j.optBoolean("analyzed"))
    }.getOrDefault(Draft()))
        private set

    fun job(label: String, block: suspend () -> Unit) {
        if (busy.isNotEmpty()) return
        busy = label
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val detail = when(e) {
                    is java.net.SocketTimeoutException -> "服务响应超时，请重试"
                    is java.io.IOException -> "读取或连接失败，请检查文件、网络和服务地址"
                    is org.json.JSONException -> "数据格式不符合预期"
                    else -> e.localizedMessage ?: "操作失败"
                }
                message = "$label：$detail"
            } finally { busy = "" }
        }
    }
    fun saveConfig(value: Config) = job("保存配置") {
        withContext(Dispatchers.IO) { settings.save(value) }
        config = value
        message = "配置已保存"
    }
    private fun update(next: Draft) {
        val old = draft
        val j = JSONObject().put("photo",next.photo).put("preview",next.preview)
            .put("rows",suggestionsJson(next.rows)).put("analyzed",next.analyzed)
        check(history.edit().putString("latest",j.toString()).commit()) { "保存整理方案失败" }
        draft = next
        listOf(old.photo,old.preview).filter { it.isNotEmpty() && it != next.photo && it != next.preview }
            .forEach { File(photos,it).delete() }
    }
    private fun newFile() = File(photos,UUID.randomUUID().toString() + ".jpg")
    fun selectPhoto(uri: Uri) = job("读取照片") {
        val dest = newFile()
        withContext(Dispatchers.IO) { preparePhoto(app,uri,dest) }
        update(Draft(photo = dest.name))
    }
    fun analyze() = job("分析照片") {
        val rows = withContext(Dispatchers.IO) { service.analyze(config,File(photos,draft.photo)) }
        update(draft.copy(rows = rows, analyzed = true, preview = ""))
    }
    fun editRows(rows: List<Suggestion>) { if (busy.isEmpty()) update(draft.copy(rows = rows,preview = "")) }
    fun render() = job("生成整理预览") {
        val file = newFile()
        withContext(Dispatchers.IO) { service.render(config,File(photos,draft.photo),draft.rows,file) }
        update(draft.copy(preview = file.name))
    }
    fun test(cfg: Config, image: Boolean) = job(if (image) "测试生图" else "测试识图") {
        withContext(Dispatchers.IO) {
            val photo = File.createTempFile("test-", ".jpg", app.cacheDir)
            val output = File.createTempFile("test-", ".png", app.cacheDir)
            try {
                val sample = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
                sample.eraseColor(Color.LTGRAY)
                photo.outputStream().use { sample.compress(Bitmap.CompressFormat.JPEG,85,it) }
                sample.recycle()
                if (image) service.render(cfg,photo,listOf(Suggestion("背景","保留原位","测试")),output)
                else service.analyze(cfg,photo)
            } finally { photo.delete(); output.delete() }
        }
        message = if (image) "生图接口测试通过" else "识图接口测试通过"
    }
    fun export(uri: Uri) = job("导出收纳记录") {
        withContext(Dispatchers.IO) { requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use { db.writeBackup(it) } }
        message = "收纳记录已导出"
    }
    fun restore(uri: Uri) = job("恢复备份") {
        withContext(Dispatchers.IO) { requireNotNull(app.contentResolver.openInputStream(uri)).use { db.readBackup(it) } }
        message = "收纳记录已恢复"
    }
    override fun onCleared() { db.close(); super.onCleared() }
}
