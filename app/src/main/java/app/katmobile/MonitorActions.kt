package app.katmobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun MonitorActions(help:Boolean,guide:()->Unit,close:()->Unit){
    val shape=RoundedCornerShape(LocalLook.current.skin?.radius?.dp ?: 14.dp)
    val padding=PaddingValues(horizontal=11.dp,vertical=7.dp)
    FilledTonalButton(guide,shape=shape,contentPadding=padding,
        colors=ButtonDefaults.filledTonalButtonColors(containerColor=Green.copy(alpha=.14f),contentColor=Green)){
        Icon(if(help)Icons.AutoMirrored.Outlined.ArrowBack else Icons.Outlined.MenuBook,null,Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(if(help)"Back" else "Guide",fontSize=13.sp,fontWeight=FontWeight.SemiBold)
    }
    Spacer(Modifier.width(7.dp))
    OutlinedButton(close,shape=shape,contentPadding=padding,border=BorderStroke(1.dp,Dim.copy(alpha=.55f)),
        colors=ButtonDefaults.outlinedButtonColors(contentColor=MaterialTheme.colorScheme.onSurface)){
        Icon(Icons.Outlined.Close,null,Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text("Close",fontSize=13.sp,fontWeight=FontWeight.SemiBold)
    }
}
