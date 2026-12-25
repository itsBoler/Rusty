package org.rusty.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Small, self-contained icon set for the editor chrome. All icons use the same 24dp
 * viewport and are tinted by Material's [androidx.compose.material3.Icon].
 */
object RustyIcons {
    val Back: ImageVector by lazy {
        buildIcon("Back") {
            moveTo(20f, 11f)
            lineTo(7.83f, 11f)
            lineTo(13.42f, 5.41f)
            lineTo(12f, 4f)
            lineTo(4f, 12f)
            lineTo(12f, 20f)
            lineTo(13.41f, 18.59f)
            lineTo(7.83f, 13f)
            lineTo(20f, 13f)
            close()
        }
    }

    val Save: ImageVector by lazy {
        buildIcon("Save", evenOdd = true) {
            moveTo(5f, 3f)
            lineTo(17f, 3f)
            lineTo(21f, 7f)
            lineTo(21f, 19f)
            curveTo(21f, 20.1f, 20.1f, 21f, 19f, 21f)
            lineTo(5f, 21f)
            curveTo(3.9f, 21f, 3f, 20.1f, 3f, 19f)
            lineTo(3f, 5f)
            curveTo(3f, 3.9f, 3.9f, 3f, 5f, 3f)
            close()
            moveTo(6.5f, 5f)
            lineTo(15f, 5f)
            lineTo(15f, 8.5f)
            lineTo(6.5f, 8.5f)
            close()
            moveTo(12f, 12.2f)
            curveTo(10.1f, 12.2f, 8.6f, 13.7f, 8.6f, 15.6f)
            curveTo(8.6f, 17.5f, 10.1f, 19f, 12f, 19f)
            curveTo(13.9f, 19f, 15.4f, 17.5f, 15.4f, 15.6f)
            curveTo(15.4f, 13.7f, 13.9f, 12.2f, 12f, 12.2f)
            close()
        }
    }

    val Play: ImageVector by lazy {
        buildIcon("Play") {
            moveTo(8f, 5f)
            lineTo(19f, 12f)
            lineTo(8f, 19f)
            close()
        }
    }

    val Stop: ImageVector by lazy {
        buildIcon("Stop") {
            moveTo(6f, 6f)
            lineTo(18f, 6f)
            lineTo(18f, 18f)
            lineTo(6f, 18f)
            close()
        }
    }

    val More: ImageVector by lazy {
        buildIcon("More") {
            circle(12f, 5f, 1.9f)
            circle(12f, 12f, 1.9f)
            circle(12f, 19f, 1.9f)
        }
    }

    val Files: ImageVector by lazy {
        buildIcon("Files", evenOdd = true) {
            moveTo(4f, 5f)
            lineTo(9f, 5f)
            lineTo(11f, 7f)
            lineTo(20f, 7f)
            lineTo(20f, 19f)
            lineTo(4f, 19f)
            close()
            moveTo(6f, 9f)
            lineTo(18f, 9f)
            lineTo(18f, 17f)
            lineTo(6f, 17f)
            close()
        }
    }

    val Undo: ImageVector by lazy {
        buildIcon("Undo") {
            moveTo(12.5f, 8f)
            curveTo(9.5f, 8f, 6.9f, 9.2f, 5.1f, 11.2f)
            lineTo(2f, 8f)
            lineTo(2f, 16f)
            lineTo(10f, 16f)
            lineTo(6.8f, 12.8f)
            curveTo(8.3f, 11.4f, 10.3f, 10.5f, 12.5f, 10.5f)
            curveTo(16.4f, 10.5f, 19.6f, 13f, 20.7f, 16.4f)
            lineTo(23f, 15.6f)
            curveTo(21.5f, 11f, 17.4f, 8f, 12.5f, 8f)
            close()
        }
    }

    val Redo: ImageVector by lazy {
        buildIcon("Redo") {
            moveTo(11.5f, 8f)
            curveTo(14.5f, 8f, 17.1f, 9.2f, 18.9f, 11.2f)
            lineTo(22f, 8f)
            lineTo(22f, 16f)
            lineTo(14f, 16f)
            lineTo(17.2f, 12.8f)
            curveTo(15.7f, 11.4f, 13.7f, 10.5f, 11.5f, 10.5f)
            curveTo(7.6f, 10.5f, 4.4f, 13f, 3.3f, 16.4f)
            lineTo(1f, 15.6f)
            curveTo(2.5f, 11f, 6.6f, 8f, 11.5f, 8f)
            close()
        }
    }

    val ChevronDown: ImageVector by lazy {
        buildIcon("ChevronDown") {
            moveTo(7.4f, 8.6f)
            lineTo(12f, 13.2f)
            lineTo(16.6f, 8.6f)
            lineTo(18f, 10f)
            lineTo(12f, 16f)
            lineTo(6f, 10f)
            close()
        }
    }

    val ChevronUp: ImageVector by lazy {
        buildIcon("ChevronUp") {
            moveTo(7.4f, 15.4f)
            lineTo(12f, 10.8f)
            lineTo(16.6f, 15.4f)
            lineTo(18f, 14f)
            lineTo(12f, 8f)
            lineTo(6f, 14f)
            close()
        }
    }

    val Close: ImageVector by lazy {
        buildIcon("Close") {
            moveTo(6.4f, 5f)
            lineTo(12f, 10.6f)
            lineTo(17.6f, 5f)
            lineTo(19f, 6.4f)
            lineTo(13.4f, 12f)
            lineTo(19f, 17.6f)
            lineTo(17.6f, 19f)
            lineTo(12f, 13.4f)
            lineTo(6.4f, 19f)
            lineTo(5f, 17.6f)
            lineTo(10.6f, 12f)
            lineTo(5f, 6.4f)
            close()
        }
    }

}

private fun buildIcon(
    name: String,
    evenOdd: Boolean = false,
    block: PathBuilder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = "Rusty.$name",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(
        fill = SolidColor(Color.Black),
        pathFillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
    ) {
        block()
    }
}.build()

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    val k = r * 0.5522848f
    moveTo(cx, cy - r)
    curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
    curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
    curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
    curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
    close()
}
