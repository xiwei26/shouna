package home.shouna

import androidx.room.withTransaction
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

suspend fun Store.writeBackup(stream: OutputStream) = withTransaction {
    val dao = inventory()
    ZipOutputStream(stream.buffered()).use { zip ->
        zip.putNextEntry(ZipEntry("inventory.json"))
        zip.write(dao.exportJson().toByteArray())
        zip.closeEntry()
        dao.allEntries().mapNotNull { it.photo }.distinct().forEach { id ->
            zip.putNextEntry(ZipEntry("photos/$id.jpg"))
            zip.write(requireNotNull(dao.jpeg(id)) { "找不到物品照片" })
            zip.closeEntry()
        }
    }
}

suspend fun Store.readBackup(stream: InputStream) = withTransaction {
    val dao = inventory()
    val input = stream.buffered()
    input.mark(4)
    val archive = input.read() == 0x50 && input.read() == 0x4b
    input.reset()
    dao.clearPlaces()
    dao.prunePhotos()
    if (archive) {
        ZipInputStream(input).use { zip ->
            require(zip.nextEntry?.name == "inventory.json") { "无效的收纳备份" }
            dao.restore(String(zip.readLimited(16 * 1024 * 1024), Charsets.UTF_8))
            val needed = dao.allEntries().mapNotNull { it.photo }.associateBy { "photos/$it.jpg" }.toMutableMap()
            while (true) {
                val file = zip.nextEntry ?: break
                val id = requireNotNull(needed.remove(file.name)) { "备份包含未知照片" }
                val bytes = zip.readLimited(1024 * 1024)
                val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                require(options.outMimeType == "image/jpeg" && options.outWidth in 1..768 && options.outHeight in 1..768) { "照片数据损坏" }
                dao.addPhoto(ItemPhoto(id, bytes))
            }
            require(needed.isEmpty()) { "备份缺少物品照片" }
        }
    } else {
        dao.restore(String(input.readLimited(16 * 1024 * 1024), Charsets.UTF_8))
        require(dao.allEntries().none { it.photo != null }) { "含照片的记录需要 ZIP 备份" }
    }
}
