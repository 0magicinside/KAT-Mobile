package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

@Composable internal fun noteColors() = listOf(Cyan, MaterialTheme.colorScheme.tertiary, Green)
internal fun IqNote.tint(colors: List<Color>) = colors[noteKinds.indexOf(kind).coerceAtLeast(0)]

@Composable internal fun NotePanel(notes: List<IqNote>, rate: Int, at: Long, total: Long,
    a: Long?, b: Long?, enabled: Boolean, editing: Int?, setEditing: (Int?) -> Unit,
    pause: () -> Unit, jump: (Long) -> Unit, loop:(IqNote)->Unit,
    save: (List<IqNote>) -> Unit) {
    val colors = noteColors()
    // `editing` is held by IqPlayer: landscape opens fullscreen, which takes this panel out of
    // composition, so the player keeps it to not open fullscreen over an annotation being written.
    val hasRange = a != null && b != null && a < b
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("ANNOTATIONS  ·  " + notes.size, Modifier.weight(1f), color=Cyan, fontFamily=MeterFont, fontSize=13.sp)
        TextButton(enabled=enabled && notes.size < NOTE_LIMIT, onClick={ pause(); setEditing(-1) }) { Text("+ Annotation") }
    }
    if (notes.isEmpty()) Text("Mark the playhead or set A and B for a range.", color=Dim, fontSize=12.sp)
    if (notes.size >= NOTE_LIMIT) Text("Annotation limit reached (128).", color=Dim)
    notes.forEachIndexed { i, note ->
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { jump(note.start) }.padding(vertical=6.dp)) {
                Text(note.kind + "  ·  " + iqTime(note.start,rate) +
                    if(note.end-note.start>1) " – " + iqTime(note.end,rate) else "",
                    color=note.tint(colors), fontFamily=MeterFont, fontSize=12.sp)
                Text(note.title, maxLines=1, overflow=TextOverflow.Ellipsis)
                if(note.comment.isNotEmpty()) Text(note.comment, color=Dim, fontSize=13.sp,
                    maxLines=2, overflow=TextOverflow.Ellipsis)
            }
            if(note.end-note.start>1) TextButton(enabled=enabled,onClick={loop(note)}) { Text("Loop") }
            TextButton(enabled=enabled,onClick={ pause(); setEditing(i) }) { Text("Edit") }
        }
    }
    val index = editing ?: return
    val old = notes.getOrNull(index)
    var title by rememberSaveable { mutableStateOf(old?.title.orEmpty()) }
    var comment by rememberSaveable { mutableStateOf(old?.comment.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(old?.kind ?: "Note") }
    var range by rememberSaveable { mutableStateOf(hasRange) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val start = old?.start ?: if(range && hasRange) requireNotNull(a) else minOf(at,total-1)
    val end = old?.end ?: if(range && hasRange) requireNotNull(b) else start+1
    AlertDialog(onDismissRequest={ setEditing(null) },
        title={ Text(if(deleting) "Delete annotation?" else if(old==null) "Add annotation" else "Edit annotation") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(deleting) Text(title) else {
                    if(old==null && hasRange) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(!range, {range=false}, { Text("Playhead") })
                        FilterChip(range, {range=true}, { Text("A – B") })
                    }
                    Text(iqTime(start,rate) + if(end-start>1) " – " + iqTime(end,rate) else "", color=Cyan, fontFamily=MeterFont)
                    OutlinedTextField(title,{title=it.take(80)},label={Text("Title")},singleLine=true)
                    OutlinedTextField(comment,{comment=it.take(512)},label={Text("Comment")},maxLines=4)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        noteKinds.forEachIndexed { i, label ->
                            FilterChip(kind==label,{kind=label},{Text(label,color=colors[i])})
                        }
                    }
                    if(old!=null) TextButton(onClick={deleting=true}) { Text("Delete",color=MaterialTheme.colorScheme.error) }
                }
            }
        },
        dismissButton={TextButton(onClick={if(deleting) deleting=false else setEditing(null)}) { Text("Cancel") }},
        confirmButton={TextButton(enabled=deleting || title.isNotBlank(),onClick={
            val updated = notes.toMutableList()
            if(old!=null) updated.removeAt(index)
            if(!deleting) updated.add(IqNote(start,end,title.trim(),comment.trim(),kind))
            save(updated.sortedBy { it.start })
            setEditing(null)
        }) { Text(if(deleting) "Confirm delete" else "Save") }})
}
