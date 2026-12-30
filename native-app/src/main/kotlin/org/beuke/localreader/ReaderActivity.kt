package org.beuke.localreader

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class,ExperimentalFoundationApi::class,ExperimentalLayoutApi::class)
@UnstableApi
class ReaderActivity : ComponentActivity() {
    private val incoming=mutableStateOf<String?>(null)
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        receiveShare(intent)
        setContent { MaterialTheme(colorScheme=if(isSystemInDarkTheme())darkColorScheme() else lightColorScheme()) { ReaderScreen(incoming.value){incoming.value=null} } }
    }
    override fun onNewIntent(intent:Intent) {super.onNewIntent(intent);receiveShare(intent)}
    private fun receiveShare(intent:Intent?) {
        if(intent?.action==Intent.ACTION_SEND) incoming.value=intent.getStringExtra(Intent.EXTRA_TEXT)
    }

    @Composable
    private fun ReaderScreen(shared:String?, consumed:()->Unit) {
        val context=LocalContext.current
        val app=context.graph
        val lib by app.library.state.collectAsStateWithLifecycle()
        val playback by app.playback.collectAsStateWithLifecycle()
        val startupError by app.startupError.collectAsStateWithLifecycle()
        val export by app.export.state.collectAsStateWithLifecycle()
        val scope=rememberCoroutineScope()
        var controller by remember { mutableStateOf<MediaController?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var readerPlan by remember { mutableStateOf<ReadingPlan?>(null) }
        val readerText=readerPlan?.segments.orEmpty()
        var filter by rememberSaveable { mutableIntStateOf(0) }
        var addMode by remember { mutableStateOf<String?>(null) }
        var input by remember { mutableStateOf("") }
        var largeText by remember { mutableStateOf<String?>(null) }
        var title by remember { mutableStateOf("") }
        val importState by app.imports.state.collectAsStateWithLifecycle()
        val importStatus=(importState as? ImportState.Running)?.message
        var deleting by remember { mutableStateOf<Article?>(null) }
        var voiceMenu by remember { mutableStateOf(false) }
        var sliderPreview by remember { mutableStateOf<Float?>(null) }
        var viewWindow by remember { mutableIntStateOf(0) }
        val article=lib.articles.firstOrNull{it.id==selected}
        val activeImport=importStatus!=null
        val blockingExport=export is ExportState.Running || export is ExportState.Saving

        DisposableEffect(Unit) {
            val future=MediaController.Builder(context,SessionToken(context,ComponentName(context,ReadingService::class.java))).buildAsync()
            future.addListener({
                try {controller=future.get()}catch(e:Exception){error=e.message ?: "Could not connect to playback service"}
            },ContextCompat.getMainExecutor(context))
            onDispose { MediaController.releaseFuture(future) }
        }
        fun command(kind:SessionCommand,bundle:Bundle,after:(()->Unit)?=null) {
            val c=controller ?: run {error="Playback service is starting";return}
            val future=c.sendCustomCommand(kind,bundle)
            future.addListener({
                scope.launch {
                    try {
                        val response=future.get()
                        if(response.resultCode==0)after?.invoke() else error="Playback command failed. Check player status."
                    }catch(e:Exception){error=e.message ?: "Playback command failed"}
                }
            },ContextCompat.getMainExecutor(context))
        }
        fun choose(a:Article){selected=a.id;viewWindow=0;sliderPreview=null}
        LaunchedEffect(importState,lib.articles) {
            when(val result=importState) {
                is ImportState.Done -> lib.articles.firstOrNull{it.id==result.articleId}?.let {
                    choose(it);addMode=null;input="";largeText=null;title="";app.imports.acknowledge()
                }
                is ImportState.Failed -> {error=result.message;app.imports.acknowledge()}
                else -> Unit
            }
        }
        val bookPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null) {
                if(playback.articleId!=null)command(ReaderCommands.CLOSE,Bundle.EMPTY){app.imports.book(uri)}
                else app.imports.book(uri)
            }
        }
        val savePicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri->if(uri!=null)app.export.save(uri) }
        LaunchedEffect(shared) {
            if(shared!=null){
                if(shared.length>ReadingPlan.MAX_TEXT)error="Text exceeds the two-million-character limit"
                else if(shared.length>50_000){largeText=shared;input="";addMode="text"}
                else{input=shared;largeText=null;addMode=if(shared.startsWith("https://"))"url" else "text"}
                consumed()
            }
        }
        LaunchedEffect(article?.id) {
            readerPlan=null;sliderPreview=null;viewWindow=0
            if(article!=null) {
                try{
                    val text=app.library.text(article.id)
                    val plan=withContext(Dispatchers.Default){ReadingPlan.create(text,article.language)}
                    readerPlan=plan
                    val index=plan.seek(article.progress).index.coerceAtMost(plan.segments.lastIndex.coerceAtLeast(0))
                    viewWindow=index/100*100
                }catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message ?: "Could not open article"}
            }
        }
        BackHandler(selected!=null){selected=null}
        val currentArticle=article
        Scaffold(topBar={TopAppBar(title={Text(if(currentArticle==null)"Lorevelin" else "Reader")},navigationIcon={
            if(currentArticle!=null)TextButton(onClick={selected=null}){Text("Library")}
        },actions={
            if(currentArticle==null)TextButton(onClick={addMode="choose"},enabled=!activeImport&&!blockingExport){Text("Add")}
        })}) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=16.dp)) {
                if(!lib.ready && startupError!=null) {
                    Text(startupError.orEmpty(),color=MaterialTheme.colorScheme.error)
                    TextButton(onClick=app::openLibrary){Text("Retry opening library")}
                }
                if(activeImport) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment=Alignment.CenterVertically){Text(importStatus.orEmpty(),Modifier.weight(1f));TextButton(onClick={app.imports.cancel()}){Text("Cancel")}}
                }
                when(val s=export) {
                    is ExportState.Running -> {
                        Text("Converting ${s.title}")
                        LinearProgressIndicator(progress={s.completed.toFloat()/s.total.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                        TextButton(onClick={app.export.cancel()}){Text("Cancel export")}
                    }
                    is ExportState.Ready -> Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(s.error ?: "Audio ready",Modifier.weight(1f))
                        Button(onClick={savePicker.launch(s.title.replace(Regex("[^\\p{L}\\p{N} ._-]"),"_").take(100)+".wav")}){Text("Save WAV")}
                        TextButton(onClick={app.export.cancel()}){Text("Discard")}
                    }
                    is ExportState.Failed -> {Text(s.message,color=MaterialTheme.colorScheme.error);TextButton(onClick={app.export.cancel()}){Text("Dismiss")}}
                    is ExportState.Saving -> Text("Saving audio…")
                    ExportState.Idle -> Unit
                }
                if(currentArticle==null) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        listOf("All","In progress","Completed").forEachIndexed{i,name->
                            FilterChip(selected=filter==i,onClick={filter=i},label={Text(name)})
                        }
                    }
                    if(!lib.ready && startupError==null)CircularProgressIndicator()
                    else if(lib.ready && lib.articles.isEmpty())Text("Add a webpage, text, PDF or EPUB to your library.")
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(lib.articles.filter{filter==0||filter==1&&!it.complete||filter==2&&it.complete},key={it.id}) { a->
                            val n=if(playback.articleId==a.id)playback.progress else a.progress
                            Card(Modifier.fillMaxWidth().combinedClickable(onClick={choose(a)},onLongClick={if(!blockingExport)deleting=a else error="Finish or cancel audio export first."})) {
                                Column(Modifier.padding(14.dp)){
                                    Text(a.title,style=MaterialTheme.typography.titleMedium)
                                    Text("${a.language.title} · Est. ${clock(a.seconds)} total")
                                    LinearProgressIndicator(progress={n.toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().padding(top=8.dp))
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Text("${(n*100).roundToInt()}% · ${if(a.complete)"Completed" else if(n>0)"In progress" else "Unread"}",Modifier.weight(1f))
                                        TextButton(enabled=!blockingExport,onClick={deleting=a}){Text("Delete")}
                                    }
                                }
                            }
                        }
                    }
                    if(playback.articleId!=null) {
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(playback.message,Modifier.weight(1f))
                            TextButton(onClick={if(playback.playing)controller?.pause() else controller?.play()}){Text(if(playback.playing)"Pause" else "Resume")}
                        }
                    }
                    Text("For interrupted screen-off playback, review Android’s battery settings.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={
                        try{context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))}
                        catch(e:Exception){error="Open Android Settings > Apps > Lorevelin > Battery to review background restrictions."}
                    }){Text("Battery optimization settings")}
                } else {
                    val isCurrent=playback.articleId==currentArticle.id
                    val position=sliderPreview ?: (if(isCurrent)playback.progress else currentArticle.progress).toFloat().coerceIn(0f,1f)
                    val playing=isCurrent&&playback.playing
                    Text(currentArticle.title,style=MaterialTheme.typography.headlineSmall)
                    Box {
                        OutlinedButton(onClick={voiceMenu=true}){Text(Voice.resolve(currentArticle.voice,currentArticle.language).let{"${it.name} · ${it.language.title}"})}
                        DropdownMenu(expanded=voiceMenu,onDismissRequest={voiceMenu=false}) {
                            for (lang in VoiceLanguage.entries) {
                              for (name in lang.voices) {
                                DropdownMenuItem(text={Text("$name · ${lang.title}")},onClick={
                                    voiceMenu=false
                                    scope.launch {
                                        if(isCurrent) command(ReaderCommands.VOICE,Bundle().apply{putString("id",currentArticle.id);putString("voice",lang.voice(name))})
                                        else try {
                                            app.library.checkpoint(currentArticle.id,currentArticle.progress,currentArticle.complete,lang.voice(name),activate=false)
                                        } catch(e:CancellationException){throw e}
                                          catch(e:Exception){error=e.message ?: "Could not save voice"}
                                    }
                                })
                              }
                            }
                        }
                    }
                    Slider(position,onValueChange={sliderPreview=it},onValueChangeFinished={
                        val requested=sliderPreview
                        if (requested != null) {
                            command(ReaderCommands.SEEK,Bundle().apply {
                                putString("id",currentArticle.id)
                                putDouble("progress",requested.toDouble())
                                putBoolean("play",playing)
                            })
                        }
                        sliderPreview=null
                    })
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text("${(position*100).roundToInt()}%")
                        Text("Est. ${clock((currentArticle.seconds*position).roundToLong())} / ${clock(currentArticle.seconds)}")
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                        TextButton(onClick={command(ReaderCommands.STEP,Bundle().apply{putInt("delta",-1)})},enabled=isCurrent){Text("Previous")}
                        Button(enabled=!blockingExport&&!activeImport&&controller!=null,onClick={
                            if(isCurrent && playing)controller?.pause()
                            else if(isCurrent && !currentArticle.complete&&position<1f && !playback.message.startsWith("Playback error"))controller?.play()
                            else command(ReaderCommands.OPEN,Bundle().apply { putString("id",currentArticle.id);putBoolean("play",true) })
                        }){Text(if(playing)"Pause" else if(position>0&&position<1)"Resume" else "Listen")}
                        TextButton(onClick={command(ReaderCommands.STEP,Bundle().apply{putInt("delta",1)})},enabled=isCurrent){Text("Next")}
                    }
                    if(isCurrent)Text(playback.message)
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled=!blockingExport&&!activeImport&&export !is ExportState.Ready,onClick={
                            if(isCurrent)command(ReaderCommands.CLOSE,Bundle.EMPTY){app.export.start(currentArticle)}
                            else if(playback.articleId!=null)command(ReaderCommands.CLOSE,Bundle.EMPTY){app.export.start(currentArticle)}
                            else app.export.start(currentArticle)
                        }){Text("Download WAV")}
                        TextButton(onClick={command(ReaderCommands.MARK,Bundle().apply{putString("id",currentArticle.id);putBoolean("complete",!currentArticle.complete)})}){Text(if(currentArticle.complete)"Mark unread" else "Mark complete")}
                        TextButton(enabled=!blockingExport,onClick={deleting=currentArticle}){Text("Delete")}
                    }
                    if(readerText.size>100) {
                        Row(verticalAlignment=Alignment.CenterVertically){
                            TextButton(enabled=viewWindow>0,onClick={viewWindow=(viewWindow-100).coerceAtLeast(0)}){Text("Previous")}
                            Text("${viewWindow+1}–${minOf(viewWindow+100,readerText.size)} / ${readerText.size}",Modifier.weight(1f))
                            TextButton(enabled=viewWindow+100<readerText.size,onClick={viewWindow+=100}){Text("Next")}
                        }
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        val start=viewWindow.coerceAtMost(readerText.size)
                        val end=(start+100).coerceAtMost(readerText.size)
                        items(end-start){relative->
                            val index=start+relative
                            val seg=readerText[index]
                            val selectedSegment=isCurrent && index==playback.index
                            Text(seg.text,style=MaterialTheme.typography.bodyLarge,
                                color=if(selectedSegment)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier=Modifier.fillMaxWidth().combinedClickable(onClick={
                                    readerPlan?.let { plan ->
                                        command(ReaderCommands.SEEK,Bundle().apply {
                                            putString("id",currentArticle.id);putDouble("progress",plan.progress(Position(index,0.0)));putBoolean("play",playing)
                                        })
                                    }
                                }))
                        }
                    }
                }
            }
        }
        if(addMode!=null)AlertDialog(onDismissRequest={if(!activeImport)addMode=null},title={Text("Add to library")},text={
            Column {
                if(addMode=="choose"){
                    TextButton(onClick={addMode="url"}){Text("Article URL")}
                    TextButton(onClick={addMode="text"}){Text("Pasted text")}
                    TextButton(onClick={addMode=null;bookPicker.launch(arrayOf("application/pdf","application/epub+zip"))}){Text("PDF or EPUB")}
                }else {
                    if(addMode=="text") OutlinedTextField(title,{title=it},label={Text("Title (optional)")})
                    val bulk=largeText
                    if(addMode=="text" && bulk!=null) {
                        Text("${bulk.length} characters ready to import.")
                        Text(bulk.take(400)+"…",style=MaterialTheme.typography.bodyMedium)
                        TextButton(onClick={largeText=null;input=""}){Text("Clear")}
                    } else OutlinedTextField(input,{value->
                        when {
                            value.length>ReadingPlan.MAX_TEXT -> error="Text exceeds the two-million-character limit"
                            addMode=="text"&&value.length>50_000 -> {largeText=value;input=""}
                            addMode=="url"&&value.length>4096 -> error="URL too long"
                            else -> input=value
                        }
                    },label={Text(if(addMode=="url")"HTTPS URL" else "Text")},maxLines=8)
                }
            }
        },confirmButton={
            if(addMode!="choose")Button(enabled=(input.isNotBlank()||largeText?.isNotBlank()==true)&&!activeImport,onClick={
                if(addMode=="text") {val value=largeText ?: input;app.imports.text(ImportedArticle(title,value,VoiceLanguage.detect(value)))}
                else app.imports.url(input)

            }){Text("Add")}
        },dismissButton={TextButton(onClick={app.imports.cancel();addMode=null;largeText=null;input=""}){Text("Cancel")}})
        deleting?.let{a->AlertDialog(onDismissRequest={deleting=null},title={Text("Delete article?")},text={Text(a.title)},confirmButton={
            TextButton(onClick={
                deleting=null
                val remove={scope.launch{try{app.library.delete(a.id);if(selected==a.id)selected=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}};Unit}
                if(playback.articleId==a.id)command(ReaderCommands.CLOSE,Bundle.EMPTY,remove)else remove()
            }){Text("Delete")}
        },dismissButton={TextButton(onClick={deleting=null}){Text("Cancel")}})}
        error?.let{msg->AlertDialog(onDismissRequest={error=null},title={Text("Lorevelin")},text={Text(msg)},confirmButton={TextButton(onClick={error=null}){Text("Close")}})}
    }
}
