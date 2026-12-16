package home.shouna

import android.graphics.Bitmap
import android.util.Base64
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun moveExportAndRestore() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,Store::class.java).build()
        try {
            val dao = db.inventory()
            suspend fun place(name: String, parent: String = ""): Place {
                dao.savePlace(null,parent,name)
                return dao.allPlaces().single { it.name == name && it.parent == parent }
            }
            val bed = place("床下",place("次卧").id)
            val shelf = place("衣柜",place("主卧").id)
            val box = place("左上角箱",bed.id)
            val second = place("左上角箱",shelf.id)
            dao.replaceContents(box.id,setOf("冬衣","玩具"))
            dao.replaceContents(second.id,setOf("玩具"))
            assertEquals(2,dao.allEntries().count { it.name == "玩具" })
            dao.move(Entry(box.id,"玩具"),second.id)
            dao.savePlace(box,shelf.id,"换季箱")
            assertEquals(listOf("主卧","衣柜","换季箱"),dao.allPlaces().path(box.id).map { it.name })
            val backup = dao.exportJson()
            dao.clearPlaces()
            dao.restore(backup)
            val expected = setOf(Entry(box.id,"冬衣"),Entry(second.id,"玩具"))
            assertEquals(expected,dao.allEntries().toSet())
            val bad = JSONObject(backup)
            val rows = bad.getJSONArray("places")
            val duplicate = rows.getJSONArray(0)
            rows.put(JSONArray(listOf("bad-id",duplicate.getString(1),duplicate.getString(2))))
            assertTrue(runCatching { dao.restore(bad.toString()) }.isFailure)
            assertEquals(expected,dao.allEntries().toSet())
        } finally { db.close() }
    }

    @Test fun itemPhotoFollowsContentsAndBackup() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context,Store::class.java).build()
        try {
            val dao = db.inventory()
            listOf(Place("r","","次卧"),Place("a","r","床下"),Place("b","a","左箱"),Place("c","a","右箱")).forEach { dao.insertPlace(it) }
            val bitmap = Bitmap.createBitmap(40,32,Bitmap.Config.ARGB_8888)
            val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG,85,it) }.toByteArray()
            bitmap.recycle()
            dao.replaceContents("b",setOf("玩具"),mapOf("玩具" to ItemPhoto("photo1",bytes)))
            dao.replaceContents("b",setOf("玩具","冬衣"))
            dao.replaceContents("c",setOf("玩具"))
            dao.move(Entry("b","玩具"),"c")
            val out = java.io.ByteArrayOutputStream()
            db.writeBackup(out)
            dao.replaceContents("c",emptySet())
            assertNull(dao.jpeg("photo1"))
            db.readBackup(out.toByteArray().inputStream())
            assertEquals("photo1",dao.entry("c","玩具")?.photo)
            assertArrayEquals(bytes,dao.jpeg("photo1"))
            assertNull(dao.entry("b","冬衣")?.photo)
        } finally { db.close() }
    }

    @Test fun aiRequestsCarryPhotoAndEditedPlacement() {
        val config=Config("https://vision.invalid/v1","test-key","vision","editor",true,"https://images.invalid/v1","other-key")
        val file=File.createTempFile("test-photo",".jpg",context.cacheDir)
        val out=File.createTempFile("test-result",".png",context.cacheDir)
        try {
            val bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,85,it) };bitmap.recycle()
            var calls=0
            val client=OkHttpClient.Builder().addInterceptor { chain ->
                val req=chain.request()
                val isEdit=req.url.encodedPath=="/v1/images/edits"
                val data=okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
                val json=if(isEdit) {
                    assertEquals("images.invalid",req.url.host)
                    assertEquals("Bearer other-key",req.header("Authorization"))
                    assertTrue(data.contains("换季箱") && data.contains("space.jpg"))
                    JSONObject().put("data",JSONArray().put(JSONObject().put("b64_json",Base64.encodeToString(file.readBytes(),Base64.NO_WRAP))))
                } else {
                    assertEquals("/v1/chat/completions",req.url.encodedPath)
                    val contentParts = JSONObject(data).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                    val imageUrl = contentParts.getJSONObject(1).getJSONObject("image_url").getString("url")
                    assertTrue(imageUrl.startsWith("data:image/jpeg;base64,"))
                    val content=JSONObject().put("suggestions",suggestionsJson(listOf(Suggestion("毛衣","衣柜","叠放"))))
                    JSONObject().put("choices",JSONArray().put(JSONObject().put("message",JSONObject().put("content",content.toString()))))
                }
                calls++
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(json.toString().toResponseBody()).build()
            }.build()
            val api=AiService(client)
            val rows=api.analyze(config,file)
            api.render(config,file,rows.map { it.copy(target="换季箱") },out)
            assertArrayEquals(file.readBytes(),out.readBytes())
            assertEquals(2,calls)
        } finally { file.delete();out.delete() }
    }
}
