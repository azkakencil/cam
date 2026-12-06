package com.example.lut

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class LutSource {
  BUILTIN,
  IMPORTED,
}

enum class LutFilterCategory(val label: String) {
  ALL("Semua"),
  FAVORITE("Favorit"),
  BUILTIN("Bawaan"),
  IMPORTED("Impor"),
}

@Serializable
data class LutItem(
  val id: String,
  val name: String,
  val description: String = "",
  val source: LutSource,
  val gridSize: Int,
  val fileName: String,
  val sizeBytes: Long,
  val createdAt: Long,
  val isFavorite: Boolean = false,
  val thumbnailPath: String? = null,
  val contentHash: String = "",
  val sortOrder: Int = 0,
) {
  val isIdentity: Boolean
    get() = id == LutConstants.IDENTITY_LUT_ID
}

/**
 * Canonical 3D RGB LUT packed in standard .cube order:
 * index = ((b * gridSize + g) * gridSize + r) * 3
 * All values normalized to [0f, 1f] in sRGB/Rec.709 color space.
 */
data class LutData(
  val id: String,
  val gridSize: Int,
  val rgbData: FloatArray,
) {
  init {
    require(gridSize in LutConstants.MIN_GRID_SIZE..LutConstants.MAX_GPU_GRID_SIZE) {
      "Grid LUT harus antara ${LutConstants.MIN_GRID_SIZE}..${LutConstants.MAX_GPU_GRID_SIZE}, didapat $gridSize"
    }
    require(rgbData.size == gridSize * gridSize * gridSize * 3) {
      "Jumlah data LUT tidak cocok: ${rgbData.size} != ${gridSize * gridSize * gridSize * 3}"
    }
  }

  /**
   * Packs the 3D LUT into RGBA8888 bytes ordered (r fastest, g, b) for OpenGL ES GL_TEXTURE_3D.
   */
  fun toRgba8888Buffer(): ByteBuffer {
    val totalTexels = gridSize * gridSize * gridSize
    val buf = ByteBuffer.allocateDirect(totalTexels * 4).order(ByteOrder.nativeOrder())
    var src = 0
    for (i in 0 until totalTexels) {
      val r = (rgbData[src++].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
      val g = (rgbData[src++].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
      val b = (rgbData[src++].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
      buf.put(r)
      buf.put(g)
      buf.put(b)
      buf.put(0xFF.toByte())
    }
    buf.flip()
    return buf
  }

  /**
   * Packs the 3D LUT into a 2D horizontal strip RGBA8888 buffer of size (gridSize * gridSize) x gridSize.
   * For slice b, row g, col r -> pixel (x = b * gridSize + r, y = g).
   */
  fun to2DStripRgbaBuffer(): ByteBuffer {
    val n = gridSize
    val width = n * n
    val height = n
    val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
    for (g in 0 until n) {
      for (b in 0 until n) {
        for (r in 0 until n) {
          val idx = ((b * n + g) * n + r) * 3
          val cr = (rgbData[idx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
          val cg = (rgbData[idx + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
          val cb = (rgbData[idx + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
          buf.put(cr)
          buf.put(cg)
          buf.put(cb)
          buf.put(0xFF.toByte())
        }
      }
    }
    buf.flip()
    return buf
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is LutData) return false
    return id == other.id && gridSize == other.gridSize && rgbData.contentEquals(other.rgbData)
  }

  override fun hashCode(): Int {
    var result = id.hashCode()
    result = 31 * result + gridSize
    result = 31 * result + rgbData.contentHashCode()
    return result
  }
}

object LutConstants {
  const val IDENTITY_LUT_ID = "none"
  const val DEFAULT_INTENSITY = 100
  val ALLOWED_INTENSITIES = listOf(25, 50, 75, 100)
  const val MIN_GRID_SIZE = 2
  const val MAX_PARSE_GRID_SIZE = 65
  const val MAX_GPU_GRID_SIZE = 64
  const val DEFAULT_BUILTIN_GRID_SIZE = 33
  const val MAX_IMPORT_BYTES = 25L * 1024L * 1024L
}

object LutMigration {
  /**
   * Maps retired FilterPreset enum names to the new built-in LUT IDs.
   */
  fun migrateFilterPresetName(oldPresetName: String?): String {
    return when (oldPresetName?.trim()?.uppercase()) {
      "VIVID" -> "builtin_cerah"
      "WARM_GLASS" -> "builtin_hangat"
      "MONO" -> "builtin_mono"
      "NOIR" -> "builtin_noir"
      "ORIGINAL", null, "" -> LutConstants.IDENTITY_LUT_ID
      else -> LutConstants.IDENTITY_LUT_ID
    }
  }
}
