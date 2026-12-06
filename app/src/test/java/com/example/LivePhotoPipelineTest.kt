package com.example

import com.example.media.CfrFrameResampler
import com.example.media.CfrFrameSampler
import com.example.media.MotionPhotoXmp
import com.example.media.TimedFrameRef
import com.example.media.TimestampedFrameMeta
import com.example.media.YuvTargetLayout
import com.example.media.YuvUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class LivePhotoPipelineTest {

  @Test
  fun copyRawYuvPlanes_planarWithRowPadding_outputsExactTightNv12AndI420() {
    val width = 4
    val height = 4
    val yRowStride = 8 // 4 pixels + 4 padding bytes per row
    val uvRowStride = 4 // 2 chroma pixels + 2 padding bytes per row

    val yBytes = ByteArray(height * yRowStride) { 0x7F }
    for (row in 0 until height) {
      for (col in 0 until width) {
        yBytes[row * yRowStride + col] = (row * 10 + col + 1).toByte()
      }
    }

    val chromaW = 2
    val chromaH = 2
    val uBytes = ByteArray(chromaH * uvRowStride) { 0x7E }
    val vBytes = ByteArray(chromaH * uvRowStride) { 0x7D }
    for (row in 0 until chromaH) {
      for (col in 0 until chromaW) {
        uBytes[row * uvRowStride + col] = (100 + row * 2 + col).toByte()
        vBytes[row * uvRowStride + col] = (200 + row * 2 + col).toByte()
      }
    }

    val nv12 = YuvUtils.copyRawYuvPlanesToTightBuffer(
      srcWidth = width,
      srcHeight = height,
      yBuffer = ByteBuffer.wrap(yBytes),
      yRowStride = yRowStride,
      yPixelStride = 1,
      uBuffer = ByteBuffer.wrap(uBytes),
      uRowStride = uvRowStride,
      uPixelStride = 1,
      vBuffer = ByteBuffer.wrap(vBytes),
      vRowStride = uvRowStride,
      vPixelStride = 1,
      layout = YuvTargetLayout.NV12,
    )
    assertNotNull(nv12)
    assertEquals(width * height * 3 / 2, nv12!!.size)

    // Verify Y plane stripped all rowStride padding bytes
    val expectedY = byteArrayOf(
      1, 2, 3, 4,
      11, 12, 13, 14,
      21, 22, 23, 24,
      31, 32, 33, 34,
    )
    assertArrayEquals(expectedY, nv12.copyOfRange(0, 16))

    // Verify interleaved NV12 UV plane
    val expectedNv12Uv = byteArrayOf(
      100.toByte(), 200.toByte(), 101.toByte(), 201.toByte(),
      102.toByte(), 202.toByte(), 103.toByte(), 203.toByte(),
    )
    assertArrayEquals(expectedNv12Uv, nv12.copyOfRange(16, 24))

    // Verify convertNv12ToI420 matches planar copy
    val i420FromNv12 = YuvUtils.convertNv12ToI420(nv12, width, height)
    val i420Direct = YuvUtils.copyRawYuvPlanesToTightBuffer(
      srcWidth = width,
      srcHeight = height,
      yBuffer = ByteBuffer.wrap(yBytes),
      yRowStride = yRowStride,
      yPixelStride = 1,
      uBuffer = ByteBuffer.wrap(uBytes),
      uRowStride = uvRowStride,
      uPixelStride = 1,
      vBuffer = ByteBuffer.wrap(vBytes),
      vRowStride = uvRowStride,
      vPixelStride = 1,
      layout = YuvTargetLayout.I420,
    )!!
    assertArrayEquals(i420Direct, i420FromNv12)
    assertArrayEquals(byteArrayOf(100, 101, 102, 103), i420Direct.copyOfRange(16, 20))
    assertArrayEquals(
      byteArrayOf(200.toByte(), 201.toByte(), 202.toByte(), 203.toByte()),
      i420Direct.copyOfRange(20, 24),
    )
  }

  @Test
  fun copyRawYuvPlanes_semiPlanarPixelStride2AndPadding_preservesChromaAndMirror() {
    val width = 4
    val height = 4
    val yRowStride = 6
    val uvRowStride = 8 // semi-planar row (2 pixels * pixelStride 2 = 4 bytes + 4 padding)
    val uvPixelStride = 2

    val yBytes = ByteArray(height * yRowStride) { 0x55 }
    for (row in 0 until height) {
      for (col in 0 until width) {
        yBytes[row * yRowStride + col] = (row * 10 + col + 1).toByte()
      }
    }

    // Semi-planar interleaved UV buffer (NV12 sensor style) where U and V point into offset buffers
    val uvCombined = ByteArray(2 * uvRowStride) { 0x77 }
    // row 0 chroma
    uvCombined[0] = 10; uvCombined[1] = 50
    uvCombined[2] = 11; uvCombined[3] = 51
    // row 1 chroma
    uvCombined[uvRowStride + 0] = 12; uvCombined[uvRowStride + 1] = 52
    uvCombined[uvRowStride + 2] = 13; uvCombined[uvRowStride + 3] = 53

    val uSlice = ByteBuffer.wrap(uvCombined, 0, uvCombined.size).slice()
    val vSlice = ByteBuffer.wrap(uvCombined, 1, uvCombined.size - 1).slice()

    val nv12Mirrored = YuvUtils.copyRawYuvPlanesToTightBuffer(
      srcWidth = width,
      srcHeight = height,
      yBuffer = ByteBuffer.wrap(yBytes),
      yRowStride = yRowStride,
      yPixelStride = 1,
      uBuffer = uSlice,
      uRowStride = uvRowStride,
      uPixelStride = uvPixelStride,
      vBuffer = vSlice,
      vRowStride = uvRowStride,
      vPixelStride = uvPixelStride,
      layout = YuvTargetLayout.NV12,
      flipX = true,
      flipY = false,
    )!!

    // Row 0 of Y should be horizontally mirrored: 4, 3, 2, 1
    assertArrayEquals(byteArrayOf(4, 3, 2, 1), nv12Mirrored.copyOfRange(0, 4))
    // Row 0 UV should be horizontally mirrored: (11, 51), (10, 50)
    assertArrayEquals(byteArrayOf(11, 51, 10, 50), nv12Mirrored.copyOfRange(16, 20))
  }

  @Test
  fun trimRingBufferByTimestamp_keepsExactRetentionWindowAndEvictsExpiredFrames() {
    val ring = ArrayDeque<Pair<TimestampedFrameMeta, ByteArray>>()
    val evicted = mutableListOf<Long>()
    val retentionNs = 1_500_000_000L // 1.5s
    val frameStepNs = 33_333_333L // ~30fps

    // Push 65 frames (~2.16 seconds total)
    for (i in 0 until 65) {
      val ts = 10_000_000_000L + i * frameStepNs
      val meta = TimestampedFrameMeta(ts, 1280, 720, 90, false)
      ring.addLast(meta to ByteArray(4))
      YuvUtils.trimRingBufferByTimestamp(
        buffer = ring,
        latestTimestampNs = ts,
        retentionNs = retentionNs,
        maxFrames = 60,
        timestampSelector = { it.first.timestampNs },
        onEvict = { evicted.add(it.first.timestampNs) },
      )
    }

    assertTrue(evicted.isNotEmpty())
    val newestTs = ring.last().first.timestampNs
    val oldestTs = ring.first().first.timestampNs
    assertTrue(newestTs - oldestTs <= retentionNs)
    assertTrue(ring.size in 40..48)
  }

  @Test
  fun motionPhotoXmp_injectAndParseRoundtrip_andComputeMp4Offset() {
    // Construct a minimal valid JPEG byte stream: SOI + APP0 + EXIF APP1 + old XMP APP1 + SOS + scan + EOI
    val fakeJpeg = buildSyntheticJpeg(scanPayloadSize = 4096)
    val fakeMp4 = buildMockMp4(sizeBytes = 2048)

    val xmp = MotionPhotoXmp.buildMotionPhotoXmp(
      mp4Length = fakeMp4.size.toLong(),
      presentationTimestampUs = 1_485_000L,
    )
    val injectedJpeg = MotionPhotoXmp.injectXmpIntoJpeg(fakeJpeg, xmp)

    // Verify JPEG starts with SOI and ends cleanly with EOI (0xFF 0xD9)
    assertEquals(0xFF, injectedJpeg[0].toInt() and 0xFF)
    assertEquals(0xD8, injectedJpeg[1].toInt() and 0xFF)
    assertEquals(0xFF, injectedJpeg[injectedJpeg.size - 2].toInt() and 0xFF)
    assertEquals(0xD9, injectedJpeg[injectedJpeg.size - 1].toInt() and 0xFF)

    // Concatenate [JPEG with APP1 XMP] + [Mock MP4]
    val motionPhotoFileBytes = ByteArray(injectedJpeg.size + fakeMp4.size)
    System.arraycopy(injectedJpeg, 0, motionPhotoFileBytes, 0, injectedJpeg.size)
    System.arraycopy(fakeMp4, 0, motionPhotoFileBytes, injectedJpeg.size, fakeMp4.size)

    // Streaming parser reads only JPEG headers before SOS and parses XMP accurately
    val parsed = MotionPhotoXmp.parseXmpFromJpegStream(ByteArrayInputStream(motionPhotoFileBytes))
    assertNotNull(parsed)
    assertTrue(parsed!!.isMotionPhoto)
    assertEquals(fakeMp4.size.toLong(), parsed.motionPhotoLength)
    assertEquals(fakeMp4.size.toLong(), parsed.microVideoOffset)
    assertEquals(1_485_000L, parsed.presentationTimestampUs)

    // Verify exact MP4 start offset via Item:Length
    val offsetByXmp = MotionPhotoXmp.computeMp4Offset(
      fileLength = motionPhotoFileBytes.size.toLong(),
      metadata = parsed,
      fallbackStreamProvider = null,
    )
    assertEquals(injectedJpeg.size.toLong(), offsetByXmp)

    // Verify extracted bytes match fakeMp4 byte-for-byte
    val extracted = motionPhotoFileBytes.copyOfRange(offsetByXmp!!.toInt(), motionPhotoFileBytes.size)
    assertArrayEquals(fakeMp4, extracted)
  }

  @Test
  fun computeMp4Offset_streamingFtypFallbackAcross64KbBoundary_findsExactOffset() {
    // Force JPEG > 70 KB so streaming 64 KB sliding window crosses buffer boundary
    val largeJpeg = buildSyntheticJpeg(scanPayloadSize = 70_000)
    val mockMp4 = buildMockMp4(sizeBytes = 1024)
    val combined = ByteArray(largeJpeg.size + mockMp4.size)
    System.arraycopy(largeJpeg, 0, combined, 0, largeJpeg.size)
    System.arraycopy(mockMp4, 0, combined, largeJpeg.size, mockMp4.size)

    val offsetFallback = MotionPhotoXmp.computeMp4Offset(
      fileLength = combined.size.toLong(),
      metadata = null,
      fallbackStreamProvider = { ByteArrayInputStream(combined) },
    )
    assertEquals(largeJpeg.size.toLong(), offsetFallback)

    // Non-MP4 stream returns null cleanly
    assertNull(
      MotionPhotoXmp.findMp4FtypOffsetStreaming(ByteArrayInputStream(largeJpeg)),
    )
  }

  @Test
  fun computeTargetDimensions_preservesAspectRatioAndEvenDimensions() {
    val cases = listOf(
      Triple(4000, 3000, 1280), // 4:3 -> 1280x960
      Triple(3840, 2160, 1280), // 16:9 -> 1280x720
      Triple(3000, 3000, 1280), // 1:1 -> 1280x1280
      Triple(1440, 1080, 1440), // 4:3 -> 1440x1080
      Triple(1920, 1080, 1920), // 16:9 -> 1920x1080
      Triple(1080, 1920, 1280), // 9:16 -> 720x1280
    )
    for ((srcW, srcH, maxEdge) in cases) {
      val (dstW, dstH) = YuvUtils.computeTargetDimensions(srcW, srcH, maxEdge)
      assertEquals("Even width for ${srcW}x$srcH", 0, dstW % 2)
      assertEquals("Even height for ${srcW}x$srcH", 0, dstH % 2)
      assertTrue(maxOf(dstW, dstH) <= maxEdge)
      val srcRatio = srcW.toDouble() / srcH.toDouble()
      val dstRatio = dstW.toDouble() / dstH.toDouble()
      assertTrue(
        "Aspect ratio mismatch for ${srcW}x$srcH -> ${dstW}x$dstH",
        kotlin.math.abs(srcRatio - dstRatio) < 0.005,
      )
    }
  }

  @Test
  fun livePhotoClipBitrate_scalesUpForFhdAnd4x3HighRes() {
    assertEquals(18_000_000, com.example.media.LivePhotoEngine.recommendClipBitrateBps(1920, 1080))
    assertEquals(16_000_000, com.example.media.LivePhotoEngine.recommendClipBitrateBps(1440, 1080))
    assertEquals(11_000_000, com.example.media.LivePhotoEngine.recommendClipBitrateBps(1280, 720))
    assertEquals(7_500_000, com.example.media.LivePhotoEngine.recommendClipBitrateBps(960, 720))
  }

  @Test
  fun cropRectYuvCopy_alignsEvenBoundsAndExtractsExactCenterSquare() {
    val srcW = 8
    val srcH = 6
    val yRowStride = 10 // padded
    val yBytes = ByteArray(srcH * yRowStride)
    for (r in 0 until srcH) {
      for (c in 0 until srcW) {
        yBytes[r * yRowStride + c] = (r * 10 + c).toByte()
      }
    }
    val uvRowStride = 10
    val uvBytes = ByteArray((srcH / 2) * uvRowStride) { 0x80.toByte() }
    val uSlice = ByteBuffer.wrap(uvBytes, 0, uvBytes.size).slice()
    val vSlice = ByteBuffer.wrap(uvBytes, 1, uvBytes.size - 1).slice()

    // Odd crop bounds (1,1,6,6) -> even-aligned (0,0,6,6) or (2,0,6,4)
    val alignedOdd = YuvUtils.computeAlignedCropRect(srcW, srcH, 1, 1, 7, 5)
    assertEquals(0, alignedOdd[0] % 2)
    assertEquals(0, alignedOdd[1] % 2)
    assertEquals(0, alignedOdd[2] % 2)
    assertEquals(0, alignedOdd[3] % 2)

    // Exact 4x4 center crop from 8x6: left=2, top=0, w=4, h=4
    val nv12Cropped = YuvUtils.copyRawYuvPlanesToTightBuffer(
      srcWidth = srcW,
      srcHeight = srcH,
      dstWidth = 4,
      dstHeight = 4,
      yBuffer = ByteBuffer.wrap(yBytes),
      yRowStride = yRowStride,
      yPixelStride = 1,
      uBuffer = uSlice,
      uRowStride = uvRowStride,
      uPixelStride = 2,
      vBuffer = vSlice,
      vRowStride = uvRowStride,
      vPixelStride = 2,
      srcCropLeft = 2,
      srcCropTop = 0,
      srcCropWidth = 4,
      srcCropHeight = 4,
    )!!

    assertEquals(4 * 4 * 3 / 2, nv12Cropped.size)
    // Row 0 cols 2..5 => 2, 3, 4, 5; Row 1 cols 2..5 => 12, 13, 14, 15
    assertArrayEquals(byteArrayOf(2, 3, 4, 5), nv12Cropped.copyOfRange(0, 4))
    assertArrayEquals(byteArrayOf(12, 13, 14, 15), nv12Cropped.copyOfRange(4, 8))
  }

  @Test
  fun cfrFrameSampler_downsamplesSixtyFpsAndAcceptsJitteryThirtyFpsWithoutDrift() {
    // 60fps feed (~16.67ms) should downsample cleanly to ~30fps without starving or clustering
    val sampler60 = CfrFrameSampler()
    var accepted60 = 0
    for (i in 0 until 60) {
      val ts = 1_000_000_000L + i * 16_666_667L
      if (sampler60.shouldAccept(ts)) accepted60++
    }
    assertTrue("Expected ~30 accepted frames from 60fps 1s stream, got $accepted60", accepted60 in 28..32)

    // Jittery 30fps feed (+/- 3.5ms jitter around 33.33ms nominal) must not drop legitimate frames
    val samplerJitter = CfrFrameSampler()
    val jittersNs = longArrayOf(0L, -3_500_000L, 3_500_000L, -2_000_000L, 2_800_000L, -3_000_000L)
    var acceptedJitter = 0
    for (i in 0 until 30) {
      val nominalTs = 5_000_000_000L + i * 33_333_333L
      val ts = nominalTs + jittersNs[i % jittersNs.size]
      if (samplerJitter.shouldAccept(ts)) acceptedJitter++
    }
    assertEquals(30, acceptedJitter)
  }

  @Test
  fun cfrFrameSampler_reanchorsGracefullyAfterLongStreamGap() {
    val sampler = CfrFrameSampler()
    assertTrue(sampler.shouldAccept(1_000_000_000L))
    assertFalse(sampler.shouldAccept(1_010_000_000L)) // too early for 33.3ms slot
    // Gap > 2 intervals resets nextTargetNs anchor smoothly
    assertTrue(sampler.shouldAccept(1_250_000_000L))
    assertFalse(sampler.shouldAccept(1_265_000_000L))
    assertTrue(sampler.shouldAccept(1_283_400_000L))
  }

  @Test
  fun cfrFrameResampler_enforcesMonotonicSlotsMaxDuplicateHoldsAndAccurateShutterPts() {
    // 10 frames spanning ~400ms with a single missing frame around index 3 (gap = 66.7ms)
    // and a large gap between index 6 and 7 (~220ms)
    val frames = listOf(
      TimedFrameRef(0, 1_000_000_000L),
      TimedFrameRef(1, 1_033_333_000L),
      TimedFrameRef(2, 1_066_666_000L),
      // missing 1.100s frame -> bridged with <= 2 holds
      TimedFrameRef(3, 1_133_333_000L),
      TimedFrameRef(4, 1_166_666_000L),
      TimedFrameRef(5, 1_200_000_000L),
      TimedFrameRef(6, 1_233_333_000L),
      // huge gap > 200ms -> resampler must jump without endless frozen holds
      TimedFrameRef(7, 1_450_000_000L),
      TimedFrameRef(8, 1_483_333_000L),
    )
    val realShutterNs = 1_168_000_000L // ~1.3ms after frame 4

    val result = CfrFrameResampler.resampleToCfr(
      frames = frames,
      shutterTimestampNs = realShutterNs,
    )
    assertTrue(result.slots.size >= 8)

    // Strictly monotonic 33,333 us PTS spacing
    for (i in 1 until result.slots.size) {
      assertEquals(
        CfrFrameResampler.DEFAULT_FRAME_DURATION_US,
        result.slots[i].ptsUs - result.slots[i - 1].ptsUs,
      )
    }

    // Never emit more than 2 consecutive duplicate holds
    var consecutiveDups = 0
    for (slot in result.slots) {
      if (slot.isDuplicate) {
        consecutiveDups++
        assertTrue("Duplicate streak exceeded max 2: $consecutiveDups", consecutiveDups <= 2)
      } else {
        consecutiveDups = 0
      }
    }

    // Shutter PTS must align closely to frame 4's slot (within +/- 1 frame interval)
    val frame4SlotPts = result.slots.first { it.sourceIndex == 4 }.ptsUs
    assertTrue(
      "Shutter PTS ${result.presentationTimestampUs} diverged from frame4 slot $frame4SlotPts",
      kotlin.math.abs(result.presentationTimestampUs - frame4SlotPts) <= CfrFrameResampler.DEFAULT_FRAME_DURATION_US,
    )
  }

  private fun buildSyntheticJpeg(scanPayloadSize: Int): ByteArray {
    val out = ByteArrayOutputStream()
    // SOI
    out.write(0xFF); out.write(0xD8)
    // APP0 JFIF (len = 16)
    out.write(0xFF); out.write(0xE0); out.write(0x00); out.write(16)
    out.write("JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.US_ASCII))
    // EXIF APP1
    val exif = "Exif\u0000\u0000MM\u0000*".toByteArray(Charsets.US_ASCII)
    val exifLen = exif.size + 2
    out.write(0xFF); out.write(0xE1); out.write((exifLen ushr 8) and 0xFF); out.write(exifLen and 0xFF)
    out.write(exif)
    // Legacy duplicate XMP APP1 that injectXmpIntoJpeg must strip
    val oldXmp = "http://ns.adobe.com/xap/1.0/\u0000<old/>".toByteArray(Charsets.US_ASCII)
    val oldLen = oldXmp.size + 2
    out.write(0xFF); out.write(0xE1); out.write((oldLen ushr 8) and 0xFF); out.write(oldLen and 0xFF)
    out.write(oldXmp)
    // SOS (Start of Scan)
    out.write(0xFF); out.write(0xDA); out.write(0x00); out.write(0x04); out.write(0x01); out.write(0x00)
    // Scan payload avoiding false 0xFF markers
    val scan = ByteArray(scanPayloadSize) { 0x42 }
    out.write(scan)
    // EOI
    out.write(0xFF); out.write(0xD9)
    return out.toByteArray()
  }

  private fun buildMockMp4(sizeBytes: Int): ByteArray {
    val buf = ByteArray(sizeBytes) { 0x11 }
    // Box size = 24 bytes ("ftypisom...")
    buf[0] = 0x00; buf[1] = 0x00; buf[2] = 0x00; buf[3] = 24
    buf[4] = 'f'.code.toByte()
    buf[5] = 't'.code.toByte()
    buf[6] = 'y'.code.toByte()
    buf[7] = 'p'.code.toByte()
    buf[8] = 'i'.code.toByte()
    buf[9] = 's'.code.toByte()
    buf[10] = 'o'.code.toByte()
    buf[11] = 'm'.code.toByte()
    return buf
  }
}
