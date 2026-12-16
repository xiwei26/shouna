package home.shouna

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable private fun Photo(file:File,label:String,modifier:Modifier=Modifier) {
    val bitmap by produceState<android.graphics.Bitmap?>(null,file.absolutePath){
        value=withContext(Dispatchers.IO) {
            val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(file.path,options)
            var sample=1
            while(maxOf(options.outWidth,options.outHeight)/sample>1800) sample*=2
            options.inJustDecodeBounds=false
            options.inSampleSize=sample
            BitmapFactory.decodeFile(file.path,options)
        }
    }
    Column(modifier) {
        Text(label,style=MaterialTheme.typography.labelMedium)
        bitmap?.let { Image(it.asImageBitmap(),label,Modifier.fillMaxWidth().heightIn(max=280.dp),contentScale=ContentScale.Fit) }
    }
}

@Composable fun AiPage(vm:HomeModel) {
    val ready=vm.busy.isBlank()
    val draft=vm.draft
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri-> if(uri!=null) vm.selectPhoto(uri) }
    val cameraFile=remember { File(File(vm.app.cacheDir,"camera").apply { mkdirs() },"capture.jpg") }
    val cameraUri=remember { FileProvider.getUriForFile(vm.app,vm.app.packageName+".photos",cameraFile) }
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){ ok-> if(ok) vm.selectPhoto(cameraUri) }
    var edit by rememberSaveable { mutableIntStateOf(-1) }
    Page {
        Heading("AI 整理")
        Panel {
            Section("选择空间照片")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled=ready,onClick={runCatching { camera.launch(cameraUri) }.onFailure { vm.message="无法打开系统相机" }}){Text("拍照")}
                OutlinedButton(enabled=ready,onClick={pick.launch("image/*")}){Text("从相册选择")}
            }
            if(draft.photo.isNotEmpty()) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Photo(File(vm.photos,draft.photo),"原图",Modifier.weight(1f))
                    if(draft.preview.isNotEmpty()) Photo(File(vm.photos,draft.preview),"整理预览",Modifier.weight(1f))
                }
                val host=Uri.parse(vm.config.url).host
                Text(if(host==null)"请先在设置中配置 AI 服务" else "分析时发送至 $host",style=MaterialTheme.typography.bodySmall)
                Action(if(draft.analyzed)"重新分析照片" else "分析照片",ready && host!=null){vm.analyze()}
            }
        }
        if(draft.analyzed) {
            Section("摆放建议")
            if(draft.rows.isEmpty()) Text("未识别到可整理的物品，可以换一张照片。")
            draft.rows.forEachIndexed { i,s -> Panel {
                Section(s.item+"  →  "+s.target)
                Text(s.reason)
                TextButton(onClick={edit=i},enabled=ready){Text("修改建议")}
            } }
            if(draft.rows.isNotEmpty()) {
                val imageHost=Uri.parse(if(vm.config.separate) vm.config.imageUrl else vm.config.url).host
                Text("生成预览会将原图和当前清单发送至 " + (imageHost ?: "待配置服务"),style=MaterialTheme.typography.bodySmall)
                Action("生成整理预览",ready && imageHost!=null){vm.render()}
            }
        }
    }
    draft.rows.getOrNull(edit)?.let { row ->
        var item by rememberSaveable(edit){mutableStateOf(row.item)}
        var target by rememberSaveable(edit){mutableStateOf(row.target)}
        var reason by rememberSaveable(edit){mutableStateOf(row.reason)}
        DialogForm("修改摆放建议",{edit=-1},{
            vm.editRows(draft.rows.mapIndexed { i,s -> if(i==edit) Suggestion(item.trim(),target.trim(),reason.trim()) else s });edit=-1
        },ready && item.isNotBlank() && target.isNotBlank()){
            Field("物品",item){item=it};Field("建议位置",target){target=it};Field("理由",reason){reason=it}
        }
    }
}

@Composable private fun Field(label:String,value:String,secret:Boolean=false,change:(String)->Unit) {
    OutlinedTextField(value=value,onValueChange=change,label={Text(label)},singleLine=true,modifier=Modifier.fillMaxWidth(),
        visualTransformation=if(secret) PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable fun SettingsPage(vm:HomeModel) {
    var cfg by remember(vm.config){mutableStateOf(vm.config)}
    val ready=vm.busy.isBlank()
    var importing by rememberSaveable { mutableStateOf("") }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){if(it!=null) vm.export(it)}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){if(it!=null) importing=it.toString()}
    Page {
        Heading("设置")
        Section("AI 服务")
        Panel {
            Field("Endpoint（含 /v1）",cfg.url){cfg=cfg.copy(url=it.trim())}
            Field("API Key",cfg.key,true){cfg=cfg.copy(key=it.trim())}
            Field("识图模型名",cfg.vision){cfg=cfg.copy(vision=it)}
            Field("生图模型名",cfg.image){cfg=cfg.copy(image=it)}
            Row { Checkbox(cfg.separate,{cfg=cfg.copy(separate=it)});Text("单独配置生图服务",Modifier.padding(top=12.dp)) }
            if(cfg.separate) {
                Field("生图 Endpoint",cfg.imageUrl){cfg=cfg.copy(imageUrl=it.trim())}
                Field("生图 API Key",cfg.imageKey,true){cfg=cfg.copy(imageKey=it.trim())}
            }
            Action("保存配置",ready){vm.saveConfig(cfg)}
            Text("测试使用内置样图，服务商可能计费。",style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={vm.test(cfg,false)},enabled=ready){Text("测试识图")}
                OutlinedButton(onClick={vm.test(cfg,true)},enabled=ready){Text("测试生图")}
            }
        }
        Section("备份与恢复")
        Panel {
            Text("备份包含房间、区域、箱子、物品清单及物品照片。AI 照片与密钥仅保存在本机。")
            OutlinedButton(onClick={export.launch("我的收纳-${java.time.LocalDate.now()}.zip")},enabled=ready){Text("导出收纳记录")}
            OutlinedButton(onClick={restore.launch(arrayOf("application/zip","application/x-zip-compressed","application/json","text/plain","application/octet-stream"))},enabled=ready){Text("恢复备份")}
        }
    }
    if(importing.isNotBlank()) DialogForm("替换当前收纳记录？",{importing=""},{
        vm.restore(Uri.parse(importing));importing=""
    },ready){Text("恢复后将使用备份中的位置和物品。需要保留当前记录时，请先导出。")}
}
