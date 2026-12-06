package com.example.lut

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Generates 12 copyright-free, brand-free procedural 33^3 built-in LUTs in sRGB/Rec.709 space,
 * including exact baked equivalents of the retired legacy FilterPreset ColorMatrices.
 */
object BuiltInLuts {

  private const val N = LutConstants.DEFAULT_BUILTIN_GRID_SIZE

  val catalog: List<LutItem> = listOf(
    LutItem(
      id = LutConstants.IDENTITY_LUT_ID,
      name = "Asli",
      description = "Warna sensor alami tanpa modifikasi LUT",
      source = LutSource.BUILTIN,
      gridSize = 0,
      fileName = "builtin_identity",
      sizeBytes = 0L,
      createdAt = 0L,
      sortOrder = 0,
    ),
    builtinMeta("builtin_natural", "Natural", "Kontras halus dan warna seimbang untuk foto harian", 1),
    builtinMeta("builtin_cerah", "Cerah", "Saturasi hidup dan kecerahan optimal (pengganti Vivid)", 2),
    builtinMeta("builtin_hangat", "Hangat", "Nuansa keemasan lembut ala kaca hangat (Warm Glass)", 3),
    builtinMeta("builtin_dingin", "Dingin", "Nada biru bersih sejuk untuk suasana urban & malam", 4),
    builtinMeta("builtin_mono", "Mono", "Hitam-putih netral bergradasi halus", 5),
    builtinMeta("builtin_noir", "Noir", "Monokrom dramatis dengan bayangan pekat kontras tinggi", 6),
    builtinMeta("builtin_teal_orange", "Sinematik Teal-Orange", "Bayangan teal dingin dengan highlight kulit hangat", 7),
    builtinMeta("builtin_pudar_film", "Pudar Film", "Hitam terangkat lembut ala film analog klasik", 8),
    builtinMeta("builtin_matahari_terbenam", "Matahari Terbenam", "Rona amber-rose senja hangat dan langit dramatis", 9),
    builtinMeta("builtin_potret_lembut", "Potret Lembut", "Warna kulit halus dengan roll-off highlight lembut", 10),
    builtinMeta("builtin_kontras_tinggi", "Kontras Tinggi", "Kurva S tegas dengan hitam dalam dan sorotan cerah", 11),
  )

  private fun builtinMeta(id: String, name: String, desc: String, order: Int): LutItem =
    LutItem(
      id = id,
      name = name,
      description = desc,
      source = LutSource.BUILTIN,
      gridSize = N,
      fileName = "$id.cube",
      sizeBytes = (N * N * N * 3 * 4).toLong(),
      createdAt = 0L,
      sortOrder = order,
    )

  fun buildLutData(id: String): LutData? {
    if (id == LutConstants.IDENTITY_LUT_ID) return null
    val data = when (id) {
      "builtin_natural" -> generateGrid { r, g, b -> gradeNatural(r, g, b) }
      "builtin_cerah" -> generateGrid { r, g, b -> gradeLegacyVivid(r, g, b) }
      "builtin_hangat" -> generateGrid { r, g, b -> gradeLegacyWarmGlass(r, g, b) }
      "builtin_dingin" -> generateGrid { r, g, b -> gradeCool(r, g, b) }
      "builtin_mono" -> generateGrid { r, g, b -> gradeLegacyMono(r, g, b) }
      "builtin_noir" -> generateGrid { r, g, b -> gradeLegacyNoir(r, g, b) }
      "builtin_teal_orange" -> generateGrid { r, g, b -> gradeTealOrange(r, g, b) }
      "builtin_pudar_film" -> generateGrid { r, g, b -> gradeFadedFilm(r, g, b) }
      "builtin_matahari_terbenam" -> generateGrid { r, g, b -> gradeSunset(r, g, b) }
      "builtin_potret_lembut" -> generateGrid { r, g, b -> gradeSoftPortrait(r, g, b) }
      "builtin_kontras_tinggi" -> generateGrid { r, g, b -> gradeHighContrast(r, g, b) }
      else -> return null
    }
    return LutData(id = id, gridSize = N, rgbData = data)
  }

  private inline fun generateGrid(transform: (Float, Float, Float) -> Triple<Float, Float, Float>): FloatArray {
    val out = FloatArray(N * N * N * 3)
    val inv = 1f / (N - 1)
    var idx = 0
    for (bi in 0 until N) {
      val b = bi * inv
      for (gi in 0 until N) {
        val g = gi * inv
        for (ri in 0 until N) {
          val r = ri * inv
          val (or, og, ob) = transform(r, g, b)
          out[idx++] = or.coerceIn(0f, 1f)
          out[idx++] = og.coerceIn(0f, 1f)
          out[idx++] = ob.coerceIn(0f, 1f)
        }
      }
    }
    return out
  }

  private fun luma(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

  private fun sCurve(x: Float, strength: Float): Float {
    val c = x.coerceIn(0f, 1f)
    val smooth = c * c * (3f - 2f * c)
    return (c + (smooth - c) * strength).coerceIn(0f, 1f)
  }

  private fun saturate(r: Float, g: Float, b: Float, sat: Float): Triple<Float, Float, Float> {
    val y = luma(r, g, b)
    return Triple(
      (y + (r - y) * sat).coerceIn(0f, 1f),
      (y + (g - y) * sat).coerceIn(0f, 1f),
      (y + (b - y) * sat).coerceIn(0f, 1f),
    )
  }

  private fun gradeNatural(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val cr = sCurve(r, 0.22f)
    val cg = sCurve(g, 0.22f)
    val cb = sCurve(b, 0.22f)
    return saturate(cr, cg, cb, 1.08f)
  }

  // Exact Android ColorMatrix.setSaturation(1.32f) baked to 3D LUT
  private fun gradeLegacyVivid(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val invSat = 1f - 1.32f
    val rLum = 0.213f * invSat
    val gLum = 0.715f * invSat
    val bLum = 0.072f * invSat
    val nr = (rLum + 1.32f) * r + gLum * g + bLum * b
    val ng = rLum * r + (gLum + 1.32f) * g + bLum * b
    val nb = rLum * r + gLum * g + (bLum + 1.32f) * b
    return Triple(sCurve(nr, 0.14f), sCurve(ng, 0.14f), sCurve(nb, 0.14f))
  }

  // Exact legacy WARM_GLASS ColorMatrix baked to 3D LUT
  private fun gradeLegacyWarmGlass(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val nr = r * 1.08f + (8f / 255f)
    val ng = g * 1.02f + (2f / 255f)
    val nb = b * 0.90f - (6f / 255f)
    return Triple(nr.coerceIn(0f, 1f), ng.coerceIn(0f, 1f), nb.coerceIn(0f, 1f))
  }

  private fun gradeCool(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val nr = (r * 0.93f).coerceIn(0f, 1f)
    val ng = (g * 0.99f + 0.01f).coerceIn(0f, 1f)
    val nb = (b * 1.09f + 0.03f).coerceIn(0f, 1f)
    return Triple(sCurve(nr, 0.2f), sCurve(ng, 0.2f), sCurve(nb, 0.18f))
  }

  // Exact Android ColorMatrix.setSaturation(0f)
  private fun gradeLegacyMono(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val y = (0.213f * r + 0.715f * g + 0.072f * b).coerceIn(0f, 1f)
    return Triple(y, y, y)
  }

  // Exact legacy NOIR ColorMatrix (saturation=0 + contrast 1.35 + offset -35/255)
  private fun gradeLegacyNoir(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val y = 0.213f * r + 0.715f * g + 0.072f * b
    val noir = (y * 1.35f - 35f / 255f).coerceIn(0f, 1f)
    return Triple(noir, noir, noir)
  }

  private fun gradeTealOrange(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val y = luma(r, g, b)
    val shadowW = (1f - y).pow(1.6f)
    val highW = y.pow(1.3f)
    // Push shadows toward teal (-R, +G*0.4, +B), highlights toward warm orange (+R, +G*0.3, -B)
    var nr = r + highW * 0.13f - shadowW * 0.09f
    var ng = g + highW * 0.03f + shadowW * 0.04f
    var nb = b + shadowW * 0.14f - highW * 0.11f
    nr = sCurve(nr, 0.34f)
    ng = sCurve(ng, 0.30f)
    nb = sCurve(nb, 0.30f)
    return saturate(nr, ng, nb, 1.15f)
  }

  private fun gradeFadedFilm(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val lift = 0.065f
    val nr = lift + r * 0.87f + (1f - r) * 0.02f
    val ng = lift + g * 0.86f + 0.01f
    val nb = lift * 1.15f + b * 0.82f
    val (sr, sg, sb) = saturate(nr, ng, nb, 0.86f)
    return Triple(
      min(0.95f, sr),
      min(0.94f, sg),
      min(0.92f, sb),
    )
  }

  private fun gradeSunset(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val y = luma(r, g, b)
    val midW = 1f - abs(y - 0.55f) * 1.4f
    val w = midW.coerceIn(0f, 1f)
    val nr = sCurve(r * 1.07f + 0.04f + w * 0.06f, 0.22f)
    val ng = sCurve(g * 0.98f + w * 0.02f, 0.20f)
    val nb = sCurve(b * 0.84f + (1f - y) * 0.04f, 0.18f)
    return saturate(nr, ng, nb, 1.18f)
  }

  private fun gradeSoftPortrait(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    // Gentle highlight roll-off & warm-clean skin tones
    val rollR = if (r > 0.72f) 0.72f + (r - 0.72f) * 0.75f else r
    val rollG = if (g > 0.72f) 0.72f + (g - 0.72f) * 0.75f else g
    val rollB = if (b > 0.72f) 0.72f + (b - 0.72f) * 0.78f else b
    val nr = max(0.015f, rollR * 1.03f + 0.01f)
    val ng = max(0.015f, rollG * 1.00f + 0.005f)
    val nb = max(0.015f, rollB * 0.96f)
    return saturate(nr, ng, nb, 0.94f)
  }

  private fun gradeHighContrast(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val nr = sCurve(r, 0.65f)
    val ng = sCurve(g, 0.65f)
    val nb = sCurve(b, 0.65f)
    return saturate(nr, ng, nb, 1.12f)
  }
}
