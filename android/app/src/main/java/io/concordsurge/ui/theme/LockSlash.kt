package io.concordsurge.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

private const val LOCK = "M17,9h-0.5V6.5a4.5,4.5 0 0 0 -9,0V9H7a2,2 0 0 0 -2,2v8a2,2 0 0 0 2,2h10a2,2 0 0 0 2,-2v-8a2,2 0 0 0 -2,-2z" +
    "M9.3,9V6.5a2.7,2.7 0 0 1 5.4,0V9z"

/** A padlock that is struck through, the sign of MitM. Material's own looks like a shopping bag. */
val LockSlash: ImageVector by lazy {
    ImageVector.Builder("LockSlash", 24.dp, 24.dp, 24f, 24f).apply {
        // The lock in two halves, with a gap for the stroke between them.
        listOf("M2.3,0L24,21.7L24,0z", "M0,2.7L21.3,24L0,24z").forEach { half ->
            group(clipPathData = addPathNodes(half)) {
                addPath(addPathNodes(LOCK), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.White))
            }
        }
        path(stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round) {
            moveTo(3f, 3.2f)
            lineTo(20.8f, 21f)
        }
    }.build()
}
