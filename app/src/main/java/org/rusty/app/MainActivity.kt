package org.rusty.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.rusty.app.exec.ExecutionController
import org.rusty.app.graphics.GraphicsHost
import org.rusty.app.ui.HomeScreen
import org.rusty.app.ui.ValidationScreen
import org.rusty.app.validation.ValidationController

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = ExecutionController.forContext(applicationContext)
        val validation = ValidationController(applicationContext)
        setContent {
            MaterialTheme {
                Surface {
                    var screen by remember { mutableStateOf("home") }
                    if (screen == "validation") {
                        ValidationScreen(validation, onBack = { screen = "home" })
                    } else {
                        HomeScreen(
                            controller = controller,
                            onOpenValidation = { screen = "validation" },
                            onOpenGraphics = {
                                startActivity(
                                    Intent(this, GraphicsActivity::class.java).putExtra(
                                        GraphicsActivity.EXTRA_PROGRAM,
                                        GraphicsHost.bundledProgram(applicationContext, "libgfx_triangle.so"),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
