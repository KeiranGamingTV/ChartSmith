package com.keiranhaas.chartsmith

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private fun line(block: PathBuilder.() -> Unit) = ImageVector.Builder("icon", 24.dp, 24.dp, 24f, 24f).apply {
    path(
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round
    ) { block() }
}.build()

private fun solid(block: PathBuilder.() -> Unit) = ImageVector.Builder("icon", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) { block() }
}.build()

private fun PathBuilder.circle(x: Float, y: Float, r: Float) {
    moveTo(x - r, y)
    arcTo(r, r, 0f, true, true, x + r, y)
    arcTo(r, r, 0f, true, true, x - r, y)
    close()
}

object AppIcons {
    val Back = line {
        moveTo(19f, 12f); lineTo(5f, 12f)
        moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
    }
    val Undo = line {
        moveTo(9f, 6f); lineTo(4f, 11f); lineTo(9f, 16f)
        moveTo(4f, 11f); lineTo(14f, 11f)
        arcTo(5f, 5f, 0f, false, true, 14f, 21f)
        lineTo(8f, 21f)
    }
    val Redo = line {
        moveTo(15f, 6f); lineTo(20f, 11f); lineTo(15f, 16f)
        moveTo(20f, 11f); lineTo(10f, 11f)
        arcTo(5f, 5f, 0f, false, false, 10f, 21f)
        lineTo(16f, 21f)
    }
    val Save = line {
        moveTo(12f, 4f); lineTo(12f, 15f)
        moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f)
        moveTo(5f, 19f); lineTo(19f, 19f)
    }
    val More = solid {
        circle(12f, 5f, 1.9f)
        circle(12f, 12f, 1.9f)
        circle(12f, 19f, 1.9f)
    }
    val Play = solid {
        moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
    }
    val Pause = solid {
        moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close()
        moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close()
    }
    val ZoomIn = line {
        circle(10f, 10f, 6f)
        moveTo(14.5f, 14.5f); lineTo(20f, 20f)
        moveTo(7f, 10f); lineTo(13f, 10f)
        moveTo(10f, 7f); lineTo(10f, 13f)
    }
    val ZoomOut = line {
        circle(10f, 10f, 6f)
        moveTo(14.5f, 14.5f); lineTo(20f, 20f)
        moveTo(7f, 10f); lineTo(13f, 10f)
    }
    val Tune = line {
        moveTo(4f, 7f); lineTo(6f, 7f); circle(8f, 7f, 2f); moveTo(10f, 7f); lineTo(20f, 7f)
        moveTo(4f, 12f); lineTo(12f, 12f); circle(14f, 12f, 2f); moveTo(16f, 12f); lineTo(20f, 12f)
        moveTo(4f, 17f); lineTo(5f, 17f); circle(7f, 17f, 2f); moveTo(9f, 17f); lineTo(20f, 17f)
    }
    val Add = line {
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(5f, 12f); lineTo(19f, 12f)
    }
    val Close = line {
        moveTo(6f, 6f); lineTo(18f, 18f)
        moveTo(18f, 6f); lineTo(6f, 18f)
    }
}

@Composable
fun IconBtn(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(icon, label) }
}

@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.clip(shape).border(1.dp, colors.outline.copy(alpha = 0.6f), shape)) {
        options.forEach { option ->
            val on = option == selected
            Box(
                Modifier
                    .background(if (on) colors.secondaryContainer else Color.Transparent)
                    .selectable(on, onClick = { onPick(option) }, role = Role.RadioButton)
                    .defaultMinSize(minHeight = 36.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(label(option), color = if (on) colors.onSecondaryContainer else colors.onSurface)
            }
        }
    }
}

@Composable
fun PlayButton(playing: Boolean, onClick: () -> Unit) {
    FilledIconButton(onClick) {
        Icon(if (playing) AppIcons.Pause else AppIcons.Play, if (playing) "Pause" else "Play")
    }
}