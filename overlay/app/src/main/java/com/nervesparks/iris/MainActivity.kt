package com.nervesparks.iris

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import android.llama.cpp.LLamaAndroid
import com.nervesparks.iris.data.UserPreferencesRepository
import com.wad.local.ModelDownload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Bg = Color(0xFF171716)
private val Panel = Color(0xFF1E1E1E)
private val Line = Color(0xFF2D2D2C)
private val Lime = Color(0xFFA8F362)
private val Muted = Color(0xFF8A8A88)
private val scheme = darkColorScheme(primary=Lime,onPrimary=Bg,background=Bg,onBackground=Color.White,surface=Panel,onSurface=Color.White,surfaceVariant=Panel,onSurfaceVariant=Muted,outline=Line,secondary=Lime,onSecondary=Bg)

class MainViewModelFactory(private val llamaAndroid: LLamaAndroid, private val userPreferencesRepository: UserPreferencesRepository): ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T = MainViewModel(llamaAndroid,userPreferencesRepository) as T
}

class MainActivity: ComponentActivity() {
    private lateinit var downloader: ModelDownload
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        downloader = ModelDownload(applicationContext)
        val engine = LLamaAndroid.instance()
        val vm = ViewModelProvider(this, MainViewModelFactory(engine, UserPreferencesRepository.getInstance(applicationContext)))[MainViewModel::class.java]
        val preferences = getSharedPreferences("wad_chats", Context.MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme=scheme, shapes=Shapes(small=RoundedCornerShape(12.dp),medium=RoundedCornerShape(16.dp),large=RoundedCornerShape(20.dp))) {
                Surface(Modifier.fillMaxSize(),color=Bg) {
                    var ready by remember { mutableStateOf(downloader.ready()) }
                    if (!ready) Setup(downloader) { ready=true }
                    else Chat(vm,engine,preferences,downloader.file.absolutePath)
                }
            }
        }
    }
}

@Composable fun LinearGradient() { Box(Modifier.fillMaxSize().background(Bg)) }
@Composable private fun Eyebrow(text:String) { Text(text,color=Muted,fontSize=11.sp,letterSpacing=2.sp,fontWeight=FontWeight.Medium) }
@Composable private fun PanelCard(content:@Composable ColumnScope.()->Unit) { Surface(color=Panel,shape=RoundedCornerShape(16.dp),border=BorderStroke(1.dp,Line),modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp),content=content) } }
@Composable private fun Setup(d:ModelDownload,onReady:()->Unit) {
    var started by remember { mutableStateOf(false) }
    var bytes by remember { mutableStateOf(d.downloaded) }
    var status by remember { mutableStateOf(d.status) }
    var running by remember { mutableStateOf(d.running) }
    LaunchedEffect(d) { while(true) { bytes=d.downloaded; status=d.status; running=d.running; if(d.ready()) { onReady(); break }; delay(200) } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) { Text("WAD",fontSize=28.sp,fontWeight=FontWeight.Bold); Spacer(Modifier.weight(1f)); Surface(color=Lime,shape=RoundedCornerShape(50)) { Text("ON DEVICE",Modifier.padding(horizontal=12.dp,vertical=6.dp),color=Bg,fontSize=11.sp,fontWeight=FontWeight.Bold) } }
        Spacer(Modifier.weight(.3f)); Eyebrow("01 / PRIVATE INTELLIGENCE")
        Text(if(started) "INSTALLING\nYOUR MODEL." else "YOUR AI.\nYOUR DEVICE.",fontSize=40.sp,lineHeight=42.sp,fontWeight=FontWeight.Black)
        Text("Private conversations. No account or cloud.",color=Muted)
        PanelCard { Eyebrow("SINGLE MODEL / LOCAL ENGINE"); Text("QWEN3 0.6B",fontSize=25.sp,fontWeight=FontWeight.Bold); Text("Q8_0 · GGUF · 639 MB",color=Muted); if(started) { LinearProgressIndicator(progress=(bytes.toFloat()/ModelDownload.SIZE).coerceIn(0f,1f),modifier=Modifier.fillMaxWidth(),color=Lime,trackColor=Line); Text("%,d / %,d bytes".format(bytes,ModelDownload.SIZE),color=Lime,fontSize=12.sp); Text(status,color=Color.White,fontSize=13.sp) } }
        PanelCard { Eyebrow("BUILT FOR PRIVACY"); Text("100% LOCAL AFTER SETUP",fontWeight=FontWeight.Bold); Text("One HTTPS download. All chat stays on your device.",color=Muted,fontSize=13.sp) }
        Spacer(Modifier.weight(1f))
        Button(onClick={if(running) d.pause() else {started=true; d.start()}},modifier=Modifier.fillMaxWidth().height(56.dp),shape=RoundedCornerShape(12.dp)) { Text(if(running) "PAUSE DOWNLOAD" else if(started) "RESUME / RETRY" else "GET STARTED →",fontWeight=FontWeight.Bold) }
    }
}

private fun encode(messages:List<Map<String,String>>):String = JSONArray().apply { messages.forEach { put(JSONObject(it)) } }.toString()
private fun decode(raw:String?):List<Map<String,String>> = runCatching { val a=JSONArray(raw?:"[]"); (0 until a.length()).map { val o=a.getJSONObject(it); mapOf("role" to o.optString("role"),"content" to o.optString("content")) } }.getOrDefault(emptyList())

@Composable private fun Chat(vm:MainViewModel,engine:LLamaAndroid,prefs:android.content.SharedPreferences,path:String) {
    val context=androidx.compose.ui.platform.LocalContext.current
    var active by remember { mutableStateOf(prefs.getString("active",null) ?: UUID.randomUUID().toString()) }
    var initialized by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var engineReady by remember { mutableStateOf(false) }
    var temperature by remember { mutableStateOf(prefs.getFloat("temperature",.7f)) }
    var threads by remember { mutableStateOf(prefs.getInt("threads",4).toFloat()) }
    var thinking by remember { mutableStateOf(prefs.getBoolean("thinking",false)) }
    val messages=vm.messages.filter { it["role"] in listOf("user","assistant","codeBlock","error") }
    val busy=vm.getIsSending()
    val list=rememberLazyListState()
    LaunchedEffect(Unit) { vm.wadRestore(decode(prefs.getString("chat_$active",null))); initialized=true }
    LaunchedEffect(path,temperature,threads,thinking) { engineReady=false; try { engine.thinking=thinking; engine.load(path,threads.toInt(),20,.9f,temperature); error=""; engineReady=true } catch(e:kotlinx.coroutines.CancellationException) { throw e } catch(e:Exception) { error=e.message?:"Model unavailable" } }
    LaunchedEffect(initialized) { if(initialized) snapshotFlow { active to vm.messages }.collect { (id,m) -> prefs.edit().putString("active",id).putString("chat_$id",encode(m)).apply() } }
    LaunchedEffect(messages.size,messages.lastOrNull()?.get("content")) { if(messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }
    fun switch(id:String) { if(busy) return; prefs.edit().putString("chat_$active",encode(vm.messages)).apply(); active=id; vm.wadRestore(decode(prefs.getString("chat_$id",null))); history=false }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Eyebrow("LOCAL INTELLIGENCE"); Text("WAD",fontSize=28.sp,fontWeight=FontWeight.Bold) }; TextButton(onClick={history=true},enabled=!busy){Text("HISTORY")}; TextButton(onClick={switch(UUID.randomUUID().toString())},enabled=!busy){Text("+ NEW")}; TextButton(onClick={settings=true},enabled=!busy){Text("SETTINGS")}}
        HorizontalDivider(color=Line)
        Row(verticalAlignment=Alignment.CenterVertically) { Text("●",color=Lime); Spacer(Modifier.width(6.dp)); Eyebrow("QWEN3 0.6B / OFFLINE"); Spacer(Modifier.weight(1f)); Text(if(busy) "GENERATING" else "PRIVATE",fontSize=11.sp,color=Lime) }
        if(error.isNotBlank()) Text(error,color=Color(0xFFFFAAAA))
        if(messages.isEmpty()) { Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.Center) { Eyebrow("02 / START A CONVERSATION"); Text("THINK.\nCREATE.\nEXPLORE.",fontSize=42.sp,lineHeight=43.sp,fontWeight=FontWeight.Black); Spacer(Modifier.height(14.dp)); listOf("Explain something simply","Write a professional email","Brainstorm a new idea").forEach { prompt -> OutlinedButton(onClick={input=prompt},modifier=Modifier.fillMaxWidth(),border=BorderStroke(1.dp,Line)){Text(prompt,color=Color.White)} } } }
        else LazyColumn(Modifier.weight(1f),state=list,verticalArrangement=Arrangement.spacedBy(12.dp)) { items(messages) { m -> PanelCard { Eyebrow(if(m["role"]=="user") "YOU" else "WAD"); SelectionContainer { Text(m["content"].orEmpty(),color=Color.White,fontSize=16.sp,lineHeight=23.sp) }; if(m["role"]!="user") TextButton(onClick={ (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("WAD",m["content"].orEmpty())) }) { Text("COPY") } } } }
        OutlinedTextField(value=input,onValueChange={input=it},modifier=Modifier.fillMaxWidth(),placeholder={Text("Message WAD")},maxLines=5,shape=RoundedCornerShape(16.dp))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) { Text(if(thinking) "THINKING ON" else "THINKING OFF",color=Muted,fontSize=10.sp,letterSpacing=1.sp); Spacer(Modifier.weight(1f)); Button(enabled=busy || (initialized && engineReady && input.isNotBlank() && error.isBlank()),onClick={if(busy) vm.stop() else {vm.updateMessage(input.trim()); input=""; vm.send()}}) { Text(if(busy) "STOP ■" else "SEND ↑") } }
        Text("AI can make mistakes. Verify important information.",color=Muted,fontSize=11.sp,modifier=Modifier.padding(bottom=8.dp))
    }
    if(settings) AlertDialog(onDismissRequest={settings=false},title={Text("SETTINGS")},text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)){ Eyebrow("LOCAL INFERENCE"); Text("Qwen3 0.6B · Q8_0 · GGUF"); Row(verticalAlignment=Alignment.CenterVertically){Text("Thinking mode",Modifier.weight(1f));Switch(checked=thinking,onCheckedChange={thinking=it})};Text("Temperature: %.2f".format(temperature));Slider(value=temperature,onValueChange={temperature=it},valueRange=.1f..1.5f);Text("CPU threads: ${threads.toInt()}");Slider(value=threads,onValueChange={threads=it},valueRange=1f..8f,steps=6);Text("Based on Iris Android by NerveSparks (Apache-2.0). Native llama.cpp engine (MIT).",color=Muted,fontSize=12.sp)}},confirmButton={TextButton(onClick={prefs.edit().putFloat("temperature",temperature).putInt("threads",threads.toInt()).putBoolean("thinking",thinking).apply();settings=false}){Text("DONE")}})
    if(history) AlertDialog(onDismissRequest={history=false},title={Text("CHAT HISTORY")},text={LazyColumn(Modifier.heightIn(max=360.dp)){items(prefs.all.keys.filter{it.startsWith("chat_")}.sortedDescending()){key->val saved=decode(prefs.getString(key,null)); if(saved.isNotEmpty()){Row(verticalAlignment=Alignment.CenterVertically){TextButton(onClick={switch(key.removePrefix("chat_"))},modifier=Modifier.weight(1f)){Text(saved.firstOrNull{it["role"]=="user"}?.get("content")?.take(45)?:"Conversation")};TextButton(onClick={if(key.removePrefix("chat_")==active){vm.wadRestore(emptyList());active=UUID.randomUUID().toString()};prefs.edit().remove(key).apply();history=false}){Text("DELETE")}}}}}},confirmButton={TextButton(onClick={history=false}){Text("CLOSE")}})
}
