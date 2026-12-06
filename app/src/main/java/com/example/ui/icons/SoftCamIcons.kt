package com.example.ui.icons

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.settings.FlashModeOption
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom SF-Symbols-inspired thin-outline rounded icons drawn cleanly on Compose Canvas.
 */
@Composable
fun SfFlashIcon(
  mode: FlashModeOption,
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val bolt = Path().apply {
      moveTo(w * 0.56f, h * 0.12f)
      lineTo(w * 0.26f, h * 0.54f)
      lineTo(w * 0.49f, h * 0.54f)
      lineTo(w * 0.42f, h * 0.88f)
      lineTo(w * 0.74f, h * 0.45f)
      lineTo(w * 0.51f, h * 0.45f)
      close()
    }
    drawPath(
      path = bolt,
      color = tint,
      style = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    if (mode == FlashModeOption.OFF) {
      drawLine(
        color = tint,
        start = Offset(w * 0.16f, h * 0.18f),
        end = Offset(w * 0.84f, h * 0.82f),
        strokeWidth = w * 0.085f,
        cap = StrokeCap.Round,
      )
    } else if (mode == FlashModeOption.AUTO) {
      drawCircle(
        color = tint,
        radius = w * 0.1f,
        center = Offset(w * 0.80f, h * 0.78f),
        style = Stroke(width = w * 0.07f),
      )
    }
  }
}

@Composable
fun SfLivePhotoIcon(
  active: Boolean,
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val c = Offset(this.size.width / 2f, this.size.height / 2f)
    val rOuter = this.size.minDimension * 0.42f
    val rMid = this.size.minDimension * 0.26f
    val rInner = this.size.minDimension * 0.09f
    val stroke = this.size.minDimension * 0.08f

    if (active) {
      drawCircle(color = tint, radius = rOuter, center = c, style = Stroke(width = stroke))
    } else {
      // Dashed outer ring when off
      for (i in 0 until 8) {
        drawArc(
          color = tint,
          startAngle = i * 45f + 6f,
          sweepAngle = 28f,
          useCenter = false,
          topLeft = Offset(c.x - rOuter, c.y - rOuter),
          size = Size(rOuter * 2f, rOuter * 2f),
          style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
      }
      drawLine(
        color = tint,
        start = Offset(this.size.width * 0.18f, this.size.height * 0.18f),
        end = Offset(this.size.width * 0.82f, this.size.height * 0.82f),
        strokeWidth = stroke,
        cap = StrokeCap.Round,
      )
    }
    drawCircle(color = tint, radius = rMid, center = c, style = Stroke(width = stroke))
    drawCircle(color = tint, radius = rInner, center = c)
  }
}

@Composable
fun SfFlipCameraIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 22.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.082f
    val arcRect = Size(w * 0.62f, h * 0.62f)
    val topLeft = Offset(w * 0.19f, h * 0.19f)

    drawArc(
      color = tint,
      startAngle = 200f,
      sweepAngle = 140f,
      useCenter = false,
      topLeft = topLeft,
      size = arcRect,
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    drawArc(
      color = tint,
      startAngle = 20f,
      sweepAngle = 140f,
      useCenter = false,
      topLeft = topLeft,
      size = arcRect,
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    // Arrowheads
    drawLine(
      color = tint,
      start = Offset(w * 0.78f, h * 0.28f),
      end = Offset(w * 0.78f, h * 0.44f),
      strokeWidth = stroke,
      cap = StrokeCap.Round,
    )
    drawLine(
      color = tint,
      start = Offset(w * 0.78f, h * 0.44f),
      end = Offset(w * 0.62f, h * 0.42f),
      strokeWidth = stroke,
      cap = StrokeCap.Round,
    )
    drawLine(
      color = tint,
      start = Offset(w * 0.22f, h * 0.72f),
      end = Offset(w * 0.22f, h * 0.56f),
      strokeWidth = stroke,
      cap = StrokeCap.Round,
    )
    drawLine(
      color = tint,
      start = Offset(w * 0.22f, h * 0.56f),
      end = Offset(w * 0.38f, h * 0.58f),
      strokeWidth = stroke,
      cap = StrokeCap.Round,
    )
  }
}

@Composable
fun SfMacroFlowerIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val c = Offset(this.size.width / 2f, this.size.height / 2f)
    val petalDist = this.size.minDimension * 0.23f
    val petalRadius = this.size.minDimension * 0.12f
    val stroke = this.size.minDimension * 0.08f
    for (i in 0 until 6) {
      val rad = Math.toRadians((i * 60).toDouble())
      val px = c.x + (cos(rad) * petalDist).toFloat()
      val py = c.y + (sin(rad) * petalDist).toFloat()
      drawCircle(
        color = tint,
        radius = petalRadius,
        center = Offset(px, py),
        style = Stroke(width = stroke),
      )
    }
    drawCircle(color = tint, radius = this.size.minDimension * 0.1f, center = c)
  }
}

@Composable
fun SfExposureSunIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val c = Offset(this.size.width / 2f, this.size.height / 2f)
    val r = this.size.minDimension * 0.2f
    val rayStart = this.size.minDimension * 0.31f
    val rayEnd = this.size.minDimension * 0.43f
    val stroke = this.size.minDimension * 0.085f
    drawCircle(color = tint, radius = r, center = c, style = Stroke(width = stroke))
    for (i in 0 until 8) {
      val rad = Math.toRadians((i * 45).toDouble())
      drawLine(
        color = tint,
        start = Offset(c.x + (cos(rad) * rayStart).toFloat(), c.y + (sin(rad) * rayStart).toFloat()),
        end = Offset(c.x + (cos(rad) * rayEnd).toFloat(), c.y + (sin(rad) * rayEnd).toFloat()),
        strokeWidth = stroke,
        cap = StrokeCap.Round,
      )
    }
  }
}

@Composable
fun SfGridIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.08f
    drawRoundRect(
      color = tint,
      topLeft = Offset(w * 0.14f, h * 0.14f),
      size = Size(w * 0.72f, h * 0.72f),
      cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
      style = Stroke(width = stroke),
    )
    drawLine(tint, Offset(w * 0.38f, h * 0.14f), Offset(w * 0.38f, h * 0.86f), stroke)
    drawLine(tint, Offset(w * 0.62f, h * 0.14f), Offset(w * 0.62f, h * 0.86f), stroke)
    drawLine(tint, Offset(w * 0.14f, h * 0.38f), Offset(w * 0.86f, h * 0.38f), stroke)
    drawLine(tint, Offset(w * 0.14f, h * 0.62f), Offset(w * 0.86f, h * 0.62f), stroke)
  }
}

@Composable
fun SfChevronBackIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val path = Path().apply {
      moveTo(w * 0.64f, h * 0.18f)
      lineTo(w * 0.30f, h * 0.50f)
      lineTo(w * 0.64f, h * 0.82f)
    }
    drawPath(
      path = path,
      color = tint,
      style = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
  }
}

@Composable
fun SfShareIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 21.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.082f
    // Upward arrow shaft + head
    drawLine(tint, Offset(w * 0.50f, h * 0.14f), Offset(w * 0.50f, h * 0.60f), stroke, StrokeCap.Round)
    val head = Path().apply {
      moveTo(w * 0.34f, h * 0.29f)
      lineTo(w * 0.50f, h * 0.13f)
      lineTo(w * 0.66f, h * 0.29f)
    }
    drawPath(head, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    // Tray with open top
    val box = Path().apply {
      moveTo(w * 0.34f, h * 0.38f)
      lineTo(w * 0.22f, h * 0.38f)
      lineTo(w * 0.22f, h * 0.86f)
      lineTo(w * 0.78f, h * 0.86f)
      lineTo(w * 0.78f, h * 0.38f)
      lineTo(w * 0.66f, h * 0.38f)
    }
    drawPath(box, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

@Composable
fun SfHeartIcon(
  filled: Boolean,
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 21.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val heart = Path().apply {
      moveTo(w * 0.50f, h * 0.84f)
      cubicTo(w * 0.14f, h * 0.60f, w * 0.10f, h * 0.34f, w * 0.26f, h * 0.22f)
      cubicTo(w * 0.38f, h * 0.14f, w * 0.48f, h * 0.22f, w * 0.50f, h * 0.30f)
      cubicTo(w * 0.52f, h * 0.22f, w * 0.62f, h * 0.14f, w * 0.74f, h * 0.22f)
      cubicTo(w * 0.90f, h * 0.34f, w * 0.86f, h * 0.60f, w * 0.50f, h * 0.84f)
      close()
    }
    if (filled) {
      drawPath(heart, color = tint)
    } else {
      drawPath(
        path = heart,
        color = tint,
        style = Stroke(width = w * 0.082f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
    }
  }
}

@Composable
fun SfInfoCircleIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 21.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.08f
    val c = Offset(w / 2f, h / 2f)
    drawCircle(tint, radius = w * 0.40f, center = c, style = Stroke(width = stroke))
    drawCircle(tint, radius = w * 0.055f, center = Offset(w * 0.50f, h * 0.32f))
    drawLine(tint, Offset(w * 0.50f, h * 0.44f), Offset(w * 0.50f, h * 0.70f), stroke, StrokeCap.Round)
  }
}

@Composable
fun SfTrashIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 21.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.08f
    // Lid
    drawLine(tint, Offset(w * 0.18f, h * 0.26f), Offset(w * 0.82f, h * 0.26f), stroke, StrokeCap.Round)
    drawArc(
      color = tint,
      startAngle = 180f,
      sweepAngle = 180f,
      useCenter = false,
      topLeft = Offset(w * 0.38f, h * 0.13f),
      size = Size(w * 0.24f, h * 0.18f),
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    // Body
    val body = Path().apply {
      moveTo(w * 0.26f, h * 0.27f)
      lineTo(w * 0.31f, h * 0.84f)
      lineTo(w * 0.69f, h * 0.84f)
      lineTo(w * 0.74f, h * 0.27f)
    }
    drawPath(body, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawLine(tint, Offset(w * 0.42f, h * 0.42f), Offset(w * 0.43f, h * 0.71f), stroke * 0.85f, StrokeCap.Round)
    drawLine(tint, Offset(w * 0.58f, h * 0.42f), Offset(w * 0.57f, h * 0.71f), stroke * 0.85f, StrokeCap.Round)
  }
}

@Composable
fun SfEllipsisIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val r = w * 0.075f
    drawCircle(tint, radius = r, center = Offset(w * 0.24f, h * 0.50f))
    drawCircle(tint, radius = r, center = Offset(w * 0.50f, h * 0.50f))
    drawCircle(tint, radius = r, center = Offset(w * 0.76f, h * 0.50f))
  }
}

@Composable
fun SfSpeakerIcon(
  muted: Boolean,
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.085f
    val cone = Path().apply {
      moveTo(w * 0.16f, h * 0.40f)
      lineTo(w * 0.32f, h * 0.40f)
      lineTo(w * 0.52f, h * 0.22f)
      lineTo(w * 0.52f, h * 0.78f)
      lineTo(w * 0.32f, h * 0.60f)
      lineTo(w * 0.16f, h * 0.60f)
      close()
    }
    drawPath(cone, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (muted) {
      drawLine(tint, Offset(w * 0.65f, h * 0.38f), Offset(w * 0.86f, h * 0.62f), stroke, StrokeCap.Round)
      drawLine(tint, Offset(w * 0.86f, h * 0.38f), Offset(w * 0.65f, h * 0.62f), stroke, StrokeCap.Round)
    } else {
      drawArc(
        color = tint,
        startAngle = -55f,
        sweepAngle = 110f,
        useCenter = false,
        topLeft = Offset(w * 0.52f, h * 0.32f),
        size = Size(w * 0.22f, h * 0.36f),
        style = Stroke(width = stroke, cap = StrokeCap.Round),
      )
      drawArc(
        color = tint,
        startAngle = -55f,
        sweepAngle = 110f,
        useCenter = false,
        topLeft = Offset(w * 0.56f, h * 0.20f),
        size = Size(w * 0.32f, h * 0.60f),
        style = Stroke(width = stroke, cap = StrokeCap.Round),
      )
    }
  }
}

@Composable
fun SfCheckmarkIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 16.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val path = Path().apply {
      moveTo(w * 0.20f, h * 0.52f)
      lineTo(w * 0.42f, h * 0.74f)
      lineTo(w * 0.82f, h * 0.28f)
    }
    drawPath(path, tint, style = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

@Composable
fun SfLiveLoopIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.088f
    val infinity = Path().apply {
      moveTo(w * 0.50f, h * 0.50f)
      cubicTo(w * 0.64f, h * 0.25f, w * 0.88f, h * 0.30f, w * 0.86f, h * 0.50f)
      cubicTo(w * 0.84f, h * 0.70f, w * 0.64f, h * 0.75f, w * 0.50f, h * 0.50f)
      cubicTo(w * 0.36f, h * 0.25f, w * 0.16f, h * 0.30f, w * 0.14f, h * 0.50f)
      cubicTo(w * 0.12f, h * 0.70f, w * 0.36f, h * 0.75f, w * 0.50f, h * 0.50f)
    }
    drawPath(infinity, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

@Composable
fun SfLiveBounceIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.088f
    // Top right arrow
    drawArc(
      color = tint,
      startAngle = 195f,
      sweepAngle = 150f,
      useCenter = false,
      topLeft = Offset(w * 0.16f, h * 0.18f),
      size = Size(w * 0.68f, h * 0.44f),
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    val rHead = Path().apply {
      moveTo(w * 0.72f, h * 0.26f)
      lineTo(w * 0.85f, h * 0.36f)
      lineTo(w * 0.70f, h * 0.44f)
    }
    drawPath(rHead, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

    // Bottom left arrow
    drawArc(
      color = tint,
      startAngle = 15f,
      sweepAngle = 150f,
      useCenter = false,
      topLeft = Offset(w * 0.16f, h * 0.38f),
      size = Size(w * 0.68f, h * 0.44f),
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    val lHead = Path().apply {
      moveTo(w * 0.28f, h * 0.56f)
      lineTo(w * 0.15f, h * 0.64f)
      lineTo(w * 0.30f, h * 0.74f)
    }
    drawPath(lHead, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
  }
}

@Composable
fun SfLiveLongExposureIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 18.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val stroke = w * 0.085f
    drawCircle(tint, radius = w * 0.18f, center = Offset(w * 0.64f, h * 0.50f), style = Stroke(width = stroke))
    drawArc(
      color = tint,
      startAngle = 120f,
      sweepAngle = 120f,
      useCenter = false,
      topLeft = Offset(w * 0.26f, h * 0.24f),
      size = Size(w * 0.48f, h * 0.52f),
      style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
    drawLine(tint, Offset(w * 0.16f, h * 0.34f), Offset(w * 0.34f, h * 0.34f), stroke, StrokeCap.Round)
    drawLine(tint, Offset(w * 0.12f, h * 0.50f), Offset(w * 0.31f, h * 0.50f), stroke, StrokeCap.Round)
    drawLine(tint, Offset(w * 0.16f, h * 0.66f), Offset(w * 0.34f, h * 0.66f), stroke, StrokeCap.Round)
  }
}

@Composable
fun SfPlayIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 24.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val tri = Path().apply {
      moveTo(w * 0.30f, h * 0.20f)
      lineTo(w * 0.80f, h * 0.50f)
      lineTo(w * 0.30f, h * 0.80f)
      close()
    }
    drawPath(tri, tint)
  }
}

@Composable
fun SfPauseIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 24.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val barW = w * 0.16f
    drawRoundRect(
      color = tint,
      topLeft = Offset(w * 0.28f, h * 0.22f),
      size = Size(barW, h * 0.56f),
      cornerRadius = CornerRadius(barW / 2f, barW / 2f),
    )
    drawRoundRect(
      color = tint,
      topLeft = Offset(w * 0.56f, h * 0.22f),
      size = Size(barW, h * 0.56f),
      cornerRadius = CornerRadius(barW / 2f, barW / 2f),
    )
  }
}

@Composable
fun SfLibraryGridIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val cell = w * 0.31f
    val cr = CornerRadius(w * 0.08f, w * 0.08f)
    val stroke = Stroke(width = w * 0.08f)
    drawRoundRect(tint, Offset(w * 0.14f, h * 0.14f), Size(cell, cell), cr, style = stroke)
    drawRoundRect(tint, Offset(w * 0.55f, h * 0.14f), Size(cell, cell), cr, style = stroke)
    drawRoundRect(tint, Offset(w * 0.14f, h * 0.55f), Size(cell, cell), cr, style = stroke)
    drawRoundRect(tint, Offset(w * 0.55f, h * 0.55f), Size(cell, cell), cr, style = stroke)
  }
}

@Composable
fun SfGearIcon(
  tint: Color,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
) {
  Canvas(modifier = modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val cx = w / 2f
    val cy = h / 2f
    val minD = this.size.minDimension
    val outerR = minD * 0.43f
    val valleyR = minD * 0.31f
    val innerHoleR = minD * 0.145f
    val stroke = minD * 0.082f
    val teeth = 8
    val steps = teeth * 14
    val gearPath = Path()
    for (i in 0 until steps) {
      val theta = (2.0 * Math.PI * i) / steps
      val wave = (1.0 + cos(theta * teeth)) * 0.5
      // Bentuk puncak gigi datar-halus menyerupai ikon roda gigi iOS/SF Symbols
      val plateau = ((wave - 0.18) / 0.64).coerceIn(0.0, 1.0)
      val smooth = plateau * plateau * (3.0 - 2.0 * plateau)
      val r = valleyR + (outerR - valleyR) * smooth.toFloat()
      val x = cx + (cos(theta) * r).toFloat()
      val y = cy + (sin(theta) * r).toFloat()
      if (i == 0) gearPath.moveTo(x, y) else gearPath.lineTo(x, y)
    }
    gearPath.close()
    drawPath(
      path = gearPath,
      color = tint,
      style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawCircle(
      color = tint,
      radius = innerHoleR,
      center = Offset(cx, cy),
      style = Stroke(width = stroke),
    )
  }
}
