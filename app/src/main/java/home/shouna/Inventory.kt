package home.shouna

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@Entity(tableName = "places", indices = [Index(value = ["parent", "name"], unique = true)])
data class Place(@PrimaryKey val id: String, val parent: String, val name: String)

@Entity(tableName = "contents", primaryKeys = ["place", "name"],
    foreignKeys = [ForeignKey(entity = Place::class, parentColumns = ["id"], childColumns = ["place"], onDelete = ForeignKey.CASCADE)])
data class Entry(val place: String, val name: String, val photo: String? = null)

@Entity(tableName = "item_photos")
data class ItemPhoto(@PrimaryKey val id: String, val jpeg: ByteArray)

val photoMigration = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE contents ADD COLUMN photo TEXT")
        db.execSQL("CREATE TABLE item_photos (id TEXT NOT NULL PRIMARY KEY, jpeg BLOB NOT NULL)")
    }
}

fun List<Place>.path(id: String): List<Place> {
    val byId = associateBy { it.id }
    return generateSequence(byId[id]) { byId[it.parent] }.take(4).toList().asReversed()
}

@Dao
abstract class Inventory {
    @Insert abstract suspend fun addPhoto(photo: ItemPhoto)
    @Query("SELECT jpeg FROM item_photos WHERE id = :id") abstract suspend fun jpeg(id: String): ByteArray?
    @Query("DELETE FROM item_photos WHERE id NOT IN (SELECT photo FROM contents WHERE photo IS NOT NULL)") abstract suspend fun prunePhotos()
    @Query("SELECT * FROM contents WHERE place = :place AND name = :name") abstract suspend fun entry(place: String,name: String): Entry?
    @Query("SELECT * FROM contents WHERE place = :place") abstract suspend fun boxEntries(place: String): List<Entry>
    @Query("SELECT * FROM places ORDER BY name") abstract fun places(): Flow<List<Place>>
    @Query("SELECT * FROM contents ORDER BY name") abstract fun contents(): Flow<List<Entry>>
    @Query("SELECT * FROM places") abstract suspend fun allPlaces(): List<Place>
    @Query("SELECT * FROM contents") abstract suspend fun allEntries(): List<Entry>
    @Insert abstract suspend fun insertPlace(value: Place)
    @Update abstract suspend fun updatePlace(value: Place)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun addEntries(values: List<Entry>)
    @Query("DELETE FROM contents WHERE place = :id") abstract suspend fun clearBox(id: String)
    @Query("DELETE FROM contents WHERE place = :id AND name = :name") abstract suspend fun removeEntry(id: String, name: String): Int
    @Query("DELETE FROM places") abstract suspend fun clearPlaces()

    @Transaction
    open suspend fun savePlace(existing: Place?, parent: String, raw: String) {
        val name = raw.trim()
        require(name.isNotEmpty()) { "请输入位置名称" }
        val places = allPlaces()
        val depth = places.path(parent).size
        require(parent.isEmpty() || depth in 1..2) { "请选择有效的上级位置" }
        if (existing != null) require(places.path(existing.id).size == depth + 1) { "只能移到同一级的位置" }
        require(places.none { it.parent == parent && it.name == name && it.id != existing?.id }) { "该位置下已有同名记录" }
        val place = Place(existing?.id ?: UUID.randomUUID().toString(), parent, name)
        if (existing == null) insertPlace(place) else updatePlace(place)
    }

    @Transaction
    open suspend fun replaceContents(id: String, names: Set<String>, changes: Map<String, ItemPhoto> = emptyMap()) {
        require(allPlaces().path(id).size == 3) { "请选择一个箱子" }
        val previous = boxEntries(id).associateBy { it.name }
        clearBox(id)
        addEntries(names.map(String::trim).filter(String::isNotEmpty).distinct().map { name ->
            val change = changes[name]
            if (change != null) addPhoto(change)
            Entry(id, name, change?.id ?: previous[name]?.photo)
        })
        prunePhotos()
    }

    @Transaction
    open suspend fun move(entry: Entry, to: String) {
        require(allPlaces().path(to).size == 3 && to != entry.place) { "请选择另一个箱子" }
        val original = requireNotNull(entry(entry.place,entry.name)) { "物品位置已改变" }
        val target = entry(to, entry.name)
        require(original.photo == null || target?.photo == null || original.photo == target.photo) { "目标箱已有同名带照片物品，请选择其他箱子" }
        removeEntry(entry.place, entry.name)
        removeEntry(to, entry.name)
        addEntries(listOf(original.copy(place = to, photo = original.photo ?: target?.photo)))
    }

    @Transaction
    open suspend fun exportJson(): String = JSONObject().apply {
        put("format", "shouna.inventory")
        put("version", 2)
        put("places", JSONArray().apply { allPlaces().forEach { put(JSONArray(listOf(it.id, it.parent, it.name))) } })
        put("contents", JSONArray().apply { allEntries().forEach { put(JSONArray(listOf(it.place, it.name, it.photo))) } })
    }.toString()

    @Transaction
    open suspend fun restore(raw: String) {
        val json = JSONObject(raw)
        require(json.getString("format") == "shouna.inventory" && json.getInt("version") in 1..2) { "不支持的备份格式" }
        val rows = json.getJSONArray("places")
        val places = (0 until rows.length()).map { i -> rows.getJSONArray(i).let { Place(it.getString(0), it.getString(1), it.getString(2)) } }
        val byId = places.associateBy { it.id }
        require(byId.size == places.size && places.all { it.id.isNotBlank() && it.name.isNotBlank() }) { "位置数据无效" }
        fun depth(p: Place): Int {
            var node = p
            var count = 1
            while (node.parent.isNotEmpty()) {
                require(count < 3) { "位置层级无效" }
                node = requireNotNull(byId[node.parent]) { "缺少父级位置" }
                count++
            }
            return count
        }
        val boxes = places.filter { depth(it) == 3 }.map { it.id }.toSet()
        val items = json.getJSONArray("contents")
        val entries = (0 until items.length()).map { i -> items.getJSONArray(i).let { Entry(it.getString(0), it.getString(1), if (json.getInt("version") == 2 && !it.isNull(2)) it.getString(2) else null) } }
        require(entries.all { it.place in boxes && it.name.isNotBlank() }) { "物品关联无效" }
        clearPlaces()
        places.forEach { insertPlace(it) }
        addEntries(entries)
    }
}

@Database(entities = [Place::class, Entry::class, ItemPhoto::class], version = 2, exportSchema = false)
abstract class Store : RoomDatabase() { abstract fun inventory(): Inventory }
