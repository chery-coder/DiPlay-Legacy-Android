package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DiPlayUpdateClientTest {
    private val name = "DiPlay-v0.2.34-legacy-release.apk"
    private val prefix = "https://github.com/chery-coder/DiPlay-Legacy-Android/releases/download/v0.2.34/"

    @Test fun legacyHttpOnlyAllowsTls12NeverSsl3() {
        val spec = DiPlayUpdateClient.legacyTlsSpec()
        assertTrue(spec.isTls)
        assertEquals(listOf(okhttp3.TlsVersion.TLS_1_2), spec.tlsVersions())
        assertFalse(spec.tlsVersions()!!.contains(okhttp3.TlsVersion.SSL_3_0))
    }

    @Test fun retriesOnlyWhenVendorForcesDisabledSslv3() {
        val disabled = javax.net.ssl.SSLHandshakeException(
            "No enabled protocols; SSLv3 is no longer supported and was filtered from the list")
        assertTrue(DiPlayUpdateClient.isObsoleteSslv3Failure(disabled))
        assertTrue(DiPlayUpdateClient.isObsoleteSslv3Failure(
            java.io.IOException("wrapped", disabled)))
        assertFalse(DiPlayUpdateClient.isObsoleteSslv3Failure(
            javax.net.ssl.SSLHandshakeException("Certificate chain validation failed")))
        assertFalse(DiPlayUpdateClient.isObsoleteSslv3Failure(
            java.net.SocketTimeoutException("Read timed out")))
    }

    @Test fun githubApkPrefersDomesticRelayWithDirectFallback() {
        val url = prefix + name
        assertEquals(
            listOf("https://ghproxy.net/$url", "https://gh-proxy.com/$url", url),
            DiPlayUpdateClient.downloadCandidates(url)
        )
        assertEquals(listOf("https://example.com/test.apk"), DiPlayUpdateClient.downloadCandidates("https://example.com/test.apk"))
    }

    @Test fun checksumIsFetchedFromTheCanonicalUrlWithMirrorFallback() {
        val url = "$prefix$name.sha256"
        assertEquals(
            listOf(url, "https://ghproxy.net/$url", "https://gh-proxy.com/$url"),
            DiPlayUpdateClient.checksumCandidates(url)
        )
    }

    @Test fun approvedHostsAllowGitHubDomesticMirrorsAndGitee() {
        assertTrue(DiPlayUpdateClient.isApprovedHost("api.github.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("github.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("objects.githubusercontent.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("release-assets.githubusercontent.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("ghproxy.net"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("gh-proxy.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("gitee.com"))
        assertTrue(DiPlayUpdateClient.isApprovedHost("api.gitee.com"))
        assertFalse(DiPlayUpdateClient.isApprovedHost("evil.com"))
        assertFalse(DiPlayUpdateClient.isApprovedHost("notgithub.com"))
        assertFalse(DiPlayUpdateClient.isApprovedHost("notgitee.com"))
    }

    @Test fun giteeFallbackOnlyRunsWhenGitHubDiscoveryFails() {
        val githubRelease = DiPlayUpdateClient.Release("v0.2.34", "notes", name,
            prefix + name, "$prefix$name.sha256", 1024)
        var giteeCalls = 0
        assertEquals(githubRelease, DiPlayUpdateClient.latestWithFallback(
            github = { githubRelease },
            gitee = { giteeCalls++; githubRelease },
        ))
        assertEquals(0, giteeCalls)
        assertNull(DiPlayUpdateClient.latestWithFallback(
            github = { null },
            gitee = { giteeCalls++; githubRelease },
        ))
        assertEquals(0, giteeCalls)
    }

    @Test fun giteeFallbackServesReleaseWhenGitHubThrows() {
        val giteePrefix = "https://gitee.com/JingRuirui/DiPlay-Legacy-Android/releases/download/v0.2.34/"
        val giteeRelease = DiPlayUpdateClient.Release("v0.2.34", "notes", name,
            giteePrefix + name, "$giteePrefix$name.sha256", 1024)
        assertEquals(giteeRelease, DiPlayUpdateClient.latestWithFallback(
            github = { throw java.io.IOException("Update server returned HTTP 404") },
            gitee = { giteeRelease },
        ))
    }

    @Test fun bothSourcesFailingSurfacesGiteeErrorWithGitHubSuppressed() {
        val githubFailure = java.io.IOException("Update server returned HTTP 404")
        try {
            DiPlayUpdateClient.latestWithFallback(
                github = { throw githubFailure },
                gitee = { throw java.io.IOException("Gitee release has no valid ID") },
            )
            throw AssertionError("Both sources failing should throw")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message!!.contains("Gitee"))
            assertTrue(expected.suppressed.contains(githubFailure))
        }
    }

    @Test fun acceptsOnlyHigherStableVersion() {
        assertTrue(DiPlayUpdateClient.newerVersion("v0.2.34", "0.2.33"))
        assertTrue(DiPlayUpdateClient.newerVersion("v1.0.0", "0.9.99"))
        assertFalse(DiPlayUpdateClient.newerVersion("v0.2.33", "0.2.33"))
        assertFalse(DiPlayUpdateClient.newerVersion("v0.2.32", "0.2.33"))
        assertFalse(DiPlayUpdateClient.newerVersion("v0.2.34-beta", "0.2.33"))
        assertFalse(DiPlayUpdateClient.newerVersion("vabc", "0.2.33"))
    }

    @Test fun discoversReleaseOnlyWithMatchingApkAndChecksumAssets() {
        val release = DiPlayUpdateClient.parseLatest(json(), "0.2.33")
        assertEquals("v0.2.34", release?.tag)
        assertEquals(name, release?.apkName)
        assertEquals(prefix + name, release?.apkUrl)
        assertNull(DiPlayUpdateClient.parseLatest(json(), "0.2.34"))
        assertNull(DiPlayUpdateClient.parseLatest(json(prerelease = true), "0.2.33"))
    }

    @Test fun rejectsMissingOrExternalReleaseAssets() {
        try {
            DiPlayUpdateClient.parseLatest(json(shaName = "different.sha256"), "0.2.33")
            throw AssertionError("Missing checksum should fail")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message!!.contains("SHA-256"))
        }
        try {
            DiPlayUpdateClient.parseLatest(json(apkUrl = "https://malicious.example/$name"), "0.2.33")
            throw AssertionError("External asset should fail")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message!!.contains("APK"))
        }
    }

    @Test fun checksumAcceptsOnlyValidDigestForExpectedApk() {
        val hash = "a".repeat(64)
        assertEquals(hash, DiPlayUpdateClient.parseChecksum("$hash  $name\n", name))
        assertEquals(hash, DiPlayUpdateClient.parseChecksum("\uFEFF$hash  $name\n", name))
        assertEquals(hash, DiPlayUpdateClient.parseChecksum(hash, name))
        for (bad in listOf("abcd  $name", "$hash  different.apk", "a".repeat(65))) {
            try {
                DiPlayUpdateClient.parseChecksum(bad, name)
                throw AssertionError("Expected rejection of invalid digest: $bad")
            } catch (_: java.io.IOException) { }
        }
    }

    private fun json(
        prerelease: Boolean = false,
        shaName: String = "$name.sha256",
        apkUrl: String = prefix + name,
    ): String = org.json.JSONObject().apply {
        put("tag_name", "v0.2.34")
        put("prerelease", prerelease)
        put("draft", false)
        put("body", "A stable update")
        put("assets", org.json.JSONArray().apply {
            put(org.json.JSONObject().put("name", name).put("size", 1024)
                .put("browser_download_url", apkUrl))
            put(org.json.JSONObject().put("name", shaName).put("size", 100)
                .put("browser_download_url", prefix + shaName))
        })
    }.toString()
    @Test fun cancellationStopsBeforeNextSourceIncludingChecksumFallback() {
        val request = UpdateDownload()
        var attempts = 0
        val result = runCatching {
            DiPlayUpdateClient.trySources(listOf("origin", "relay")) {
                request.checkOpen()
                attempts++
                request.cancel()
                request.checkOpen()
            }
        }
        assertTrue(result.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(1, attempts)
        val recovered = DiPlayUpdateClient.trySources(listOf("first", "second")) {
            if (it == "first") throw java.net.SocketTimeoutException()
            it
        }
        assertEquals("second", recovered)
    }

    @Test fun cancellingInterruptsActiveConnectionEvenBeforeFirstProgress() {
        val request = UpdateDownload()
        val connection = org.mockito.Mockito.mock(javax.net.ssl.HttpsURLConnection::class.java)
        request.watch(connection)
        request.cancel()
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.timeout(2000)).disconnect()
        assertTrue(runCatching { request.checkOpen() }.isFailure)
    }
}
