package com.ahmed.mersal

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guard for the v1.0.0 launch crash: TransferService ran
 * startForeground() with NO foregroundServiceType declared anywhere, which on
 * API 34+ (targetSdk 35) throws MissingForegroundServiceTypeException and kills
 * the process before any UI renders. Unit tests cannot execute the manifest,
 * so this test statically pins the declaration: if the type or its permission
 * is ever removed, this test fails before the APK ships.
 */
class ManifestGuardTest {

    private fun manifestText(): String {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),          // module dir (Gradle test default)
            File("app/src/main/AndroidManifest.xml"),      // project dir
            File("../app/src/main/AndroidManifest.xml")
        )
        for (c in candidates) if (c.exists()) return c.readText()
        throw AssertionError("AndroidManifest.xml not found from ${File(".").absolutePath}")
    }

    @Test
    fun transferServiceDeclaresForegroundServiceType() {
        val xml = manifestText()
        val match = Regex("""<service[^>]*\.TransferService[^>]*>""", RegexOption.DOT_MATCHES_ALL).find(xml)
        assertTrue("TransferService <service> element not found in manifest", match != null)
        val block = match!!.value
        // The element may be self-closing or carry its attributes before '>' —
        // search a window starting at the element for the type attribute.
        val window = xml.substring(match.range.first, minOf(xml.length, match.range.first + 400))
        assertTrue(
            "TransferService must declare android:foregroundServiceType=\"dataSync\" (v1.0.0 launch-crash regression)",
            window.contains("android:foregroundServiceType=\"dataSync\"")
        )
        assertTrue(block.isNotEmpty())
    }

    @Test
    fun manifestDeclaresDataSyncPermission() {
        val xml = manifestText()
        assertTrue(
            "FOREGROUND_SERVICE_DATA_SYNC permission is required on API 34+ for a dataSync FGS",
            xml.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
        )
    }

    @Test
    fun manifestDeclaresCameraForQrScanner() {
        val xml = manifestText()
        assertTrue(
            "CAMERA permission is required for the QR scanner screen",
            xml.contains("android.permission.CAMERA")
        )
        assertTrue(
            "The camera must stay optional (android:required=\"false\") so camera-less devices can install",
            xml.contains("android.hardware.camera") && xml.contains("android:required=\"false\"")
        )
        assertTrue(
            "QrScannerActivity must be declared or the Send-page scan button cannot open it",
            xml.contains(".ui.QrScannerActivity")
        )
    }
}
