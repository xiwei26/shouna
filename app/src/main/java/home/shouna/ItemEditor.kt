package home.shouna

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun ItemThumbnail(vm: HomeModel, id: String?, staged: File? = null) {
    if (id == null && staged == null) return
    val bitmap by produceState<android.graphics.Bitmap?>(null,id,staged) {
        value = withContext(Dispatchers.IO) {
            val options = BitmapFactory.Options().apply { inSampleSize = 2 }
            if (staged != null) BitmapFactory.decodeFile(staged.path,options)
            else vm.inventory.jpeg(requireNotNull(id))?.let { BitmapFactory.decodeByteArray(it,0,it.size,options) }
        }
    }
    bitmap?.let { Image(it.asImageBitmap(),"物品照片",Modifier.padding(end=8.dp).size(52.dp).clip(RoundedCornerShape(8.dp)),contentScale=ContentScale.Crop) }
}

@Composable
fun ItemEditor(vm: HomeModel, box: String, own: List<Entry>, all: List<Entry>, close: () -> Unit) {
    var selected by rememberSaveable(box) { mutableStateOf(ArrayList(own.map { it.name })) }
    var added by rememberSaveable(box) { mutableStateOf(arrayListOf<String>()) }
    var name by rememberSaveable { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf("") }
    var changes by rememberSaveable { mutableStateOf(hashMapOf<String,String>()) }
    val session = rememberSaveable { UUID.randomUUID().toString() }
    val dir = remember(session) { File(vm.app.cacheDir,"camera/item-$session").apply { mkdirs() } }
    val capture = File(dir,"capture.jpg")
    val captureUri = FileProvider.getUriForFile(vm.app,vm.app.packageName+".photos",capture)
    val ready = vm.busy.isEmpty()

    fun finish() {
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
        close()
    }
    fun receive(uri: Uri?) {
        val forName = pending
        pending = ""
        if (uri == null || forName.isBlank()) return
        vm.job("读取物品照片") {
            val photo = File.createTempFile("item-", ".jpg", dir)
            withContext(Dispatchers.IO) { preparePhoto(vm.app,uri,photo,768) }
            val previous = changes[forName]
            changes = HashMap(changes).apply { put(forName,photo.name) }
            previous?.let { File(dir,it).delete() }
            selected = ArrayList((selected + forName).distinct())
            added = ArrayList((added + forName).distinct())
            if (name.trim() == forName) name = ""
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { receive(if(it) captureUri else null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { receive(it) }
    var menu by remember { mutableStateOf("") }
    @Composable fun photoButton(n: String, hasPhoto: Boolean) {
        Box {
            TextButton(enabled=ready && n.isNotBlank(),onClick={menu=n}) { Text(if(hasPhoto) "换照片" else "加照片") }
            DropdownMenu(expanded=menu==n && n.isNotBlank(),onDismissRequest={menu=""}) {
                DropdownMenuItem(text={Text("拍照")},onClick={
                    menu=""; pending=n
                    runCatching { camera.launch(captureUri) }.onFailure { pending="";vm.message="无法打开系统相机" }
                })
                DropdownMenuItem(text={Text("从相册选择")},onClick={
                    menu="";pending=n
                    runCatching { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        .onFailure { pending="";vm.message="无法打开相册" }
                })
            }
        }
    }
    DialogForm("编辑箱内物品",{if(ready) finish()},{
        val names = (selected + name.trim()).filter { it.isNotBlank() }.toSet()
        vm.job("保存物品") {
            val photos = withContext(Dispatchers.IO) { changes.filterKeys { it in names }.mapValues { (_,file) ->
                ItemPhoto(UUID.randomUUID().toString(),File(dir,file).readBytes())
            } }
            vm.inventory.replaceContents(box,names,photos)
            finish()
        }
    },ready) {
        (all.map { it.name } + added + selected).distinct().sorted().forEach { n ->
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(n in selected,onCheckedChange={checked -> selected=ArrayList(if(checked) selected+n else selected-n)},enabled=ready)
                val photo = own.firstOrNull { it.name == n }?.photo
                ItemThumbnail(vm,photo,changes[n]?.let { File(dir,it) })
                Text(n,Modifier.weight(1f))
                if(n in selected) photoButton(n,photo!=null || changes.containsKey(n))
            }
        }
        OutlinedTextField(name,{name=it},label={Text("新物品名称")},singleLine=true,enabled=ready)
        Row {
            TextButton(enabled=ready && name.isNotBlank(),onClick={
                val n=name.trim()
                added=ArrayList((added+n).distinct()); selected=ArrayList((selected+n).distinct()); name=""
            }) { Text("加入选择") }
            if(name.isNotBlank() && name.trim() !in selected) photoButton(name.trim(),false)
        }
    }
}
