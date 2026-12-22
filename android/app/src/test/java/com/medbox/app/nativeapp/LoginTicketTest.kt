package com.medbox.app.nativeapp

import com.google.zxing.BinaryBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.medbox.app.nativeapp.sync.cloud.LoginRequest
import com.medbox.app.nativeapp.sync.cloud.LoginTicket
import org.junit.Assert.*
import org.junit.Test

class LoginTicketTest {
    private val now = 1_800_000_000_000L
    private val ticket = LoginTicket("家里:平板", "device-1234", now)

    @Test fun roundTripUtf8AndLegacyDevice() {
        val image = QRCodeWriter().encode(ticket.qr, BarcodeFormat.QR_CODE, 440, 440,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        val pixels = IntArray(440 * 440) { if (image[it % 440, it / 440]) 0xff000000.toInt() else -1 }
        val code = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(440, 440, pixels)))).text
        assertEquals(ticket.qr, code)
        assertEquals("家里 平板", LoginRequest.parse(code, now).device)
        assertEquals("", LoginRequest.parse(code.substringBeforeLast(':'), now).deviceId)
    }

    @Test fun rejectExpiredFutureOrWrongPurpose() {
        assertThrows(IllegalArgumentException::class.java) { LoginRequest.parse(ticket.qr, now + 120_001) }
        assertThrows(IllegalArgumentException::class.java) { LoginRequest.parse(ticket.qr, now - 30_001) }
        assertThrows(IllegalArgumentException::class.java) { LoginRequest.parse(ticket.qr.replace("xyh-login", "other"), now) }
        assertThrows(IllegalArgumentException::class.java) { LoginRequest.parse(ticket.qr + ":extra", now) }
    }
}
