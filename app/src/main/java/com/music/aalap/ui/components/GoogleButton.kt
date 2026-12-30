package com.music.aalap.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.aalap.R
import com.music.aalap.data.cloud.GoogleSignIn
import kotlinx.coroutines.launch

/** "Continue with Google": opens the phone's account sheet, then [onDone] with who signed in. */
@Composable
fun GoogleButton(modifier: Modifier = Modifier, onDone: (GoogleSignIn.Account) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Column(modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(50))
                .background(Color.White)
                .clickable(enabled = !busy) {
                    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                        .filterIsInstance<android.app.Activity>().firstOrNull() ?: return@clickable
                    busy = true; error = false
                    scope.launch {
                        val got = runCatching { GoogleSignIn.start(activity) }
                        got.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; android.util.Log.w("GoogleSignIn", "$it"); error = true }
                        busy = false
                        got.getOrNull()?.let(onDone)
                    }
                }
                .padding(vertical = 15.dp),
        ) {
            Image(painterResource(R.drawable.ic_brand_google), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(if (busy) "Signing in…" else "Continue with Google", color = Color(0xFF1F1F1F), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        if (error) Text("Couldn't sign in with Google. Check your internet and try again.", color = Color(0xFFE57373), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
