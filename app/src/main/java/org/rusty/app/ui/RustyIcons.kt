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


    val Menu: ImageVector by lazy {
        buildIcon("Menu") {
            moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 8f); lineTo(4f, 8f); close()
            moveTo(4f, 11f); lineTo(20f, 11f); lineTo(20f, 13f); lineTo(4f, 13f); close()
            moveTo(4f, 16f); lineTo(20f, 16f); lineTo(20f, 18f); lineTo(4f, 18f); close()
        }
    }

    val Folder: ImageVector by lazy {
        buildIcon("Folder") {
            moveTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f); lineTo(21f, 8f)
            lineTo(21f, 19f); lineTo(3f, 19f); close()
        }
    }

    val FolderOpen: ImageVector by lazy {
        buildIcon("FolderOpen") {
            moveTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f); lineTo(20f, 8f)
            lineTo(20f, 10f); lineTo(5f, 10f); lineTo(3f, 19f); close()
            moveTo(5.6f, 11f); lineTo(22f, 11f); lineTo(19.5f, 19f); lineTo(3f, 19f); close()
        }
    }

    val FilePlus: ImageVector by lazy {
        buildIcon("FilePlus") {
            moveTo(5f, 3f); lineTo(14f, 3f); lineTo(19f, 8f); lineTo(19f, 21f)
            lineTo(5f, 21f); close()
            moveTo(11f, 10f); lineTo(13f, 10f); lineTo(13f, 13f); lineTo(16f, 13f)
            lineTo(16f, 15f); lineTo(13f, 15f); lineTo(13f, 18f); lineTo(11f, 18f)
            lineTo(11f, 15f); lineTo(8f, 15f); lineTo(8f, 13f); lineTo(11f, 13f); close()
        }
    }

    val FolderPlus: ImageVector by lazy {
        buildIcon("FolderPlus") {
            moveTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f); lineTo(21f, 8f)
            lineTo(21f, 19f); lineTo(3f, 19f); close()
            moveTo(11f, 10.5f); lineTo(13f, 10.5f); lineTo(13f, 13f); lineTo(15.5f, 13f)
            lineTo(15.5f, 15f); lineTo(13f, 15f); lineTo(13f, 17.5f); lineTo(11f, 17.5f)
            lineTo(11f, 15f); lineTo(8.5f, 15f); lineTo(8.5f, 13f); lineTo(11f, 13f); close()
        }
    }

    val Search: ImageVector by lazy {
        buildIcon("Search") {
            moveTo(10.5f, 4f); curveTo(14.1f, 4f, 17f, 6.9f, 17f, 10.5f)
            curveTo(17f, 14.1f, 14.1f, 17f, 10.5f, 17f)
            curveTo(6.9f, 17f, 4f, 14.1f, 4f, 10.5f)
            curveTo(4f, 6.9f, 6.9f, 4f, 10.5f, 4f); close()
            moveTo(10.5f, 6f); curveTo(8f, 6f, 6f, 8f, 6f, 10.5f)
            curveTo(6f, 13f, 8f, 15f, 10.5f, 15f)
            curveTo(13f, 15f, 15f, 13f, 15f, 10.5f)
            curveTo(15f, 8f, 13f, 6f, 10.5f, 6f); close()
            moveTo(15.2f, 13.8f); lineTo(20.4f, 19f); lineTo(19f, 20.4f)
            lineTo(13.8f, 15.2f); close()
        }
    }

    val Copy: ImageVector by lazy {
        buildIcon("Copy", evenOdd = true) {
            moveTo(8f, 8f); lineTo(20f, 8f); lineTo(20f, 21f); lineTo(8f, 21f); close()
            moveTo(10f, 10f); lineTo(10f, 19f); lineTo(18f, 19f); lineTo(18f, 10f); close()
            moveTo(4f, 3f); lineTo(16f, 3f); lineTo(16f, 5f); lineTo(6f, 5f)
            lineTo(6f, 17f); lineTo(4f, 17f); close()
        }
    }

    val Trash: ImageVector by lazy {
        buildIcon("Trash", evenOdd = true) {
            moveTo(6f, 7f); lineTo(18f, 7f); lineTo(17f, 21f); lineTo(7f, 21f); close()
            moveTo(8f, 9f); lineTo(8.7f, 19f); lineTo(15.3f, 19f); lineTo(16f, 9f); close()
            moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 6f); lineTo(4f, 6f); close()
            moveTo(9f, 2f); lineTo(15f, 2f); lineTo(15f, 3.5f); lineTo(9f, 3.5f); close()
        }
    }

    val Maximize: ImageVector by lazy {
        buildIcon("Maximize") {
            moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 6f); lineTo(6f, 6f)
            lineTo(6f, 10f); lineTo(4f, 10f); close()
            moveTo(20f, 4f); lineTo(20f, 10f); lineTo(18f, 10f); lineTo(18f, 6f)
            lineTo(14f, 6f); lineTo(14f, 4f); close()
            moveTo(4f, 14f); lineTo(6f, 14f); lineTo(6f, 18f); lineTo(10f, 18f)
            lineTo(10f, 20f); lineTo(4f, 20f); close()
            moveTo(18f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f)
            lineTo(14f, 18f); lineTo(18f, 18f); close()
        }
    }

    val Minimize: ImageVector by lazy {
        buildIcon("Minimize") {
            moveTo(4f, 9f); lineTo(9f, 9f); lineTo(9f, 4f); lineTo(11f, 4f)
            lineTo(11f, 11f); lineTo(4f, 11f); close()
            moveTo(13f, 4f); lineTo(15f, 4f); lineTo(15f, 9f); lineTo(20f, 9f)
            lineTo(20f, 11f); lineTo(13f, 11f); close()
            moveTo(4f, 13f); lineTo(11f, 13f); lineTo(11f, 20f); lineTo(9f, 20f)
            lineTo(9f, 15f); lineTo(4f, 15f); close()
            moveTo(13f, 13f); lineTo(20f, 13f); lineTo(20f, 15f); lineTo(15f, 15f)
            lineTo(15f, 20f); lineTo(13f, 20f); close()
        }
    }

    val Terminal: ImageVector by lazy {
        buildIcon("Terminal") {
            moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
            moveTo(6f, 7f); lineTo(6f, 17f); lineTo(18f, 17f); lineTo(18f, 7f); close()
            moveTo(8f, 9f); lineTo(12f, 12f); lineTo(8f, 15f); lineTo(8f, 13.4f)
            lineTo(9.8f, 12f); lineTo(8f, 10.6f); close()
            moveTo(12.5f, 13.6f); lineTo(16f, 13.6f); lineTo(16f, 15f); lineTo(12.5f, 15f); close()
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
        fill = SolidColor(RustyPalette.Scrim),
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
