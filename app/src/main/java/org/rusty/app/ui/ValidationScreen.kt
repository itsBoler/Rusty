package org.rusty.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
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

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RustyTopBar(title = "Phase 2.5 validation", subtitle = "Toolchain bundle validation", onBack = onBack, showAi = true)
        Column(
            Modifier.fillMaxSize().weight(1f).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RustyCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RustySectionTitle("Bundle", "Import a toolchain zip verified against its SHA-256.")
                    Text(
                        "Status: $phase",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedTextField(
                        value = expectedSha,
                        onValueChange = { expectedSha = it },
                        label = { Text("Expected SHA-256 (from SHA256SUMS)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        ) { Text("Pick + install toolchain bundle", maxLines = 1) }
                        OutlinedButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, controller.reportText())
                                context.startActivity(Intent.createChooser(send, "Share validation report"))
                            },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        ) { Text("Share report", maxLines = 1) }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { controller.runHello() },
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text("Compile → execute", maxLines = 1) }
                OutlinedButton(
                    onClick = { controller.runSpin() },
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text("Compile long program", maxLines = 1) }
                OutlinedButton(
                    onClick = { controller.stop() },
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text("■ Stop running program", maxLines = 1) }
            }
            RustyCard(Modifier.fillMaxWidth().weight(1f)) {
                Box(
                    Modifier.fillMaxSize().padding(10.dp).background(
                        RustyPalette.EditorBackground,
                        MaterialTheme.shapes.small,
                    ).verticalScroll(rememberScrollState()).padding(8.dp),
                ) {
                    SelectionContainer {
                        Text(
                            log.ifEmpty { "Logs appear here. Import the bundle, then compile and run." },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (log.isEmpty()) RustyPalette.CodeMuted else RustyPalette.CodeText,
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
