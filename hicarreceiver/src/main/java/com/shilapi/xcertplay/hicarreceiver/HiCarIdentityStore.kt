/*
 * Copyright (C) 2026 DiPlay Contributors
 *
 * This file is part of DiPlay's :hicarreceiver module (OpenHC Huawei HiCar integration).
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 * References GGBondLab/OpenHC (https://github.com/GGBondLab/OpenHC) and
 * LinkeZhang/OpenHC (https://github.com/LinkeZhang/OpenHC).
 */
package com.shilapi.xcertplay.hicarreceiver

import android.content.Context
import io.github.gcbond.openhc.core.common.identity.IdentityAssets
import io.github.gcbond.openhc.core.nearby.NearbySession
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Parsed OpenHC head-unit identity configuration (`openhc-identity.json`).
 *
 * Supports both upstream OpenHC `format: 1` schema (`host` + `nearbyKeys` + `authService`, parsed
 * into [identityAssets]) and legacy flat JSON format for unit tests.
 * Secret material (keys/certificates) is kept in memory only and must never be logged in clear text.
 * Use [redactedSummary] for diagnostics.
 */
data class HiCarIdentity(
    val deviceId: String,
    val modelId: String,
    val manufacturer: String,
    val modelName: String,
    val bluetoothMac: String?,
    val credentialField: String,
    val rawJson: String,
    val subModelId: String = DEFAULT_SUB_MODEL_ID,
    val ability: Int = DEFAULT_ABILITY,
    val identityAssets: IdentityAssets? = null,
) {
    /** Safe, redacted summary suitable for diagnostic reports and UI status text. */
    fun redactedSummary(): String {
        val maskedDevice = if (deviceId.length <= 4) "****" else "${deviceId.take(2)}***${deviceId.takeLast(2)}"
        return "modelId=$modelId, subModelId=$subModelId, deviceId=$maskedDevice, manufacturer=$manufacturer, model=$modelName, ability=$ability, cred=$credentialField"
    }

    companion object {
        const val DEFAULT_SUB_MODEL_ID = "00"
        const val DEFAULT_ABILITY = 6
    }
}

/**
 * Public discovery parameters parsed from an upstream OpenHC / Huawei HiCar connection QR URI
 * (`hicar://car/connect?devicename=...&mac=...&moduleid=...&submoduleid=...&pin=...&ability=...`).
 *
 * Note: QR URIs carry public discovery parameters only and never contain private auth keys or
 * certificates required for full HiCar mutual authentication.
 */
data class ParsedHiCarConnectQr(
    val deviceName: String,
    val mac: String?,
    val moduleId: String,
    val subModelId: String,
    val pin: String?,
    val ability: Int,
)

enum class IdentitySource {
    USER_IMPORTED,
    BUILD_ASSET,
}

sealed class IdentityLoadResult {
    data class Loaded(
        val identity: HiCarIdentity,
        val source: IdentitySource,
    ) : IdentityLoadResult()

    data class MissingIdentity(
        val checkedLocations: List<String>,
        val reason: String,
    ) : IdentityLoadResult()

    data class InvalidIdentity(
        val source: IdentitySource,
        val error: String,
    ) : IdentityLoadResult()
}

/**
 * Abstraction over Android's `AssetManager` so [HiCarIdentityStore] can be tested on pure JVM.
 */
fun interface AssetTextReader {
    fun readAssetOrNull(assetName: String): String?
}

/**
 * Loads, validates, and persists `openhc-identity.json` with strict priority:
 * 1. Runtime user-imported file in app-private storage (`<filesDir>/openhc/openhc-identity.json`).
 * 2. Build-time injected asset (`assets/openhc-identity.json`, sourced from local-only
 *    `openhc.identity.dir` / `OPENHC_IDENTITY_DIR` and never committed to VCS).
 *
 * When neither source is present, returns [IdentityLoadResult.MissingIdentity].
 */
class HiCarIdentityStore(
    private val userIdentityFile: File,
    private val assetReader: AssetTextReader,
) {
    constructor(context: Context) : this(
        userIdentityFile = File(File(context.applicationContext.filesDir, PRIVATE_DIR_NAME), FILE_NAME),
        assetReader = createAssetReader(context.applicationContext),
    )

    fun load(): IdentityLoadResult {
        val checked = mutableListOf<String>()

        // Priority 1: runtime user-imported file in app-private storage.
        checked.add("private:${userIdentityFile.name}")
        if (userIdentityFile.isFile) {
            val content = runCatching { userIdentityFile.readText(Charsets.UTF_8) }.getOrNull()
            if (content == null) {
                return IdentityLoadResult.InvalidIdentity(
                    source = IdentitySource.USER_IMPORTED,
                    error = "无法读取已导入的 $FILE_NAME",
                )
            }
            return parseAndValidate(content, IdentitySource.USER_IMPORTED)
        }

        // Priority 2: build-time injected asset.
        checked.add("assets:$FILE_NAME")
        val assetContent = assetReader.readAssetOrNull(FILE_NAME)
        if (assetContent != null) {
            return parseAndValidate(assetContent, IdentitySource.BUILD_ASSET)
        }

        return IdentityLoadResult.MissingIdentity(
            checkedLocations = checked,
            reason = "未找到 $FILE_NAME（请通过运行时导入或本地构建注入 openhc.identity.dir）",
        )
    }

    /**
     * Validates [rawJson] and atomically saves it to app-private storage.
     * Never overwrites an existing valid file if validation fails.
     */
    fun importIdentity(rawJson: String): IdentityLoadResult {
        val validated = parseAndValidate(rawJson, IdentitySource.USER_IMPORTED)
        if (validated !is IdentityLoadResult.Loaded) {
            return validated
        }
        return try {
            val parent = userIdentityFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return IdentityLoadResult.InvalidIdentity(
                    source = IdentitySource.USER_IMPORTED,
                    error = "无法创建私密存储目录",
                )
            }
            val tmpFile = File(userIdentityFile.parentFile, "$FILE_NAME.tmp")
            tmpFile.writeText(rawJson.trim(), Charsets.UTF_8)
            if (userIdentityFile.exists() && !userIdentityFile.delete()) {
                tmpFile.delete()
                return IdentityLoadResult.InvalidIdentity(
                    source = IdentitySource.USER_IMPORTED,
                    error = "无法替换已有的 $FILE_NAME",
                )
            }
            if (!tmpFile.renameTo(userIdentityFile)) {
                tmpFile.copyTo(userIdentityFile, overwrite = true)
                tmpFile.delete()
            }
            validated
        } catch (e: IOException) {
            IdentityLoadResult.InvalidIdentity(
                source = IdentitySource.USER_IMPORTED,
                error = "保存 $FILE_NAME 失败: ${e.message ?: e.javaClass.simpleName}",
            )
        }
    }

    fun clearImportedIdentity(): Boolean {
        return !userIdentityFile.exists() || userIdentityFile.delete()
    }

    fun hasImportedIdentity(): Boolean = userIdentityFile.isFile

    fun importedFilePath(): String = userIdentityFile.absolutePath

    companion object {
        const val FILE_NAME = "openhc-identity.json"
        const val PRIVATE_DIR_NAME = "openhc"

        private fun createAssetReader(appContext: Context): AssetTextReader = AssetTextReader { assetName ->
            runCatching {
                appContext.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
        }

        private val CREDENTIAL_KEYS = listOf(
            "authKey",
            "auth_key",
            "certificate",
            "cert",
            "certChain",
            "privateKey",
            "private_key",
            "publicKey",
            "public_key",
            "carKey",
            "p2pKey",
            "pinCode",
        )

        internal fun parseAndValidate(rawJson: String, source: IdentitySource): IdentityLoadResult {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) {
                return IdentityLoadResult.InvalidIdentity(source, "$FILE_NAME 内容为空")
            }
            val obj = try {
                JSONObject(trimmed)
            } catch (e: JSONException) {
                return IdentityLoadResult.InvalidIdentity(source, "$FILE_NAME 不是合法的 JSON: ${e.message}")
            }

            // Primary format: upstream OpenHC format=1 (`host` + `nearbyKeys` + `authService`).
            if (obj.has("format") || (obj.has("host") && obj.has("nearbyKeys") && obj.has("authService"))) {
                val assets = try {
                    IdentityAssets.parse(trimmed)
                } catch (e: IllegalArgumentException) {
                    return IdentityLoadResult.InvalidIdentity(source, "OpenHC 身份资产校验失败: ${e.message}")
                }
                val hostObj = obj.optJSONObject("host")
                val brMac = firstNonBlank(obj, "brMac", "br_mac", "bluetoothMac", "btMac", "mac")
                    ?: hostObj?.let { firstNonBlank(it, "brMac", "br_mac", "bluetoothMac", "btMac", "mac") }
                val normalizedMac = brMac?.uppercase()
                val derivedDeviceId = runCatching {
                    NearbySession.deviceId(assets.host, normalizedMac)
                }.getOrElse {
                    NearbySession.deviceId(assets.host, null)
                }
                val ability = obj.optInt("ability", HiCarIdentity.DEFAULT_ABILITY)
                    .takeIf { it > 0 } ?: HiCarIdentity.DEFAULT_ABILITY
                return IdentityLoadResult.Loaded(
                    identity = HiCarIdentity(
                        deviceId = derivedDeviceId,
                        modelId = assets.host.modelId,
                        manufacturer = assets.host.brand,
                        modelName = assets.host.deviceName,
                        bluetoothMac = normalizedMac,
                        credentialField = "openhc-v1(nearbyKeys+authService)",
                        rawJson = trimmed,
                        subModelId = assets.host.subModelId,
                        ability = ability,
                        identityAssets = assets,
                    ),
                    source = source,
                )
            }

            val deviceId = firstNonBlank(obj, "deviceId", "device_id", "carDeviceId", "id")
                ?: return IdentityLoadResult.InvalidIdentity(source, "缺少必填字段: deviceId")

            val modelId = firstNonBlank(obj, "modelId", "model_id", "moduleid", "moduleId", "productId", "product_id")
                ?: return IdentityLoadResult.InvalidIdentity(source, "缺少必填字段: modelId")

            val matchedCred = CREDENTIAL_KEYS.firstOrNull { key ->
                val value = obj.opt(key)
                when (value) {
                    is String -> value.isNotBlank()
                    is JSONObject -> value.length() > 0
                    else -> value != null && value != JSONObject.NULL && value.toString().isNotBlank()
                }
            } ?: return IdentityLoadResult.InvalidIdentity(
                source,
                "缺少必填认证凭据字段（如 authKey / certificate / privateKey / publicKey）",
            )

            val manufacturer = firstNonBlank(obj, "manufacturer", "brand", "vendor") ?: "DiPlay"
            val modelName = firstNonBlank(obj, "modelName", "model_name", "deviceName", "devicename", "name") ?: "DiPlay HeadUnit"
            val brMac = firstNonBlank(obj, "brMac", "br_mac", "bluetoothMac", "btMac", "mac")?.uppercase()
            val subModelId = firstNonBlank(obj, "subModelId", "sub_model_id", "submoduleid", "subModuleId")
                ?: HiCarIdentity.DEFAULT_SUB_MODEL_ID
            val ability = obj.optInt("ability", HiCarIdentity.DEFAULT_ABILITY)
                .takeIf { it > 0 } ?: HiCarIdentity.DEFAULT_ABILITY

            return IdentityLoadResult.Loaded(
                identity = HiCarIdentity(
                    deviceId = deviceId,
                    modelId = modelId,
                    manufacturer = manufacturer,
                    modelName = modelName,
                    bluetoothMac = brMac,
                    credentialField = matchedCred,
                    rawJson = trimmed,
                    subModelId = subModelId,
                    ability = ability,
                ),
                source = source,
            )
        }

        /**
         * Parses an upstream OpenHC / Huawei HiCar QR URI:
         * `hicar://car/connect?devicename=OpenHC&mac=60:45:2E:6E:9D:FC&moduleid=000480&submoduleid=00&pin=591355&ability=6`
         */
        fun parseConnectQrUri(uri: String): ParsedHiCarConnectQr? {
            val trimmed = uri.trim()
            if (!trimmed.startsWith("hicar://car/connect?", ignoreCase = true)) {
                return null
            }
            val query = trimmed.substringAfter('?', "")
            if (query.isEmpty()) return null
            val params = mutableMapOf<String, String>()
            for (pair in query.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val key = pair.substring(0, idx).lowercase()
                val rawVal = pair.substring(idx + 1)
                val decoded = runCatching {
                    java.net.URLDecoder.decode(rawVal, "UTF-8")
                }.getOrDefault(rawVal).trim()
                if (decoded.isNotEmpty()) {
                    params[key] = decoded
                }
            }
            val moduleId = params["moduleid"] ?: return null
            val deviceName = params["devicename"] ?: "OpenHC"
            val mac = params["mac"]?.uppercase()
            val subModelId = params["submoduleid"] ?: HiCarIdentity.DEFAULT_SUB_MODEL_ID
            val pin = params["pin"]
            val ability = params["ability"]?.toIntOrNull()?.takeIf { it > 0 } ?: HiCarIdentity.DEFAULT_ABILITY
            return ParsedHiCarConnectQr(
                deviceName = deviceName,
                mac = mac,
                moduleId = moduleId,
                subModelId = subModelId,
                pin = pin,
                ability = ability,
            )
        }

        private fun firstNonBlank(obj: JSONObject, vararg keys: String): String? {
            for (key in keys) {
                if (obj.has(key) && !obj.isNull(key)) {
                    val value = obj.optString(key, "").trim()
                    if (value.isNotEmpty()) return value
                }
            }
            return null
        }
    }
}
