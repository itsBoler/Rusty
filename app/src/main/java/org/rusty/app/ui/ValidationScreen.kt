package org.rusty.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.rusty.app.validation.ValidationController

/** Phone-only Phase 2.5 validation: import bundle → install → compile → run → Stop. */
@Composable
fun ValidationScreen(controller: ValidationController, onBack: () -> Unit) {
    val context = LocalContext.current
    val phase by controller.phase.collectAsState()
    val log by controller.log.collectAsState()
    var expectedSha by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.importToolchain(uri, expectedSha)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Phase 2.5 validation", style = MaterialTheme.typography.titleLarge)
        }
        Text("Status: $phase", style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = expectedSha,
            onValueChange = { expectedSha = it },
            label = { Text("Expected SHA-256 (from SHA256SUMS)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Pick + install toolchain bundle") }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { controller.runHello() }, modifier = Modifier.fillMaxWidth()) {
            Text("Compile → execute")
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { controller.runSpin() }, modifier = Modifier.fillMaxWidth()) {
            Text("Compile long program")
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { controller.stop() }, modifier = Modifier.fillMaxWidth()) {
            Text("■ Stop running program")
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, controller.reportText())
                context.startActivity(Intent.createChooser(send, "Share validation report"))
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Share report") }

        Spacer(Modifier.height(8.dp))
        Surface(
            Modifier.fillMaxWidth().weight(1f),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                log.ifEmpty { "Logs appear here. Import the bundle, then compile and run." },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
            )
        }
    }
}