package io.nyxchat.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object NyxIcons {
    private val Black = SolidColor(Color.Black)

    private fun strokeVec(name: String, width: Float = 1.9f, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private fun ImageVector.Builder.strokePath(w: Float = 1.9f, draw: PathBuilder.() -> Unit) {
        path(
            fill = null,
            stroke = Black,
            strokeLineWidth = w,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        )
    }

    private fun ImageVector.Builder.fillPath(draw: PathBuilder.() -> Unit) {
        path(fill = Black, stroke = null, pathBuilder = draw)
    }

    val Menu: ImageVector by lazy {
        strokeVec("Menu") {
            strokePath {
                moveTo(4f, 6.5f); horizontalLineTo(20f)
                moveTo(4f, 12f); horizontalLineTo(16f)
                moveTo(4f, 17.5f); horizontalLineTo(20f)
            }
        }
    }

    val Back: ImageVector by lazy {
        strokeVec("Back") {
            strokePath(2.1f) {
                moveTo(14.5f, 6.5f); lineTo(9f, 12f); lineTo(14.5f, 17.5f)
            }
        }
    }

    val NewChat: ImageVector by lazy {
        strokeVec("NewChat") {
            strokePath(1.8f) {
                moveTo(4f, 6f); quadTo(4f, 4f, 6f, 4f); horizontalLineTo(18f); quadTo(20f, 4f, 20f, 6f)
                verticalLineTo(15f); quadTo(20f, 17f, 18f, 17f); horizontalLineTo(9f)
                lineTo(4f, 20.5f); close()
                moveTo(12f, 7.8f); verticalLineTo(13.2f)
                moveTo(9.3f, 10.5f); horizontalLineTo(14.7f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        strokeVec("MoreVert") {
            fillPath {
                moveTo(12f, 5.2f); arcTo(1.3f, 1.3f, 0f, true, true, 11.99f, 5.2f); close()
                moveTo(12f, 10.7f); arcTo(1.3f, 1.3f, 0f, true, true, 11.99f, 10.7f); close()
                moveTo(12f, 16.2f); arcTo(1.3f, 1.3f, 0f, true, true, 11.99f, 16.2f); close()
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeVec("Search") {
            strokePath(1.85f) {
                moveTo(10.5f, 4.5f)
                arcTo(6f, 6f, 0f, true, true, 10.49f, 4.5f); close()
                moveTo(15f, 15f); lineTo(19.5f, 19.5f)
            }
        }
    }

    val ModelNodes: ImageVector by lazy {
        strokeVec("ModelNodes") {
            strokePath(1.65f) {
                moveTo(12f, 3.5f); arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f); close()
                moveTo(12f, 8f); lineTo(8.5f, 14.5f); lineTo(15.5f, 14.5f); close()
            }
            fillPath {
                moveTo(12f, 6.7f); arcTo(1.4f, 1.4f, 0f, true, true, 11.99f, 6.7f); close()
                moveTo(8.5f, 13.1f); arcTo(1.4f, 1.4f, 0f, true, true, 8.49f, 13.1f); close()
                moveTo(15.5f, 13.1f); arcTo(1.4f, 1.4f, 0f, true, true, 15.49f, 13.1f); close()
            }
        }
    }

    val ThinkingSpark: ImageVector by lazy {
        strokeVec("ThinkingSpark") {
            strokePath(1.75f) {
                moveTo(12f, 3.5f)
                quadTo(13.5f, 10.5f, 20.5f, 12f)
                quadTo(13.5f, 13.5f, 12f, 20.5f)
                quadTo(10.5f, 13.5f, 3.5f, 12f)
                quadTo(10.5f, 10.5f, 12f, 3.5f); close()
            }
            fillPath {
                moveTo(18.5f, 4.2f); arcTo(1.3f, 1.3f, 0f, true, true, 18.49f, 4.2f); close()
            }
        }
    }

    val Plus: ImageVector by lazy {
        strokeVec("Plus") {
            strokePath(2f) {
                moveTo(12f, 5.5f); verticalLineTo(18.5f)
                moveTo(5.5f, 12f); horizontalLineTo(18.5f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        strokeVec("ArrowUp") {
            strokePath(2.1f) {
                moveTo(12f, 18.5f); verticalLineTo(5.5f)
                moveTo(6.8f, 10.5f); lineTo(12f, 5.3f); lineTo(17.2f, 10.5f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        strokeVec("ArrowDown") {
            strokePath(2.1f) {
                moveTo(12f, 5.5f); verticalLineTo(18.5f)
                moveTo(6.8f, 13.5f); lineTo(12f, 18.7f); lineTo(17.2f, 13.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeVec("Close") {
            strokePath(2.1f) {
                moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeVec("Copy") {
            strokePath(1.7f) {
                moveTo(9f, 9f); horizontalLineTo(18.5f); verticalLineTo(20f); horizontalLineTo(9f); close()
                moveTo(5.5f, 15f); verticalLineTo(5f); horizontalLineTo(14.5f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        strokeVec("Refresh") {
            strokePath(1.8f) {
                moveTo(19f, 12f)
                arcTo(7f, 7f, 0f, true, true, 16.9f, 7f)
                moveTo(17.5f, 4.5f); verticalLineTo(8.2f); horizontalLineTo(13.8f)
            }
        }
    }

    val Edit: ImageVector by lazy {
        strokeVec("Edit") {
            strokePath(1.75f) {
                moveTo(4.5f, 19.5f); lineTo(5.5f, 15.2f); lineTo(16f, 4.7f)
                lineTo(19.3f, 8f); lineTo(8.8f, 18.5f); close()
                moveTo(14f, 6.7f); lineTo(17.3f, 10f)
            }
        }
    }

    val Rewind: ImageVector by lazy {
        strokeVec("Rewind") {
            strokePath(1.8f) {
                moveTo(7f, 9.5f); horizontalLineTo(14.5f)
                arcTo(4.2f, 4.2f, 0f, true, true, 14.5f, 17.9f); horizontalLineTo(8.5f)
                moveTo(10f, 6.5f); lineTo(6.5f, 9.5f); lineTo(10f, 12.5f)
            }
        }
    }

    val Delete: ImageVector by lazy {
        strokeVec("Delete") {
            strokePath(1.75f) {
                moveTo(5.5f, 7f); horizontalLineTo(18.5f)
                moveTo(9.5f, 7f); verticalLineTo(4.8f); horizontalLineTo(14.5f); verticalLineTo(7f)
                moveTo(7.2f, 7f); lineTo(8.2f, 19f); horizontalLineTo(15.8f); lineTo(16.8f, 7f)
            }
        }
    }

    val Camera: ImageVector by lazy {
        strokeVec("Camera") {
            strokePath(1.75f) {
                moveTo(4f, 8.5f); horizontalLineTo(8f); lineTo(9.5f, 6f); horizontalLineTo(14.5f)
                lineTo(16f, 8.5f); horizontalLineTo(20f); verticalLineTo(18.5f); horizontalLineTo(4f); close()
                moveTo(12f, 10.2f); arcTo(3.3f, 3.3f, 0f, true, true, 11.99f, 10.2f); close()
            }
        }
    }

    val Gallery: ImageVector by lazy {
        strokeVec("Gallery") {
            strokePath(1.75f) {
                moveTo(4f, 5.5f); horizontalLineTo(20f); verticalLineTo(18.5f); horizontalLineTo(4f); close()
                moveTo(5.5f, 16.5f); lineTo(10f, 11.5f); lineTo(13.5f, 14.5f); lineTo(16f, 12f); lineTo(18.8f, 16.5f)
            }
            fillPath {
                moveTo(8.5f, 8.2f); arcTo(1.3f, 1.3f, 0f, true, true, 8.49f, 8.2f); close()
            }
        }
    }

    val UploadFile: ImageVector by lazy {
        strokeVec("UploadFile") {
            strokePath(1.75f) {
                moveTo(6.5f, 4f); horizontalLineTo(14f); lineTo(17.5f, 7.5f); verticalLineTo(20f); horizontalLineTo(6.5f); close()
                moveTo(14f, 4f); verticalLineTo(7.5f); horizontalLineTo(17.5f)
                moveTo(12f, 16f); verticalLineTo(10.5f)
                moveTo(9.5f, 12.8f); lineTo(12f, 10.2f); lineTo(14.5f, 12.8f)
            }
        }
    }

    val Globe: ImageVector by lazy {
        strokeVec("Globe") {
            strokePath(1.7f) {
                moveTo(12f, 3.8f); arcTo(8.2f, 8.2f, 0f, true, true, 11.99f, 3.8f); close()
                moveTo(3.8f, 12f); horizontalLineTo(20.2f)
                moveTo(12f, 3.8f); quadTo(16.2f, 12f, 12f, 20.2f); quadTo(7.8f, 12f, 12f, 3.8f)
            }
        }
    }

    val WorkspaceCube: ImageVector by lazy {
        strokeVec("WorkspaceCube") {
            strokePath(1.7f) {
                moveTo(12f, 3.5f); lineTo(19.5f, 7.8f); verticalLineTo(16.2f); lineTo(12f, 20.5f)
                lineTo(4.5f, 16.2f); verticalLineTo(7.8f); close()
                moveTo(4.5f, 7.8f); lineTo(12f, 12f); lineTo(19.5f, 7.8f)
                moveTo(12f, 12f); verticalLineTo(20.5f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        strokeVec("Folder") {
            strokePath(1.75f) {
                moveTo(4f, 6.5f); horizontalLineTo(10f); lineTo(12f, 8.8f); horizontalLineTo(20f)
                verticalLineTo(18f); horizontalLineTo(4f); close()
            }
        }
    }

    val ExtensionPuzzle: ImageVector by lazy {
        strokeVec("ExtensionPuzzle") {
            strokePath(1.7f) {
                moveTo(6f, 8f); horizontalLineTo(10f)
                arcTo(2f, 2f, 0f, true, true, 14f, 8f)
                horizontalLineTo(18f); verticalLineTo(12f)
                arcTo(2f, 2f, 0f, true, true, 18f, 16f)
                verticalLineTo(19f); horizontalLineTo(6f); close()
            }
        }
    }

    val Compress: ImageVector by lazy {
        strokeVec("Compress") {
            strokePath(1.75f) {
                moveTo(4.5f, 5.5f); horizontalLineTo(19.5f); verticalLineTo(18.5f); horizontalLineTo(4.5f); close()
                moveTo(4.5f, 9.5f); horizontalLineTo(19.5f)
                moveTo(9.5f, 13.8f); horizontalLineTo(14.5f)
            }
        }
    }

    val SettingsGear: ImageVector by lazy {
        strokeVec("SettingsGear") {
            strokePath(1.7f) {
                moveTo(12f, 4f); lineTo(19f, 8f); verticalLineTo(16f); lineTo(12f, 20f); lineTo(5f, 16f); verticalLineTo(8f); close()
                moveTo(12f, 9.2f); arcTo(2.8f, 2.8f, 0f, true, true, 11.99f, 9.2f); close()
            }
        }
    }

    val AssistantFace: ImageVector by lazy {
        strokeVec("AssistantFace") {
            strokePath(1.75f) {
                moveTo(12f, 4f); arcTo(8f, 8f, 0f, true, true, 11.99f, 4f); close()
                moveTo(8.8f, 14f); quadTo(12f, 16.8f, 15.2f, 14f)
            }
            fillPath {
                moveTo(9.2f, 9.8f); arcTo(1.1f, 1.1f, 0f, true, true, 9.19f, 9.8f); close()
                moveTo(14.8f, 9.8f); arcTo(1.1f, 1.1f, 0f, true, true, 14.79f, 9.8f); close()
            }
        }
    }

    val ChartStats: ImageVector by lazy {
        strokeVec("ChartStats") {
            strokePath(1.8f) {
                moveTo(5f, 5.5f); verticalLineTo(18.5f); horizontalLineTo(19.5f)
                moveTo(8.5f, 15.5f); verticalLineTo(12f)
                moveTo(12.5f, 15.5f); verticalLineTo(7.5f)
                moveTo(16.5f, 15.5f); verticalLineTo(10f)
            }
        }
    }

    val HistoryClock: ImageVector by lazy {
        strokeVec("HistoryClock") {
            strokePath(1.75f) {
                moveTo(12f, 4f); arcTo(8f, 8f, 0f, true, true, 11.99f, 4f); close()
                moveTo(12f, 8f); verticalLineTo(12.5f); lineTo(15.2f, 14.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeVec("ChevronRight") {
            strokePath(1.9f) {
                moveTo(9.5f, 7f); lineTo(14.5f, 12f); lineTo(9.5f, 17f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeVec("ChevronDown") {
            strokePath(1.9f) {
                moveTo(7f, 9.5f); lineTo(12f, 14.5f); lineTo(17f, 9.5f)
            }
        }
    }

    val ChevronCollapsed: ImageVector by lazy { ChevronRight }

    val Eye: ImageVector by lazy {
        strokeVec("Eye") {
            strokePath(1.7f) {
                moveTo(3.5f, 12f); quadTo(12f, 5.5f, 20.5f, 12f); quadTo(12f, 18.5f, 3.5f, 12f); close()
                moveTo(12f, 9.7f); arcTo(2.3f, 2.3f, 0f, true, true, 11.99f, 9.7f); close()
            }
        }
    }

    val EyeOff: ImageVector by lazy {
        strokeVec("EyeOff") {
            strokePath(1.7f) {
                moveTo(3.5f, 12f); quadTo(12f, 5.5f, 20.5f, 12f); quadTo(12f, 18.5f, 3.5f, 12f); close()
                moveTo(4.5f, 4.5f); lineTo(19.5f, 19.5f)
            }
        }
    }

    val Plug: ImageVector by lazy {
        strokeVec("Plug") {
            strokePath(1.75f) {
                moveTo(7.5f, 9f); horizontalLineTo(16.5f); verticalLineTo(13.5f)
                quadTo(16.5f, 16.5f, 12f, 16.5f); quadTo(7.5f, 16.5f, 7.5f, 13.5f); close()
                moveTo(9.5f, 5f); verticalLineTo(9f)
                moveTo(14.5f, 5f); verticalLineTo(9f)
                moveTo(12f, 16.5f); verticalLineTo(20f)
            }
        }
    }

    val Save: ImageVector by lazy {
        strokeVec("Save") {
            strokePath(1.75f) {
                moveTo(5f, 4.5f); horizontalLineTo(16f); lineTo(19f, 7.5f); verticalLineTo(19.5f); horizontalLineTo(5f); close()
                moveTo(8.5f, 4.5f); verticalLineTo(9f); horizontalLineTo(14.5f); verticalLineTo(4.5f)
                moveTo(8.5f, 19.5f); verticalLineTo(14f); horizontalLineTo(15.5f); verticalLineTo(19.5f)
            }
        }
    }

    val Share: ImageVector by lazy {
        strokeVec("Share") {
            strokePath(1.75f) {
                moveTo(14f, 5f); horizontalLineTo(19f); verticalLineTo(10f)
                moveTo(12f, 12f); lineTo(19f, 5f)
                moveTo(11f, 6.5f); horizontalLineTo(5.5f); verticalLineTo(18.5f); horizontalLineTo(17.5f); verticalLineTo(13f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokeVec("Check") {
            strokePath(2.1f) {
                moveTo(5.5f, 12.5f); lineTo(10f, 17f); lineTo(18.5f, 7.5f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        strokeVec("Terminal") {
            strokePath(1.75f) {
                moveTo(4f, 5.5f); horizontalLineTo(20f); verticalLineTo(18.5f); horizontalLineTo(4f); close()
                moveTo(7.5f, 9.5f); lineTo(11f, 12f); lineTo(7.5f, 14.5f)
                moveTo(12.5f, 14.5f); horizontalLineTo(16.5f)
            }
        }
    }

    val Info: ImageVector by lazy {
        strokeVec("Info") {
            strokePath(1.75f) {
                moveTo(12f, 4f); arcTo(8f, 8f, 0f, true, true, 11.99f, 4f); close()
                moveTo(12f, 11f); verticalLineTo(16f)
            }
            fillPath {
                moveTo(12f, 7.5f); arcTo(1.1f, 1.1f, 0f, true, true, 11.99f, 7.5f); close()
            }
        }
    }

    val Reset: ImageVector by lazy { Refresh }

    val Wrench: ImageVector by lazy {
        strokeVec("Wrench") {
            strokePath(1.75f) {
                moveTo(6f, 18f); lineTo(12.5f, 11.5f)
                arcTo(4f, 4f, 0f, true, true, 18f, 6f)
                lineTo(15.5f, 8.5f); lineTo(14f, 7f); lineTo(16.5f, 4.5f)
            }
        }
    }

    val ChatBubble: ImageVector by lazy {
        strokeVec("ChatBubble") {
            strokePath(1.75f) {
                moveTo(4.5f, 5.5f); horizontalLineTo(19.5f); verticalLineTo(15.5f); horizontalLineTo(10f)
                lineTo(5.5f, 19f); verticalLineTo(15.5f); horizontalLineTo(4.5f); close()
                moveTo(8f, 9.2f); horizontalLineTo(16f)
                moveTo(8f, 12f); horizontalLineTo(13.5f)
            }
        }
    }

    val LinkMcp: ImageVector by lazy {
        strokeVec("LinkMcp") {
            strokePath(1.75f) {
                moveTo(9.5f, 14.5f); lineTo(7.5f, 16.5f); arcTo(3f, 3f, 0f, true, true, 3.3f, 12.3f); lineTo(5.3f, 10.3f)
                moveTo(14.5f, 9.5f); lineTo(16.5f, 7.5f); arcTo(3f, 3f, 0f, true, true, 20.7f, 11.7f); lineTo(18.7f, 13.7f)
                moveTo(9.2f, 14.8f); lineTo(14.8f, 9.2f)
            }
        }
    }

    val PhoneTheme: ImageVector by lazy {
        strokeVec("PhoneTheme") {
            strokePath(1.75f) {
                moveTo(7.5f, 4f); horizontalLineTo(16.5f); verticalLineTo(20f); horizontalLineTo(7.5f); close()
                moveTo(10.5f, 17f); horizontalLineTo(13.5f)
            }
        }
    }

    val Crop: ImageVector by lazy {
        strokeVec("Crop") {
            strokePath(1.8f) {
                moveTo(7.5f, 4f); verticalLineTo(16.5f); horizontalLineTo(20f)
                moveTo(4f, 7.5f); horizontalLineTo(16.5f); verticalLineTo(20f)
            }
        }
    }

    val Brush: ImageVector by lazy { Edit }

    val ChevronUp: ImageVector by lazy {
        strokeVec("ChevronUp") {
            strokePath(1.9f) {
                moveTo(7f, 14.5f); lineTo(12f, 9.5f); lineTo(17f, 14.5f)
            }
        }
    }

    val AlertCircle: ImageVector by lazy {
        strokeVec("AlertCircle") {
            strokePath(1.8f) {
                moveTo(12f, 4f); arcTo(8f, 8f, 0f, true, true, 11.99f, 4f); close()
                moveTo(12f, 8f); verticalLineTo(12.6f)
            }
            fillPath {
                moveTo(12f, 15.8f); arcTo(1.1f, 1.1f, 0f, true, true, 11.99f, 15.8f); close()
            }
        }
    }

    val IdeaBulb: ImageVector by lazy {
        strokeVec("IdeaBulb") {
            strokePath(1.75f) {
                moveTo(9.2f, 15.2f)
                quadTo(6.5f, 13.2f, 6.5f, 10f)
                arcTo(5.5f, 5.5f, 0f, true, true, 17.5f, 10f)
                quadTo(17.5f, 13.2f, 14.8f, 15.2f)
                verticalLineTo(17f); horizontalLineTo(9.2f); close()
                moveTo(9.8f, 19.8f); horizontalLineTo(14.2f)
            }
        }
    }

    val Clipboard: ImageVector by lazy {
        strokeVec("Clipboard") {
            strokePath(1.75f) {
                moveTo(9f, 5.5f); horizontalLineTo(6.5f); verticalLineTo(19.5f); horizontalLineTo(17.5f); verticalLineTo(5.5f); horizontalLineTo(15f)
                moveTo(9f, 4f); horizontalLineTo(15f); verticalLineTo(7f); horizontalLineTo(9f); close()
                moveTo(9f, 11.5f); horizontalLineTo(15f)
                moveTo(9f, 15f); horizontalLineTo(13.5f)
            }
        }
    }

    val Calendar: ImageVector by lazy {
        strokeVec("Calendar") {
            strokePath(1.75f) {
                moveTo(4.5f, 6.5f); horizontalLineTo(19.5f); verticalLineTo(19.5f); horizontalLineTo(4.5f); close()
                moveTo(4.5f, 10.5f); horizontalLineTo(19.5f)
                moveTo(8.5f, 4f); verticalLineTo(7.5f)
                moveTo(15.5f, 4f); verticalLineTo(7.5f)
            }
        }
    }

    val Code: ImageVector by lazy {
        strokeVec("Code") {
            strokePath(1.85f) {
                moveTo(8.5f, 8f); lineTo(4.2f, 12f); lineTo(8.5f, 16f)
                moveTo(15.5f, 8f); lineTo(19.8f, 12f); lineTo(15.5f, 16f)
                moveTo(13.5f, 6.5f); lineTo(10.5f, 17.5f)
            }
        }
    }

    val MagicWand: ImageVector by lazy {
        strokeVec("MagicWand") {
            strokePath(1.75f) {
                moveTo(4.5f, 19.5f); lineTo(15f, 9f)
                moveTo(12.8f, 6.8f); lineTo(17.2f, 11.2f)
                moveTo(17.5f, 3.8f); verticalLineTo(6.8f)
                moveTo(16f, 5.3f); horizontalLineTo(19f)
                moveTo(19.2f, 13.2f); verticalLineTo(15.6f)
                moveTo(18f, 14.4f); horizontalLineTo(20.4f)
            }
        }
    }

    val Book: ImageVector by lazy {
        strokeVec("Book") {
            strokePath(1.75f) {
                moveTo(12f, 6.5f); quadTo(8.5f, 5f, 4.5f, 6f); verticalLineTo(18.5f); quadTo(8.5f, 17.5f, 12f, 19f)
                quadTo(15.5f, 17.5f, 19.5f, 18.5f); verticalLineTo(6f); quadTo(15.5f, 5f, 12f, 6.5f); close()
                moveTo(12f, 6.5f); verticalLineTo(19f)
            }
        }
    }

    val FileDoc: ImageVector by lazy {
        strokeVec("FileDoc") {
            strokePath(1.75f) {
                moveTo(6.5f, 4f); horizontalLineTo(14f); lineTo(17.5f, 7.5f); verticalLineTo(20f); horizontalLineTo(6.5f); close()
                moveTo(14f, 4f); verticalLineTo(7.5f); horizontalLineTo(17.5f)
                moveTo(9f, 11.5f); horizontalLineTo(15f)
                moveTo(9f, 15f); horizontalLineTo(13.5f)
            }
        }
    }

    val FileEdit: ImageVector by lazy {
        strokeVec("FileEdit") {
            strokePath(1.75f) {
                moveTo(13.5f, 4f); horizontalLineTo(6.5f); verticalLineTo(20f); horizontalLineTo(15.5f)
                moveTo(13.5f, 16.8f); lineTo(18.8f, 11.5f); lineTo(20.5f, 13.2f); lineTo(15.2f, 18.5f); horizontalLineTo(13.5f); close()
            }
        }
    }

    val Download: ImageVector by lazy {
        strokeVec("Download") {
            strokePath(1.85f) {
                moveTo(12f, 4.5f); verticalLineTo(15f)
                moveTo(8f, 11.2f); lineTo(12f, 15.2f); lineTo(16f, 11.2f)
                moveTo(5f, 19f); horizontalLineTo(19f)
            }
        }
    }

    val Table: ImageVector by lazy {
        strokeVec("Table") {
            strokePath(1.75f) {
                moveTo(4f, 5.5f); horizontalLineTo(20f); verticalLineTo(18.5f); horizontalLineTo(4f); close()
                moveTo(4f, 10f); horizontalLineTo(20f)
                moveTo(4f, 14.2f); horizontalLineTo(20f)
                moveTo(9.5f, 5.5f); verticalLineTo(18.5f)
                moveTo(14.8f, 5.5f); verticalLineTo(18.5f)
            }
        }
    }

    val BubbleQuestion: ImageVector by lazy {
        strokeVec("BubbleQuestion") {
            strokePath(1.75f) {
                moveTo(4.5f, 5.5f); horizontalLineTo(19.5f); verticalLineTo(15.5f); horizontalLineTo(10f)
                lineTo(5.5f, 19f); verticalLineTo(15.5f); horizontalLineTo(4.5f); close()
                moveTo(10.2f, 8.8f); arcTo(1.8f, 1.6f, 0f, true, true, 12.6f, 10.6f); lineTo(12f, 11.2f); verticalLineTo(12f)
            }
            fillPath {
                moveTo(12f, 13.8f); arcTo(0.9f, 0.9f, 0f, true, true, 11.99f, 13.8f); close()
            }
        }
    }

    val RocketUpdate: ImageVector by lazy {
        strokeVec("RocketUpdate") {
            strokePath(1.75f) {
                moveTo(12f, 3.8f); quadTo(16.5f, 7.5f, 16.2f, 14f); lineTo(12f, 16.5f); lineTo(7.8f, 14f); quadTo(7.5f, 7.5f, 12f, 3.8f); close()
                moveTo(7.8f, 12.5f); lineTo(5f, 15.2f); lineTo(7.8f, 15.5f)
                moveTo(16.2f, 12.5f); lineTo(19f, 15.2f); lineTo(16.2f, 15.5f)
                moveTo(10.2f, 19.5f); lineTo(12f, 17.5f); lineTo(13.8f, 19.5f)
            }
        }
    }
}
