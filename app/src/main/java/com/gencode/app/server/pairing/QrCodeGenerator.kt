package com.gencode.app.server.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR üretimi (zxing `core`). Android'e bağımlı değildir; testler JVM'de çalışır. */
object QrCodeGenerator {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    /** [size]×[size] piksellik bir bit matrisi; kenar boşluğu (quiet zone) dahildir. */
    fun matrix(content: String, size: Int = 768): BitMatrix {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2,
        )
        return QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
    }

    /** ARGB piksel dizisi (siyah modül / beyaz zemin). Karanlık temada bile okunsun diye zemin hep beyazdır. */
    fun pixels(matrix: BitMatrix): IntArray = IntArray(matrix.width * matrix.height) { i ->
        if (matrix.get(i % matrix.width, i / matrix.width)) BLACK else WHITE
    }
}
