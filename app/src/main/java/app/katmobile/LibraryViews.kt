package app.katmobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.Date
import java.text.SimpleDateFormat
import java.util.Locale

@Composable internal fun LibraryList(collection:String,search:String,protocol:String?,group:Boolean,limit:Int,openGroup:(String)->Unit,openRecord:(String)->Unit,kind:String="All",elapsed:Boolean=false){
    key(collection,search,protocol,group,limit,kind){LibraryPage(collection,search,protocol,group,limit,openGroup,openRecord,kind,elapsed)}
}
@Composable private fun LibraryPage(collection:String,search:String,protocol:String?,group:Boolean,limit:Int,openGroup:(String)->Unit,openRecord:(String)->Unit,kind:String,elapsed:Boolean){
    val db=Hub.library?:return
    var number by remember(collection,search,protocol,group,limit){mutableIntStateOf(limit)}
    val rows=liveLibraryRows(db,collection,search,protocol,group,number+1,kind)
    Column{
        if(collection=="live")Text("Newest first",color=Dim,fontSize=11.sp)
        if(rows.isEmpty())Text("No matching recordings",color=Dim,modifier=Modifier.padding(12.dp))
        val look=LocalLook.current
        val presentation=if(collection=="live")look.signalsLayout else "Follow Receive"
        val layout=when(presentation){"Stacked cards","Compact list"->"One column";"Two columns"->"Two columns";else->look.layout}
        val compact=presentation=="Compact list"
        LazyVerticalGrid(columns=when(layout){"One column"->GridCells.Fixed(1);"Two columns"->GridCells.Fixed(2);else->GridCells.Adaptive(170.dp)},
            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(if(compact)0.dp else 7.dp),modifier=Modifier.weight(1f,false),contentPadding=PaddingValues(bottom=16.dp)){
            items(rows.take(number),key={if(group)it.protocol else it.id}){r->
                Column(Modifier.fillMaxWidth().testTag(if(group)"protocol-group-"+r.protocol else "capture-row")
                    .then(if(compact)Modifier else Modifier.background(Panel,androidx.compose.foundation.shape.RoundedCornerShape(8.dp))).clickable{if(group)openGroup(r.protocol)else openRecord(r.id)}.padding(horizontal=12.dp,vertical=if(compact)4.dp else 10.dp)){
                    Text(r.protocol,color=signalColor(r.protocol),style=MaterialTheme.typography.titleSmall)
                    Text(if(group)recordCount(r.count)+" · ×"+r.hits else String.format(Locale.US,"%.3f MHz  ·  ×%d",r.frequency/1e6,r.hits),fontFamily=MeterFont,fontSize=12.sp)
                    Text(if(elapsed)String.format(Locale.US,"~%.3f s",r.heard/1000.0) else SimpleDateFormat("dd MMM · HH:mm:ss",Locale.getDefault()).format(Date(r.heard)),fontSize=11.sp,color=Dim)
                    if(compact)HorizontalDivider(Modifier.padding(top=3.dp),color=Dim.copy(alpha=.24f))
                }
            }
            if(rows.size>number)item{TextButton(onClick={number+=limit}){Text("Show more")}}
        }
    }
}
@Composable internal fun liveLibraryRows(db:SignalLibrary,collection:String,search:String,protocol:String?,group:Boolean,limit:Int,kind:String="All"):List<LibraryRow>{
    val rows by produceState(emptyList<LibraryRow>(),db,collection,search,protocol,group,limit,kind){
        do{
            val observed=db.revision.value
            value=withContext(Dispatchers.IO){db.rows(collection,search,protocol,group,limit,kind)}
            if(collection!="live")break
            db.revision.first{it!=observed}
            delay(100)
        }while(true)
    }
    return rows
}

@Composable internal fun ArchivedRecord(collection:String,id:String,close:()->Unit){
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val c by produceState<Capture?>(null,collection,id){runCatching{withContext(Dispatchers.IO){Hub.library?.get(id,collection)}}.onSuccess{value=it}.onFailure{Hub.notice.value="Could not open recording: "+it.message}}
    var format by rememberSaveable{mutableStateOf("json")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)scope.launch{runCatching{withContext(Dispatchers.IO){
            val row=requireNotNull(Hub.library?.get(id,collection)){"Recording unavailable"}
            val text=if(format=="sub")StateFormat.rawSub(row)else StateFormat.captureJson(row,true)
            requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(text)}
        }}.onFailure{Hub.notice.value="Export failed: "+it.message}}
    }
    AlertDialog(onDismissRequest=close,title={Text(c?.protocol?:"Recording")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        c?.let{r->
            Text(captureChannel(r)+"  ·  "+r.modulation,color=Cyan)
            Text("${r.pulses.size} pulses  ·  ${r.durationUs/1000.0} ms")
            PulsePlot(r,Modifier.fillMaxWidth().height(90.dp))
            Row{listOf("sub","json").forEach{kind->TextButton(onClick={format=kind;picker.launch("KAT_${r.id}.$kind")},enabled=kind!="sub"||r.pulses.isNotEmpty()){Text("Export "+kind.uppercase())}}}
        }
    }},confirmButton={TextButton(onClick=close){Text("Close")}})
}
