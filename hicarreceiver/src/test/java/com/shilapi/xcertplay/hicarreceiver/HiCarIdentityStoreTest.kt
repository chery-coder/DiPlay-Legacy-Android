/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.shilapi.xcertplay.hicarreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HiCarIdentityStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun validJson(
        deviceId: String = "HC-DEV-9876543210",
        modelId: String = "00010002",
        authKey: String = "SYNTHETIC_TEST_KEY_NOT_REAL",
    ): String = """
        {
          "deviceId": "$deviceId",
          "modelId": "$modelId",
          "manufacturer": "DiPlayTest",
          "modelName": "HeadUnit-Sim",
          "brMac": "AA:BB:CC:DD:EE:FF",
          "authKey": "$authKey"
        }
    """.trimIndent()

    @Test
    fun missingIdentityReturnsStructuredMissingState() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val store = HiCarIdentityStore(privateFile) { null }

        val result = store.load()
        assertTrue("Expected MissingIdentity, got $result", result is IdentityLoadResult.MissingIdentity)
        val missing = result as IdentityLoadResult.MissingIdentity
        assertEquals(listOf("private:openhc-identity.json", "assets:openhc-identity.json"), missing.checkedLocations)
    }

    @Test
    fun loadsBuildAssetWhenNoUserImportedFileExists() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val store = HiCarIdentityStore(privateFile) { name ->
            if (name == HiCarIdentityStore.FILE_NAME) validJson(deviceId = "ASSET-DEV-1234") else null
        }

        val result = store.load()
        assertTrue(result is IdentityLoadResult.Loaded)
        val loaded = result as IdentityLoadResult.Loaded
        assertEquals(IdentitySource.BUILD_ASSET, loaded.source)
        assertEquals("ASSET-DEV-1234", loaded.identity.deviceId)
        assertEquals("00010002", loaded.identity.modelId)
    }

    @Test
    fun userImportedFileTakesPriorityOverBuildAsset() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val store = HiCarIdentityStore(privateFile) {
            validJson(deviceId = "ASSET-DEV-1111")
        }

        val imported = store.importIdentity(validJson(deviceId = "USER-DEV-9999"))
        assertTrue(imported is IdentityLoadResult.Loaded)
        assertTrue(store.hasImportedIdentity())

        val loaded = store.load() as IdentityLoadResult.Loaded
        assertEquals(IdentitySource.USER_IMPORTED, loaded.source)
        assertEquals("USER-DEV-9999", loaded.identity.deviceId)

        assertTrue(store.clearImportedIdentity())
        assertFalse(store.hasImportedIdentity())

        val fallback = store.load() as IdentityLoadResult.Loaded
        assertEquals(IdentitySource.BUILD_ASSET, fallback.source)
        assertEquals("ASSET-DEV-1111", fallback.identity.deviceId)
    }

    @Test
    fun rejectsMalformedOrIncompleteJsonWithoutOverwritingValidFile() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val store = HiCarIdentityStore(privateFile) { null }

        assertTrue(store.importIdentity(validJson(deviceId = "GOOD-DEV-1234")) is IdentityLoadResult.Loaded)

        val badJson = store.importIdentity("{ not valid json")
        assertTrue(badJson is IdentityLoadResult.InvalidIdentity)

        val missingDeviceId = store.importIdentity("""{"modelId":"00010002","authKey":"abc"}""")
        assertTrue(missingDeviceId is IdentityLoadResult.InvalidIdentity)

        val missingCred = store.importIdentity("""{"deviceId":"DEV-1","modelId":"00010002"}""")
        assertTrue(missingCred is IdentityLoadResult.InvalidIdentity)

        // Original valid file must remain untouched.
        val stillValid = store.load() as IdentityLoadResult.Loaded
        assertEquals("GOOD-DEV-1234", stillValid.identity.deviceId)
    }

    @Test
    fun redactedSummaryNeverLeaksSecretAuthKey() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val secret = "SUPER_SECRET_PRIVATE_KEY_MATERIAL_999"
        val store = HiCarIdentityStore(privateFile) { validJson(authKey = secret) }

        val loaded = store.load() as IdentityLoadResult.Loaded
        val summary = loaded.identity.redactedSummary()
        assertFalse("Secret must not appear in redacted summary", summary.contains(secret))
        assertFalse("Full deviceId should be masked", summary.contains("HC-DEV-9876543210"))
        assertTrue(summary.contains("modelId=00010002"))
    }

    @Test
    fun parsesUpstreamOpenHcConnectQrUri() {
        val uri = "hicar://car/connect?devicename=OpenHC&mac=60:45:2E:6E:9D:FC&moduleid=000480&submoduleid=00&pin=591355&ability=6"
        val parsed = HiCarIdentityStore.parseConnectQrUri(uri)
        assertNotNull(parsed)
        assertEquals("OpenHC", parsed?.deviceName)
        assertEquals("60:45:2E:6E:9D:FC", parsed?.mac)
        assertEquals("000480", parsed?.moduleId)
        assertEquals("00", parsed?.subModelId)
        assertEquals("591355", parsed?.pin)
        assertEquals(6, parsed?.ability)
    }

    @Test
    fun parsesUpstreamOpenHcFormat1IdentityAssetsAndRedactsKeys() {
        val privateFile = File(tempFolder.root, "openhc/openhc-identity.json")
        val format1Json = """
            {
              "format": 1,
              "host": {
                "modelId": "000405",
                "subModelId": "04",
                "brand": "BYD",
                "deviceName": "DiPlay"
              },
              "nearbyKeys": {
                "rootKey": "AAAAAAAAAAAAAAAAAAAAAA==",
                "constA": "BBBBBBBBBBBBBBBBBBBBBB==",
                "constB": "CCCCCCCCCCCCCCCCCCCCCC=="
              },
              "authService": {
                "packageName": "example.package",
                "serviceType": "EXAMPLE",
                "envelopeVersion": "1.0"
              }
            }
        """.trimIndent()
        val store = HiCarIdentityStore(privateFile) { format1Json }

        val result = store.load()
        assertTrue("Expected Loaded, got $result", result is IdentityLoadResult.Loaded)
        val loaded = (result as IdentityLoadResult.Loaded).identity
        assertNotNull("Expected parsed IdentityAssets", loaded.identityAssets)
        assertEquals("000405", loaded.modelId)
        assertEquals("04", loaded.subModelId)
        assertEquals("BYD", loaded.manufacturer)
        assertEquals("DiPlay", loaded.modelName)
        assertEquals("00040504", loaded.identityAssets?.host?.fullModel)
        val summary = loaded.redactedSummary()
        assertFalse(summary.contains("AAAAAAAAAAAAAAAAAAAAAA=="))
        assertFalse(summary.contains("BBBBBBBBBBBBBBBBBBBBBB=="))
        assertTrue(summary.contains("modelId=000405"))
    }
}
