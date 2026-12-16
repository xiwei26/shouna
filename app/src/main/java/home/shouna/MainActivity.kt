package home.shouna

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

private val palette = lightColorScheme(primary=Color(0xFF224E45), onPrimary=Color.White,
    background=Color(0xFFF7F6F0), surface=Color(0xFFF7F6F0), surfaceContainer=Color(0xFFE2EBE4),
    onSurface=Color(0xFF20342F), onBackground=Color(0xFF20342F), secondaryContainer=Color(0xFFCCDCD2))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme=palette) { Home(viewModel()) } }
    }
}

@Composable
private fun Home(vm: HomeModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        if (vm.message.isNotEmpty()) {
            val msg = vm.message
            snack.showSnackbar(msg)
            if (vm.message == msg) vm.message = ""
        }
    }
    val places by remember(vm) { vm.inventory.places() }.collectAsState(emptyList())
    val items by remember(vm) { vm.inventory.contents() }.collectAsState(emptyList())
    Scaffold(snackbarHost={ SnackbarHost(snack) },bottomBar={
        Surface(color=MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                listOf("我的收纳","AI 整理","设置").forEachIndexed { index,label ->
                    FilterChip(selected=tab==index,onClick={tab=index},label={Text(label)})
                }
            }
        }
    }) { inset ->
        Column(Modifier.padding(inset).fillMaxSize().padding(horizontal=20.dp)) {
            if(vm.busy.isNotEmpty()) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(vm.busy,style=MaterialTheme.typography.labelMedium) }
            val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            holder.SaveableStateProvider(tab) {
                when(tab) {
                    0 -> InventoryPage(vm,places,items)
                    1 -> AiPage(vm)
                    else -> SettingsPage(vm)
                }
            }
        }
    }
}
@Composable fun Heading(label: String) { Text(label,style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold) }
@Composable fun Section(label: String) { Text(label,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold) }
@Composable fun Panel(content: @Composable ColumnScope.()->Unit) {
    Surface(color=Color.White,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
    }
}
@Composable fun Page(content: @Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical=16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
}
@Composable fun Action(label: String,enabled: Boolean=true,click:()->Unit) {
    Button(onClick=click,enabled=enabled,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp)) { Text(label) }
}
@Composable fun DialogForm(title:String,close:()->Unit,save:()->Unit,enabled:Boolean=true,body:@Composable ColumnScope.()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp),content=body)
    },confirmButton={TextButton(onClick=save,enabled=enabled){Text("确定")}},
        dismissButton={TextButton(onClick=close){Text("取消")}})
}

@Composable
fun InventoryPage(vm:HomeModel,places:List<Place>,items:List<Entry>) {
    var id by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf("") }
    var moving by rememberSaveable { mutableStateOf("") }
    val path = places.path(id)
    val current = path.lastOrNull()
    val depth = path.size
    val box = depth==3
    val children = places.filter { it.parent==(current?.id ?: "") }
    val own = items.filter { it.place==id }
    val ready = vm.busy.isEmpty()
    val fullName:(String)->String = { place -> places.path(place).joinToString(" › ") { it.name } }
    fun open(place:String) { id=place; query="" }
    BackHandler(enabled=(current!=null || query.isNotBlank()) && dialog.isEmpty()) {
        if(query.isNotEmpty()) query="" else open(current?.parent ?: "")
    }
    Page {
        if(current!=null) TextButton(onClick={open(current.parent)}) { Text("‹  " + (path.dropLast(1).lastOrNull()?.name ?: "我的收纳")) }
        Heading(current?.name ?: "我的收纳")
        if(current!=null) Text(fullName(id),style=MaterialTheme.typography.bodyMedium)
        else OutlinedTextField(value=query,onValueChange={query=it},label={Text("搜索物品或位置")},singleLine=true,modifier=Modifier.fillMaxWidth())
        if(query.isNotBlank() && current==null) {
            val term = query.trim()
            val hits = places.filter { it.name.contains(term,true) || items.any { e->e.place==it.id && e.name.contains(term,true) } }
            Section("搜索结果 · ${hits.size}")
            if(hits.isEmpty()) Text("没有找到匹配的物品或位置")
            hits.forEach { p -> Panel {
                TextButton(onClick={open(p.id)}) { Text(fullName(p.id)) }
                val matches = items.filter { it.place==p.id && (p.name.contains(term,true) || it.name.contains(term,true)) }
                matches.forEach { entry ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        ItemThumbnail(vm,entry.photo)
                        Text(entry.name)
                    }
                }
            } }
        } else {
            if(box) {
                Section("箱内物品 · ${own.size}")
                if(own.isEmpty()) Text("还没有物品，点「编辑内容」开始记录。")
                own.forEach { e -> Panel { Row(verticalAlignment=Alignment.CenterVertically) {
                    ItemThumbnail(vm,e.photo)
                    Text(e.name,Modifier.weight(1f))
                    TextButton(onClick={moving=e.name;dialog="itemMove"},enabled=ready){Text("移动")}
                } } }
                Action("编辑内容",ready){dialog="items"}
            } else {
                val level = listOf("房间","区域","具体位置")[depth]
                Section(level)
                if(children.isEmpty()) Text("还没有${level}，添加后即可记录。")
                children.forEach { p ->
                    Surface(onClick={open(p.id)},shape=RoundedCornerShape(16.dp),color=Color.White,modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Section(p.name)
                            val details=if(depth==2) items.filter { it.place==p.id }.map { it.name }
                                else places.filter { it.parent==p.id }.map { it.name }
                            if(details.isNotEmpty()) Text(details.take(4).joinToString(" · "),style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Action("＋ 添加$level",ready){dialog="new"}
            }
            if(current!=null) Row {
                TextButton(onClick={dialog="rename"},enabled=ready){Text("改名")}
                if(box) TextButton(onClick={dialog="boxMove"},enabled=ready){Text("移动箱子")}
            }
        }
    }
    val close={dialog=""}
    if(dialog=="new" || dialog=="rename") {
        val rename=dialog=="rename"
        var name by rememberSaveable(dialog,id){mutableStateOf(if(rename) current?.name.orEmpty() else "")}
        DialogForm(if(rename)"位置改名" else "添加位置",close,{
            vm.job("保存位置") {
                vm.inventory.savePlace(if(rename) current else null,if(rename) current?.parent.orEmpty() else current?.id.orEmpty(),name)
                close()
            }
        },ready && name.isNotBlank()) { OutlinedTextField(name,{name=it},label={Text("名称")},singleLine=true) }
    }
    if(dialog=="items") {
        ItemEditor(vm,id,own,items,close)
    }
    if(dialog=="itemMove" || dialog=="boxMove") {
        val moveBox=dialog=="boxMove"
        var target by rememberSaveable(dialog){mutableStateOf("")}
        val options=places.filter { places.path(it.id).size==(if(moveBox) 2 else 3) && it.id!=(if(moveBox) current?.parent else id) }
        DialogForm(if(moveBox)"移到哪个区域" else "将「$moving」移到",close,{
            vm.job("移动位置"){
                if(moveBox && current!=null) vm.inventory.savePlace(current,target,current.name)
                else vm.inventory.move(Entry(id,moving),target)
                close()
            }
        },ready && target.isNotBlank()) {
            if(options.isEmpty()) Text("请先创建另一个目标位置。")
            options.forEach { p -> FilterChip(selected=target==p.id,onClick={target=p.id},label={Text(fullName(p.id))}) }
        }
    }
}
