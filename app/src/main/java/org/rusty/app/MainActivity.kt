package org.rusty.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import org.rusty.app.exec.ExecutionController
import org.rusty.app.ui.HomeScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = ExecutionController.forContext(applicationContext)
        setContent {
            MaterialTheme {
                Surface {
                    HomeScreen(controller)
                }
            }
        }
    }
}
