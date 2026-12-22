package com.ludosovereign.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Small robot head for bot seats (material-icons-core has no robot, and the extended set is ~10 MB). */
val RobotIcon: ImageVector by lazy {
    ImageVector.Builder("Robot", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            // Antenna
            moveTo(11f, 2f); lineTo(13f, 2f); lineTo(13f, 5f); lineTo(11f, 5f); close()
            // Head with two eye holes and a mouth slot
            moveTo(6f, 5f); lineTo(18f, 5f)
            arcToRelative(3f, 3f, 0f, false, true, 3f, 3f); lineTo(21f, 16f)
            arcToRelative(3f, 3f, 0f, false, true, -3f, 3f); lineTo(6f, 19f)
            arcToRelative(3f, 3f, 0f, false, true, -3f, -3f); lineTo(3f, 8f)
            arcToRelative(3f, 3f, 0f, false, true, 3f, -3f); close()
            moveTo(7f, 9f); lineTo(10f, 9f); lineTo(10f, 12f); lineTo(7f, 12f); close()
            moveTo(14f, 9f); lineTo(17f, 9f); lineTo(17f, 12f); lineTo(14f, 12f); close()
            moveTo(8f, 14.5f); lineTo(16f, 14.5f); lineTo(16f, 16f); lineTo(8f, 16f); close()
            // Ears
            moveTo(1f, 10f); lineTo(2.5f, 10f); lineTo(2.5f, 14f); lineTo(1f, 14f); close()
            moveTo(21.5f, 10f); lineTo(23f, 10f); lineTo(23f, 14f); lineTo(21.5f, 14f); close()
            // Neck/shoulders
            moveTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 23f); lineTo(6f, 23f); close()
        }
    }.build()
}

/** Trophy cup for Stats & History. */
val TrophyIcon: ImageVector by lazy {
    ImageVector.Builder("Trophy", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            // Cup with side handles
            moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 5f); lineTo(21f, 5f); lineTo(21f, 8f)
            arcToRelative(4f, 4f, 0f, false, true, -3.6f, 4f)
            arcToRelative(6f, 6f, 0f, false, true, -4.4f, 3.9f); lineTo(13f, 18f); lineTo(16f, 18f); lineTo(16f, 21f)
            lineTo(8f, 21f); lineTo(8f, 18f); lineTo(11f, 18f); lineTo(11f, 15.9f)
            arcToRelative(6f, 6f, 0f, false, true, -4.4f, -3.9f)
            arcToRelative(4f, 4f, 0f, false, true, -3.6f, -4f); lineTo(3f, 5f); lineTo(6f, 5f); close()
            moveTo(5f, 7f); lineTo(5f, 8f); arcToRelative(2f, 2f, 0f, false, false, 1.1f, 1.8f); lineTo(6f, 7f); close()
            moveTo(19f, 7f); lineTo(18f, 7f); lineTo(17.9f, 9.8f); arcToRelative(2f, 2f, 0f, false, false, 1.1f, -1.8f); close()
        }
    }.build()
}

/** Two beamed notes for Audio Studio. */
val MusicIcon: ImageVector by lazy {
    ImageVector.Builder("Music", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(9f, 4f); lineTo(21f, 2f); lineTo(21f, 16f)
            arcToRelative(3f, 3f, 0f, true, true, -2f, -2.83f); lineTo(19f, 6.4f); lineTo(11f, 7.7f); lineTo(11f, 18f)
            arcToRelative(3f, 3f, 0f, true, true, -2f, -2.83f); close()
        }
    }.build()
}

private fun ImageVector.Builder.strokes(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round, pathBuilder = block)

private fun ImageVector.Builder.microphone() {
    path(fill = SolidColor(Color.Black)) {
        moveTo(9f, 5f); arcToRelative(3f, 3f, 0f, false, true, 6f, 0f); lineTo(15f, 11f)
        arcToRelative(3f, 3f, 0f, false, true, -6f, 0f); close()
    }
    strokes { moveTo(6f, 11f); arcToRelative(6f, 6f, 0f, false, false, 12f, 0f); moveTo(12f, 17f); lineTo(12f, 21f); moveTo(9f, 21f); lineTo(15f, 21f) }
}

val MicIcon: ImageVector by lazy { ImageVector.Builder("Mic", 24.dp, 24.dp, 24f, 24f).apply { microphone() }.build() }

val MicOffIcon: ImageVector by lazy {
    ImageVector.Builder("MicOff", 24.dp, 24.dp, 24f, 24f).apply { microphone(); strokes { moveTo(4f, 3f); lineTo(20f, 21f) } }.build()
}

/** Loudspeaker with sound waves: call audio plays on the speaker. */
val SpeakerIcon: ImageVector by lazy {
    ImageVector.Builder("Speaker", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) { moveTo(3f, 9f); lineTo(7f, 9f); lineTo(12f, 4f); lineTo(12f, 20f); lineTo(7f, 15f); lineTo(3f, 15f); close() }
        strokes { moveTo(15.5f, 8.5f); arcToRelative(5f, 5f, 0f, false, true, 0f, 7f); moveTo(18f, 5.5f); arcToRelative(9f, 9f, 0f, false, true, 0f, 13f) }
    }.build()
}

/** Phone handset: call audio plays on the earpiece or headset. */
val EarpieceIcon: ImageVector by lazy {
    ImageVector.Builder("Earpiece", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6.6f, 10.8f); curveToRelative(1.4f, 2.8f, 3.8f, 5.1f, 6.6f, 6.6f); lineToRelative(2.2f, -2.2f)
            curveToRelative(0.3f, -0.3f, 0.7f, -0.4f, 1f, -0.2f); curveToRelative(1.1f, 0.4f, 2.3f, 0.6f, 3.6f, 0.6f)
            curveToRelative(0.6f, 0f, 1f, 0.4f, 1f, 1f); lineTo(21f, 20f); curveToRelative(0f, 0.6f, -0.4f, 1f, -1f, 1f)
            curveToRelative(-9.4f, 0f, -17f, -7.6f, -17f, -17f); curveToRelative(0f, -0.6f, 0.4f, -1f, 1f, -1f); lineToRelative(3.5f, 0f)
            curveToRelative(0.6f, 0f, 1f, 0.4f, 1f, 1f); curveToRelative(0f, 1.3f, 0.2f, 2.5f, 0.6f, 3.6f)
            curveToRelative(0.1f, 0.4f, 0f, 0.7f, -0.2f, 1f); close()
        }
    }.build()
}
