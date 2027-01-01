package app.fds

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size

/** 框架用的线条图标，画布 24。只画线，不填充。 */
internal object Glyph {
    private fun of(d: String, w: Float = 1.8f): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = w, strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Square,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Miter).build()

    val act by lazy { of("M5 12h14M13 6l6 6-6 6") }
    val chat by lazy { of("M4 5h16v11H10l-4 4v-4H4z") }
    val records by lazy { of("M4 6h16M4 12h16M4 18h10") }
    val me by lazy { of("M12 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21c0-4 3.5-6.5 8-6.5s8 2.5 8 6.5") }
    val gear by lazy { of("M12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6zM12 5.5a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13zM18.5 12L21.3 12M16.6 16.6L18.6 18.6M12 18.5L12 21.3M7.4 16.6L5.4 18.6M5.5 12L2.7 12M7.4 7.4L5.4 5.4M12 5.5L12 2.7M16.6 7.4L18.6 5.4") }
    val plus by lazy { of("M12 5v14M5 12h14") }
    val next by lazy { of("M9 5l7 7-7 7") }
    val check by lazy { of("M5 12.5l4.5 4.5L19 7.5") }
    val up by lazy { of("M12 19V5M6 11l6-6 6 6") }
    val search by lazy { of("M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14zM16 16l5 5") }
    val more by lazy { of("M12 5.5v.01M12 12v.01M12 18.5v.01", 2.6f) }
    val down by lazy { of("M6 9l6 6 6-6") }
    val back by lazy { of("M15 5l-7 7 7 7") }
    val copy by lazy { of("M9 9h11v11H9zM5 15H4V4h11v1") }
    val term by lazy { of("M5 7l5 5-5 5M12 18h7") }
    val calendar by lazy { of("M4 6h16v14H4zM4 10h16M8 3v4M16 3v4") }
    val folder by lazy { of("M3 6h7l2 2h9v11H3z") }
    val tray by lazy { of("M4 13l3-8h10l3 8v6H4zM4 13h5l1 2h4l1-2h5") }
    val plug by lazy { of("M9 3v5M15 3v5M6 8h12v3a6 6 0 0 1-12 0zM12 17v4") }
    val bin by lazy { of("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5") }
    val eye by lazy { of("M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12zM12 14.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z") }
    val grid by lazy { of("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z") }
    val info by lazy { of("M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 11v5M12 8v.01") }
    /** 1.9.294 四个主页用 */
    val app by lazy { of("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM16.5 13v7M13 16.5h7") }
    val image by lazy { of("M4 5h16v14H4zM4 16l5-5 4 4 2.5-2.5L20 17M15.5 9v.01") }
    val globe by lazy { of("M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM3 12h18M12 3c3.5 3.5 3.5 14.500 0 18M12 3c-3.5 3.5-3.5 14.500 0 18") }
    val tools by lazy { of("M4 8h16v12H4zM9 8V4h6v4M4 13h16") }
    val shield by lazy { of("M12 3l8 3v6c0 5-3.5 8-8 9.500C7.500 20 4 17 4 12V6z") }
    val look by lazy { of("M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 3v18M12 7.500h6.500M12 12h9M12 16.500h6.500") }
    val phone by lazy { of("M7 3h10v18H7zM11 17.500h2") }
    val code by lazy { of("M8 7l-5 5 5 5M16 7l5 5-5 5") }
    val people by lazy { of("M9 11a3.500 3.500 0 1 0 0-7 3.500 3.500 0 0 0 0 7zM2.500 20c0-3.500 3-5.500 6.500-5.500s6.500 2 6.500 5.500M16 4.500a3.500 3.500 0 0 1 0 6.200M18 15c2 .8 3.500 2.500 3.500 5") }
    val close by lazy { of("M6 6l12 12M18 6L6 18") }
    val star by lazy { of("M12 4l2.5 5.2 5.7.7-4.2 3.9 1.1 5.7-5.1-2.8-5.1 2.8 1.1-5.7-4.2-3.9 5.7-.7z") }
}

@Composable
internal fun GlyphIcon(v: ImageVector, color: Int = LocalSkin.current.ink, size: Int = 24, label: String? = null, modifier: Modifier = Modifier) =
    Icon(v, label, modifier.size(size.dp), tint = Color(color))
