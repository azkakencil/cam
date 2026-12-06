package com.example.media

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.regex.Pattern

data class MotionPhotoXmpMetadata(
  val isMotionPhoto: Boolean,
  val motionPhotoLength: Long?,
  val microVideoOffset: Long?,
  val presentationTimestampUs: Long?,
  val rawXmp: String,
)

/**
 * Spec-compliant Google Motion Photo 1.0 + MicroVideo legacy XMP builder, JPEG APP1 segment injector,
 * streaming APP1 parser, and streaming MP4 extractor (zero ExifInterface XMP hacks, zero full-file loads).
 */
object MotionPhotoXmp {

  private const val XMP_HEADER_STRING = "http://ns.adobe.com/xap/1.0/\u0000"
  private val XMP_HEADER_BYTES = XMP_HEADER_STRING.toByteArray(Charsets.US_ASCII)
  private val EXIF_HEADER_BYTES = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)
  private const val MAX_APP1_SEGMENT_PAYLOAD = 65_533 // 65535 - 2 length bytes

  fun buildMotionPhotoXmp(
    mp4Length: Long,
    presentationTimestampUs: Long,
  ): String {
    val safeLen = mp4Length.coerceAtLeast(0L)
    val safePts = presentationTimestampUs.coerceAtLeast(0L)
    return """
      <?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
      <x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
        <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
          <rdf:Description rdf:about=""
            xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
            xmlns:Container="http://ns.google.com/photos/1.0/container/"
            xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
            GCamera:MotionPhoto="1"
            GCamera:MotionPhotoVersion="1"
            GCamera:MotionPhotoPresentationTimestampUs="$safePts"
            GCamera:MicroVideo="1"
            GCamera:MicroVideoVersion="1"
            GCamera:MicroVideoOffset="$safeLen"
            GCamera:MicroVideoPresentationTimestampUs="$safePts">
            <Container:Directory>
              <rdf:Seq>
                <rdf:li rdf:parseType="Resource">
                  <Container:Item
                    Item:Mime="image/jpeg"
                    Item:Semantic="Primary"
                    Item:Length="0"
                    Item:Padding="0"/>
                </rdf:li>
                <rdf:li rdf:parseType="Resource">
                  <Container:Item
                    Item:Mime="video/mp4"
                    Item:Semantic="MotionPhoto"
                    Item:Length="$safeLen"
                    Item:Padding="0"/>
                </rdf:li>
              </rdf:Seq>
            </Container:Directory>
          </rdf:Description>
        </rdf:RDF>
      </x:xmpmeta>
      <?xpacket end="w"?>
    """.trimIndent()
  }

  /**
   * Inserts an APP1 XMP segment immediately after SOI (0xFFD8) and any existing APP0 / EXIF APP1
   * segments, stripping old XMP APP1 blocks to prevent duplicates, keeping total segment size <= 64 KB.
   */
  fun injectXmpIntoJpeg(jpegBytes: ByteArray, xmpXml: String): ByteArray {
    require(jpegBytes.size >= 4 && (jpegBytes[0].toInt() and 0xFF) == 0xFF && (jpegBytes[1].toInt() and 0xFF) == 0xD8) {
      "Invalid JPEG stream: missing SOI marker"
    }

    val xmpBytes = xmpXml.toByteArray(Charsets.UTF_8)
    val payloadLen = XMP_HEADER_BYTES.size + xmpBytes.size
    require(payloadLen <= MAX_APP1_SEGMENT_PAYLOAD) {
      "XMP payload exceeds 64 KB APP1 limit ($payloadLen bytes)"
    }
    val segmentLengthField = payloadLen + 2

    val out = ByteArrayOutputStream(jpegBytes.size + segmentLengthField + 4)
    // Write SOI
    out.write(0xFF)
    out.write(0xD8)

    var pos = 2
    var xmpWritten = false

    fun writeXmpSegment() {
      if (xmpWritten) return
      out.write(0xFF)
      out.write(0xE1)
      out.write((segmentLengthField ushr 8) and 0xFF)
      out.write(segmentLengthField and 0xFF)
      out.write(XMP_HEADER_BYTES)
      out.write(xmpBytes)
      xmpWritten = true
    }

    while (pos < jpegBytes.size) {
      val b0 = jpegBytes[pos].toInt() and 0xFF
      if (b0 != 0xFF) {
        // Unexpected non-marker byte; inject XMP if not done and copy remainder
        writeXmpSegment()
        out.write(jpegBytes, pos, jpegBytes.size - pos)
        break
      }
      // Skip fill 0xFF bytes
      while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) {
        pos++
      }
      if (pos >= jpegBytes.size) break
      val marker = jpegBytes[pos].toInt() and 0xFF
      pos++

      // Standalone markers (TEM, RST0..7, SOI, EOI) have no length
      if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD9) {
        if (marker == 0xD9) {
          writeXmpSegment()
        }
        out.write(0xFF)
        out.write(marker)
        if (marker == 0xD9) {
          // Stop cleanly right at EOI so appended MP4 will have zero trailing bytes before it
          break
        }
        continue
      }

      // SOS (Start of Scan): inject XMP right before scan data if not yet placed after EXIF
      if (marker == 0xDA) {
        writeXmpSegment()
        out.write(0xFF)
        out.write(marker)
        out.write(jpegBytes, pos, jpegBytes.size - pos)
        break
      }

      if (pos + 2 > jpegBytes.size) {
        writeXmpSegment()
        out.write(0xFF)
        out.write(marker)
        out.write(jpegBytes, pos, jpegBytes.size - pos)
        break
      }

      val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
      val payloadStart = pos + 2
      val segEnd = (pos + segLen).coerceAtMost(jpegBytes.size)
      val segPayloadSize = (segEnd - payloadStart).coerceAtLeast(0)

      val isApp1 = marker == 0xE1
      val isOldXmp = isApp1 && startsWith(jpegBytes, payloadStart, segPayloadSize, XMP_HEADER_BYTES)
      val isExif = isApp1 && startsWith(jpegBytes, payloadStart, segPayloadSize, EXIF_HEADER_BYTES)
      val isApp0 = marker == 0xE0

      if (!isApp0 && !isExif && !isOldXmp) {
        // Place XMP right after APP0 and EXIF APP1, before other tables/markers
        writeXmpSegment()
      }

      if (!isOldXmp) {
        out.write(0xFF)
        out.write(marker)
        out.write(jpegBytes, pos, segEnd - pos)
      }

      if (isExif) {
        writeXmpSegment()
      }
      pos = segEnd
    }

    if (!xmpWritten) {
      // Fallback: if JPEG lacked markers after SOI, still ensure XMP exists
      val tail = out.toByteArray()
      val rebuilt = ByteArrayOutputStream(tail.size + segmentLengthField + 4)
      rebuilt.write(0xFF)
      rebuilt.write(0xD8)
      rebuilt.write(0xFF)
      rebuilt.write(0xE1)
      rebuilt.write((segmentLengthField ushr 8) and 0xFF)
      rebuilt.write(segmentLengthField and 0xFF)
      rebuilt.write(XMP_HEADER_BYTES)
      rebuilt.write(xmpBytes)
      if (tail.size > 2) rebuilt.write(tail, 2, tail.size - 2)
      return rebuilt.toByteArray()
    }

    return out.toByteArray()
  }

  /**
   * Streams only JPEG header markers before SOS (0xFFDA) to parse Motion Photo XMP without loading the file.
   */
  fun parseXmpFromJpegStream(input: InputStream): MotionPhotoXmpMetadata? {
    val b0 = input.read()
    val b1 = input.read()
    if (b0 != 0xFF || b1 != 0xD8) return null

    while (true) {
      var byteRead = input.read()
      while (byteRead != -1 && byteRead != 0xFF) {
        byteRead = input.read()
      }
      if (byteRead == -1) return null

      var marker = input.read()
      while (marker == 0xFF) {
        marker = input.read()
      }
      if (marker == -1 || marker == 0xDA || marker == 0xD9) {
        return null
      }
      if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) {
        continue
      }

      val lenHi = input.read()
      val lenLo = input.read()
      if (lenHi < 0 || lenLo < 0) return null
      val segLen = (lenHi shl 8) or lenLo
      if (segLen < 2) return null
      val payloadLen = segLen - 2

      if (marker == 0xE1 && payloadLen > XMP_HEADER_BYTES.size && payloadLen <= MAX_APP1_SEGMENT_PAYLOAD) {
        val payload = readExactBytes(input, payloadLen) ?: return null
        if (startsWith(payload, 0, payload.size, XMP_HEADER_BYTES)) {
          val xmpStr = String(
            payload,
            XMP_HEADER_BYTES.size,
            payload.size - XMP_HEADER_BYTES.size,
            Charsets.UTF_8,
          )
          return parseXmpXml(xmpStr)
        }
      } else {
        skipExact(input, payloadLen.toLong())
      }
    }
  }

  fun parseXmpXml(xmp: String): MotionPhotoXmpMetadata? {
    val motionPhotoFlag = extractXmlAttr(xmp, "GCamera:MotionPhoto") == "1"
    val microVideoFlag = extractXmlAttr(xmp, "GCamera:MicroVideo") == "1"
    val ptsUs = (extractXmlAttr(xmp, "GCamera:MotionPhotoPresentationTimestampUs")
      ?: extractXmlAttr(xmp, "GCamera:MicroVideoPresentationTimestampUs"))?.toLongOrNull()

    val itemLength = extractMotionPhotoItemLength(xmp)
    val microOffset = extractXmlAttr(xmp, "GCamera:MicroVideoOffset")?.toLongOrNull()

    val valid = (motionPhotoFlag && (itemLength ?: 0L) > 0L) ||
      (microVideoFlag && (microOffset ?: 0L) > 0L)

    if (!valid && !motionPhotoFlag && !microVideoFlag) return null

    return MotionPhotoXmpMetadata(
      isMotionPhoto = valid,
      motionPhotoLength = itemLength,
      microVideoOffset = microOffset,
      presentationTimestampUs = ptsUs,
      rawXmp = xmp,
    )
  }

  /**
   * Computes embedded MP4 byte start offset using XMP Item:Length first, MicroVideoOffset second,
   * and a streaming 64 KB box-validated 'ftyp' scan only as a last resort.
   */
  fun computeMp4Offset(
    fileLength: Long,
    metadata: MotionPhotoXmpMetadata?,
    fallbackStreamProvider: (() -> InputStream?)? = null,
  ): Long? {
    if (fileLength <= 16L) return null
    val itemLen = metadata?.motionPhotoLength
    if (itemLen != null && itemLen in 128L until fileLength) {
      return fileLength - itemLen
    }
    val microLen = metadata?.microVideoOffset
    if (microLen != null && microLen in 128L until fileLength) {
      return fileLength - microLen
    }
    val stream = fallbackStreamProvider?.invoke() ?: return null
    return stream.use { findMp4FtypOffsetStreaming(it) }
  }

  /**
   * Streaming search for an MP4 'ftyp' header box (size in 16..1024 + "ftyp") with a 64 KB buffer.
   */
  fun findMp4FtypOffsetStreaming(input: InputStream): Long? {
    val bufSize = 64 * 1024
    val overlap = 12
    val buf = ByteArray(bufSize + overlap)
    var carried = 0
    var fileOffsetOfWindowStart = 0L

    while (true) {
      val read = input.read(buf, carried, bufSize)
      if (read <= 0) break
      val total = carried + read
      var i = 4
      while (i <= total - 8) {
        if (buf[i] == 'f'.code.toByte() &&
          buf[i + 1] == 't'.code.toByte() &&
          buf[i + 2] == 'y'.code.toByte() &&
          buf[i + 3] == 'p'.code.toByte()
        ) {
          val boxSize = ((buf[i - 4].toInt() and 0xFF) shl 24) or
            ((buf[i - 3].toInt() and 0xFF) shl 16) or
            ((buf[i - 2].toInt() and 0xFF) shl 8) or
            (buf[i - 1].toInt() and 0xFF)
          if (boxSize in 16..1024) {
            return fileOffsetOfWindowStart + (i - 4)
          }
        }
        i++
      }
      if (total > overlap) {
        val keepStart = total - overlap
        System.arraycopy(buf, keepStart, buf, 0, overlap)
        fileOffsetOfWindowStart += keepStart
        carried = overlap
      } else {
        carried = total
      }
    }
    return null
  }

  /**
   * Streams MP4 payload starting at [startOffset] into [outFile] using a 64 KB buffer.
   */
  fun copyMp4FromOffset(input: InputStream, startOffset: Long, outFile: File): Boolean {
    if (startOffset < 0L) return false
    skipExact(input, startOffset)
    val buffer = ByteArray(64 * 1024)
    var totalCopied = 0L
    FileOutputStream(outFile).use { out ->
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        out.write(buffer, 0, read)
        totalCopied += read
      }
    }
    return totalCopied > 128L
  }

  private fun extractMotionPhotoItemLength(xmp: String): Long? {
    // Match Container:Item / Item attributes referencing MotionPhoto or video/mp4
    val itemBlockRegex = Pattern.compile("<[^>]*Container:Item([^>]*)>", Pattern.DOTALL)
    val matcher = itemBlockRegex.matcher(xmp)
    while (matcher.find()) {
      val attrs = matcher.group(1) ?: continue
      val isMotion = attrs.contains("MotionPhoto") || attrs.contains("video/mp4")
      if (isMotion) {
        val len = extractXmlAttr(attrs, "Item:Length")?.toLongOrNull()
        if (len != null && len > 0L) return len
      }
    }
    return null
  }

  private fun extractXmlAttr(xml: String, attrName: String): String? {
    val quoted = Pattern.quote(attrName)
    val matcher = Pattern.compile("""$quoted\s*=\s*"([^"]*)"""").matcher(xml)
    return if (matcher.find()) matcher.group(1) else null
  }

  private fun startsWith(array: ByteArray, offset: Int, available: Int, prefix: ByteArray): Boolean {
    if (available < prefix.size || offset + prefix.size > array.size) return false
    for (i in prefix.indices) {
      if (array[offset + i] != prefix[i]) return false
    }
    return true
  }

  private fun readExactBytes(input: InputStream, len: Int): ByteArray? {
    val buf = ByteArray(len)
    var offset = 0
    while (offset < len) {
      val read = input.read(buf, offset, len - offset)
      if (read < 0) return null
      offset += read
    }
    return buf
  }

  private fun skipExact(input: InputStream, bytesToSkip: Long) {
    var remaining = bytesToSkip
    val scratch = ByteArray(4096)
    while (remaining > 0L) {
      val skipped = input.skip(remaining)
      if (skipped > 0L) {
        remaining -= skipped
      } else {
        val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
        if (read < 0) throw EOFException("Unexpected EOF while skipping $bytesToSkip bytes")
        remaining -= read
      }
    }
  }
}
