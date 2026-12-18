// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.LinearLayout
import com.shilapi.xcertplay.DiPlayActivity.Companion.ADB_KEY_SAVE_WAIT_MILLIS
import com.shilapi.xcertplay.DiPlayActivity.Companion.BYD_VEHICLE_TAG
import com.shilapi.xcertplay.DiPlayActivity.Companion.VEHICLE_VALIDATION_RETRY_MILLIS
import com.shilapi.xcertplay.DiPlayActivity.VehicleProbeAttempt
import com.shilapi.xcertplay.DiPlayActivity.VehicleValidationAttempt
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.hud.BydAdbAccess
import com.shilapi.xcertplay.hud.BydFieldSource
import com.shilapi.xcertplay.hud.BydNavigationOutputs
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.hud.BydVehicleCapabilities
import com.shilapi.xcertplay.hud.BydVehicleField
import com.shilapi.xcertplay.hud.BydVehicleFieldStore
import com.shilapi.xcertplay.hud.BydVehicleProbeOutcome
import com.shilapi.xcertplay.transport.EvChargingConnectors
import kotlin.math.roundToInt

internal fun DiPlayActivity.advancedVehicleDataInternal(card: LinearLayout) {
    val legacyMode = BydOutputSettings.legacyVehicleProbe(this)
    card.addView(label(getString(R.string.advanced_vehicle_data_description), 14, MUTED)
        .apply { setPadding(0, dp(12), 0, 0) })
    choice(
        card,
        getString(R.string.vehicle_data_mode),
        listOf(
            getString(R.string.vehicle_data_mode_default),
            getString(R.string.vehicle_data_mode_legacy),
        ),
        if (legacyMode) 1 else 0,
        reconnects = false,
        announcesReconnect = vehicleDataSwitchesOn(),
        // A switch during ADB work would be dropped by the running step.
        enabled = !adbSwitchChangePending && !vehicleAdbWorkInProgress(),
    ) { selectVehicleDataMode(it == 1) }
    if (!legacyMode) {
        defaultVehicleData(card)
        return
    }
    val capabilities = displayedVehicleCapabilities()
    val adbText = when {
        vehicleProbeAuthorizationInProgress -> getString(R.string.adb_checking_may_ask)
        adbCheckInProgress -> getString(if (adbCheckMayAsk)
            R.string.adb_checking_may_ask else R.string.adb_checking)
        vehicleProbeInProgress || automaticVehicleValidationInProgress ->
            getString(R.string.probing_vehicle_data)
        adbCheckFailed -> getString(R.string.adb_check_failed)
        adbAccessState == null && capabilities != null -> getString(R.string.vehicle_probe_saved_automatic)
        adbAccessState == null -> getString(R.string.adb_not_checked)
        else -> adbLinkStatusText(requireNotNull(adbAccessState))
    }
    val healthy = capabilities != null && !adbCheckFailed && vehicleProbeOutcome?.error == null &&
        pendingVehicleLostFields.isEmpty() &&
        (adbAccessState == null || adbAccessState == BydAdbAccess.State.READY)
    card.addView(label(adbText, 14, if (healthy) MUTED else WARNING)
        .apply { setPadding(0, dp(12), 0, 0) })
    if (capabilities != null) {
        showVehicleProbeResults(card, capabilities)
        showVehicleDataSettings(card, capabilities)
    }
    if (vehicleProbeAuthorizationInProgress || adbCheckInProgress ||
        vehicleProbeInProgress || automaticVehicleValidationInProgress) return
    vehicleProbeOutcome?.error?.let {
        card.addView(label(getString(R.string.vehicle_probe_failed, it), 14, WARNING)
            .apply { setPadding(0, dp(10), 0, 0) })
    }
    if (pendingVehicleLostFields.isNotEmpty()) {
        card.addView(label(
            getString(
                R.string.vehicle_probe_lost_saved_fields,
                localizedVehicleFields(pendingVehicleLostFields),
            ),
            14,
            WARNING,
        ).apply { setPadding(0, dp(10), 0, 0) })
        card.addView(button(getString(R.string.replace_saved_vehicle_data_anyway), false) {
            replaceSavedVehicleDataAnyway()
        }, matchButton(10, 56))
    }
    val needsUserAction = capabilities == null || adbCheckFailed || vehicleProbeOutcome?.error != null ||
        pendingVehicleLostFields.isNotEmpty() ||
        adbAccessState in setOf(BydAdbAccess.State.NOT_APPROVED, BydAdbAccess.State.ADB_OFF, BydAdbAccess.State.PAIRING_ONLY)
    if (needsUserAction) {
        val title = if (adbAccessState == BydAdbAccess.State.NOT_APPROVED) {
            R.string.request_adb_authorization
        } else if (capabilities == null) {
            R.string.probe_adb_and_vehicle_data
        } else {
            R.string.probe_vehicle_data_again
        }
        card.addView(button(getString(title), false) {
            probeVehicleData(mayAsk = true)
        }.apply { isEnabled = !adbSwitchChangePending && !adbCheckInProgress }, matchButton(10, 56))
    }
}

internal fun DiPlayActivity.defaultVehicleData(card: LinearLayout) {
    val adbText = when {
        vehicleProbeAuthorizationInProgress -> getString(R.string.adb_checking_may_ask)
        adbCheckInProgress -> getString(if (adbCheckMayAsk)
            R.string.adb_checking_may_ask else R.string.adb_checking)
        vehicleProbeInProgress -> getString(R.string.probing_vehicle_data)
        adbCheckFailed -> getString(R.string.adb_check_failed)
        adbAccessState == null -> getString(R.string.adb_not_checked)
        else -> adbLinkStatusText(requireNotNull(adbAccessState))
    }
    val healthy = !adbCheckFailed && vehicleProbeOutcome?.error == null &&
        (adbAccessState == null || adbAccessState == BydAdbAccess.State.READY)
    card.addView(label(adbText, 14, if (healthy) MUTED else WARNING)
        .apply { setPadding(0, dp(12), 0, 0) })
    val busy = vehicleProbeAuthorizationInProgress || adbCheckInProgress || vehicleProbeInProgress
    if (!busy && adbAccessState == BydAdbAccess.State.READY) {
        defaultVehicleStatus?.let { showDefaultVehicleReadings(card, it) }
    }
    vehicleProbeOutcome?.error?.let {
        card.addView(label(getString(R.string.vehicle_probe_failed, it), 14, WARNING)
            .apply { setPadding(0, dp(10), 0, 0) })
    }
    showVehicleDataSettings(card, capabilities = null)
    if (!busy) {
        card.addView(button(getString(R.string.check_adb_access), false) {
            checkAdbState(mayAsk = true)
        }.apply { isEnabled = !adbSwitchChangePending }, matchButton(10, 56))
    }
}

/** The last default-mode reads; a value an enabled switch needs is a warning when missing. */
internal fun DiPlayActivity.showDefaultVehicleReadings(card: LinearLayout, status: BydAdbAccess.Status) {
    fun reading(value: String?, unreadable: Int, needed: Boolean) {
        val text = value ?: getString(unreadable).takeIf { needed } ?: return
        card.addView(label(text, 14, if (value != null) MUTED else WARNING))
    }
    val battery = status.batteryPercent?.let { percent ->
        status.rangeKm?.let { getString(R.string.adb_battery_reading, percent.roundToInt(), it) }
    }
    reading(battery, R.string.adb_battery_unreadable, BydOutputSettings.batteryToIphone(this))
    reading(status.speedKmh?.let { getString(R.string.adb_vehicle_speed_reading, it.roundToInt()) },
        R.string.adb_vehicle_speed_unreadable, BydOutputSettings.wheelSpeedToIphone(this))
    reading(status.gear?.let { getString(R.string.adb_vehicle_gear_reading, it.letter.toString()) },
        R.string.adb_vehicle_gear_unreadable,
        BydOutputSettings.wheelSpeedToIphone(this) || BydOutputSettings.videoWhileParked(this))
}

internal fun DiPlayActivity.selectVehicleDataModeInternal(legacyMode: Boolean) {
    if (adbSwitchChangePending) return
    // A stale mode dialog must also invalidate a probe when the Boolean stays the same.
    synchronized(vehicleOperationLock) { vehicleProbeGeneration++ }
    vehicleProbeAuthorizationInProgress = false
    vehicleProbeInProgress = false
    if (!legacyMode) {
        cancelAutomaticVehicleValidationForUserOperation(resumeAfter = false)
        synchronized(vehicleOperationLock) {
            BydOutputSettings.setLegacyVehicleProbe(this, false)
        }
        vehicleProbeOutcome = null
        pendingVehicleReplacement = null
        pendingVehicleLostFields = emptySet()
        defaultVehicleStatus = null
        render()
        // The session was built from the legacy probe; apply once the default reads succeed.
        vehicleDataReconnectPending = vehicleDataSwitchesOn()
        if (vehicleDataReconnectPending) checkAdbState(mayAsk = true)
        return
    }
    if (BydVehicleFieldStore.load(this) == null) {
        probeVehicleData(mayAsk = true, activateLegacyModeOnSuccess = true)
        return
    }
    synchronized(vehicleOperationLock) {
        BydOutputSettings.setLegacyVehicleProbe(this, true)
    }
    vehicleProbeOutcome = null
    pendingVehicleReplacement = null
    pendingVehicleLostFields = emptySet()
    scheduleAutomaticVehicleValidation()
    render()
    // With every vehicle-data switch off, the mode changes nothing CarPlay was told.
    if (vehicleDataSwitchesOn()) reconnectForVehicleSetting()
}

// Probe results are saved before they are shown, so the saved snapshot is the newest without
// trusting the clock.
internal fun DiPlayActivity.displayedVehicleCapabilities(): BydVehicleCapabilities? =
    BydVehicleFieldStore.load(this) ?: vehicleProbeOutcome?.capabilities

internal fun DiPlayActivity.localizedVehicleFields(fields: Set<BydVehicleField>): String = fields.map { field ->
    getString(when (field) {
        BydVehicleField.SPEED -> R.string.vehicle_field_speed
        BydVehicleField.GEAR -> R.string.vehicle_field_gear
        BydVehicleField.SOC, BydVehicleField.RANGE, BydVehicleField.REMAINING_KWH ->
            R.string.vehicle_field_battery
        BydVehicleField.BMS_STATE -> R.string.vehicle_field_charging
    })
}.distinct().joinToString()

internal fun DiPlayActivity.replaceSavedVehicleDataAnyway() {
    val candidate = pendingVehicleReplacement ?: return
    // Never over a snapshot saved since the comparison; a failed write is shown, not thrown.
    val error = runCatching {
        BydVehicleFieldStore.replaceAnyway(applicationContext, pendingVehicleReplacementExpected, candidate)
    }.fold(
        onSuccess = { replaced -> if (replaced) null else getString(R.string.vehicle_probe_snapshot_changed) },
        onFailure = { it.message ?: it.javaClass.simpleName },
    )
    Log.i(BYD_VEHICLE_TAG, "user replaced saved vehicle data error=${error ?: "none"}")
    pendingVehicleReplacement = null
    pendingVehicleLostFields = emptySet()
    vehicleProbeOutcome = error?.let { BydVehicleProbeOutcome(BydAdbAccess.State.READY, error = it) }
    render()
}

internal fun DiPlayActivity.showVehicleProbeResults(card: LinearLayout, capabilities: BydVehicleCapabilities) {
    val catalogFields = capabilities.fields.values.count { it.address?.source == BydFieldSource.FIRMWARE }
    card.addView(label(getString(if (capabilities.catalogAvailable)
        R.string.vehicle_probe_catalog_ready else R.string.vehicle_probe_catalog_fallback, catalogFields),
        14, if (capabilities.catalogAvailable) MUTED else WARNING).apply { setPadding(0, dp(14), 0, 0) })

    val speed = capabilities.result(BydVehicleField.SPEED)
    val speedValue = speed.value
    val speedText = when {
        speedValue != null -> getString(R.string.adb_vehicle_speed_reading, speedValue.roundToInt())
        speed.supported -> getString(R.string.vehicle_probe_cached_supported, getString(R.string.vehicle_field_speed))
        else -> getString(R.string.adb_vehicle_speed_unreadable)
    }
    card.addView(label(speedText, 14, if (speed.supported) MUTED else WARNING))
    val gear = capabilities.result(BydVehicleField.GEAR)
    val gearValue = gear.value
    val gearText = when {
        gearValue != null -> getString(R.string.adb_vehicle_gear_reading, gearLetter(gearValue.toInt()))
        gear.supported -> getString(R.string.vehicle_probe_cached_supported, getString(R.string.vehicle_field_gear))
        else -> getString(R.string.adb_vehicle_gear_unreadable)
    }
    card.addView(label(gearText, 14, if (gear.supported) MUTED else WARNING))

    if (capabilities.batterySupported) {
        val percentValue = capabilities.result(BydVehicleField.SOC).value
        val rangeValue = capabilities.result(BydVehicleField.RANGE).value
        val energy = capabilities.result(BydVehicleField.REMAINING_KWH).value
        card.addView(label(if (percentValue == null || rangeValue == null) {
            getString(R.string.vehicle_probe_cached_supported, getString(R.string.vehicle_field_battery))
        } else if (energy != null) {
            getString(R.string.vehicle_probe_battery_reading,
                percentValue.roundToInt(), rangeValue.roundToInt(), energy)
        } else {
            getString(R.string.vehicle_probe_battery_without_energy,
                percentValue.roundToInt(), rangeValue.roundToInt())
        }, 14, if (energy != null || percentValue == null) MUTED else WARNING))
    } else {
        card.addView(label(getString(R.string.adb_battery_unreadable), 14, WARNING))
    }
    val charging = capabilities.result(BydVehicleField.BMS_STATE)
    val chargingValue = charging.value
    val chargingText = when {
        chargingValue != null -> getString(R.string.vehicle_probe_charging_state, chargingValue.toInt())
        charging.supported -> getString(R.string.vehicle_probe_cached_supported, getString(R.string.vehicle_field_charging))
        else -> getString(R.string.vehicle_probe_charging_unreadable)
    }
    card.addView(label(chargingText, 14, if (charging.supported) MUTED else WARNING))
}

internal fun DiPlayActivity.showVehicleDataSettings(card: LinearLayout, capabilities: BydVehicleCapabilities?) {
    if (capabilities == null || capabilities.batterySupported) {
        toggle(card, getString(R.string.car_battery_for_the_iphone),
            getString(R.string.car_battery_for_the_iphone_description),
            BydOutputSettings.batteryToIphone(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setBatteryToIphone(this, it)
            onVehicleDataSettingChanged(it)
        }
        val connectors = EvChargingConnectors.entries
        choice(card, getString(R.string.charging_connectors), connectors.map { it.localizedLabel(this) },
            connectors.indexOf(BydOutputSettings.chargingConnectors(this))) {
            BydOutputSettings.setChargingConnectors(this, connectors[it])
        }
        val lowCharge = BydOutputSettings.lowChargePresets
        choice(card, getString(R.string.low_charge_warning), lowCharge.map {
                getString(if (it == BydOutputSettings.DEFAULT_LOW_CHARGE_PERCENT)
                    R.string.percent_default else R.string.percent_value, it)
            }, lowCharge.indexOf(BydOutputSettings.lowChargePercent(this)).coerceAtLeast(0), reconnects = false) {
            BydOutputSettings.setLowChargePercent(this, lowCharge[it])
        }
    }
    if (capabilities == null || capabilities.motionSupported) {
        toggle(card, getString(R.string.wheel_speed_for_tunnels),
            getString(R.string.wheel_speed_for_tunnels_description),
            BydOutputSettings.wheelSpeedToIphone(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setWheelSpeedToIphone(this, it)
            onVehicleDataSettingChanged(it)
        }
    }
    if (capabilities == null || capabilities.gearSupported) {
        toggle(card, getString(R.string.video_while_parked),
            getString(R.string.video_while_parked_description),
            BydOutputSettings.videoWhileParked(this), enabled = !adbSwitchChangePending) {
            BydOutputSettings.setVideoWhileParked(this, it)
            onVehicleDataSettingChanged(it)
        }
    }
}

internal fun DiPlayActivity.onVehicleDataSettingChanged(enabled: Boolean) {
    if (!enabled) {
        reconnectForVehicleSetting()
    } else if (BydOutputSettings.legacyVehicleProbe(this)) {
        scheduleAutomaticVehicleValidation()
        reconnectForVehicleSetting()
    } else {
        // Default mode applies the switch once a check reads what the enabled switches need.
        vehicleDataReconnectPending = true
        checkAdbState(mayAsk = true)
    }
}

// The approval dialog can open only after an explicit user action.
internal fun DiPlayActivity.checkAdbStateInternal(mayAsk: Boolean) {
    if (adbSwitchChangePending || vehicleAdbWorkInProgress()) return
    val legacy = BydOutputSettings.legacyVehicleProbe(this)
    // Only a validation this check interrupts runs again; a Dashboard switch needs no vehicle check.
    cancelAutomaticVehicleValidationForUserOperation(
        resumeAfter = automaticVehicleValidationInProgress || automaticVehicleValidationPending,
    )
    val generation = ++adbCheckGeneration
    adbCheckInProgress = true
    adbCheckMayAsk = mayAsk
    adbCheckFailed = false
    render()
    val backend = BydVehicleSettingsBackendProvider.current
    backend.execute("diplay-adb-state") {
        val result = runCatching {
            if (legacy) {
                BydAdbAccess.Status(backend.checkState(applicationContext, mayAsk))
            } else {
                // The default battery path must publish its first sample before CarPlay reconnects.
                backend.check(applicationContext, mayAsk)
            }
        }
        runOnUiThread {
            val current = generation == adbCheckGeneration
            if (current) {
                adbCheckInProgress = false
                adbCheckMayAsk = false
            }
            if (!current || isFinishing || isDestroyed) return@runOnUiThread
            adbCheckFailed = result.isFailure
            val status = result.getOrNull()
            adbAccessState = status?.state
            if (!legacy) defaultVehicleStatus = status
            if (!legacy && adbAccessState == BydAdbAccess.State.READY) {
                vehicleProbeOutcome = null
            }
            render()
            // Unreadable data keeps the current connection; the page shows what is missing.
            if (!legacy && vehicleDataReconnectPending && status?.state == BydAdbAccess.State.READY &&
                enabledVehicleDataReadable(null, status)) {
                vehicleDataReconnectPending = false
                reconnectForVehicleSetting()
            }
            runPendingAutomaticVehicleValidation()
        }
    }
}

/** First probe or user retry: one click handles ADB authorization, probing and persistence. */
internal fun DiPlayActivity.probeVehicleDataInternal(mayAsk: Boolean) =
    probeVehicleData(mayAsk, activateLegacyModeOnSuccess = false)

internal fun DiPlayActivity.probeVehicleData(mayAsk: Boolean, activateLegacyModeOnSuccess: Boolean) {
    if (adbSwitchChangePending || vehicleAdbWorkInProgress()) return
    val expectedLegacyMode = BydOutputSettings.legacyVehicleProbe(this)
    val expectedSnapshot = cancelAutomaticVehicleValidationForUserOperation(resumeAfter = false)
    val generation = ++vehicleProbeGeneration
    vehicleProbeAuthorizationInProgress = mayAsk
    vehicleProbeInProgress = !mayAsk
    adbCheckFailed = false
    pendingVehicleReplacement = null
    pendingVehicleLostFields = emptySet()
    Log.i(BYD_VEHICLE_TAG, "user vehicle probe starting mayAsk=$mayAsk")
    render()
    val backend = BydVehicleSettingsBackendProvider.current
    backend.execute("diplay-byd13-probe") {
        val app = applicationContext
        val attempt = runCatching {
            val access = backend.checkState(app, mayAsk)
            if (access != BydAdbAccess.State.READY) {
                VehicleProbeAttempt(BydVehicleProbeOutcome(access))
            } else {
                runOnUiThread {
                    if (generation == vehicleProbeGeneration && !isFinishing && !isDestroyed) {
                        vehicleProbeAuthorizationInProgress = false
                        vehicleProbeInProgress = true
                        render()
                    }
                }
                var candidate = backend.probe(app, persist = false)
                if (candidate.access == BydAdbAccess.State.NOT_APPROVED) {
                    // adbd confirms "Always allow" before it saves the key, so this new connection can be early.
                    Log.i(BYD_VEHICLE_TAG, "probe connection not approved yet; retrying once")
                    Thread.sleep(ADB_KEY_SAVE_WAIT_MILLIS)
                    candidate = backend.probe(app, persist = false)
                }
                val candidateCapabilities = candidate.capabilities
                when {
                    candidate.access == BydAdbAccess.State.NOT_APPROVED -> VehicleProbeAttempt(
                        outcome = candidate,
                        allowedOnlyOnce = true,
                    )
                    candidateCapabilities == null -> VehicleProbeAttempt(candidate)
                    else -> {
                        // Invalidation must guard persistence/publication, not only the UI callback.
                        val replacement = synchronized(vehicleOperationLock) {
                            if (generation != vehicleProbeGeneration ||
                                BydOutputSettings.legacyVehicleProbe(app) != expectedLegacyMode) null
                            else BydVehicleFieldStore.replaceAutomatically(
                                app,
                                expectedSnapshot,
                                candidateCapabilities,
                            )
                        } ?: return@runCatching VehicleProbeAttempt(
                            outcome = BydVehicleProbeOutcome(candidate.access),
                            snapshotChanged = true,
                        )
                        when {
                            replacement.saved -> VehicleProbeAttempt(candidate)
                            replacement.snapshotChanged -> VehicleProbeAttempt(
                                outcome = candidate,
                                snapshotChanged = true,
                            )
                            else -> VehicleProbeAttempt(
                                outcome = BydVehicleProbeOutcome(candidate.access),
                                heldCandidate = candidateCapabilities,
                                lostFields = replacement.lostFields,
                            )
                        }
                    }
                }
            }
        }.getOrElse { error ->
            VehicleProbeAttempt(
                BydVehicleProbeOutcome(
                    BydAdbAccess.State.READY,
                    error = error.message ?: error.javaClass.simpleName,
                ),
            )
        }
        runOnUiThread {
            val current = generation == vehicleProbeGeneration
            if (current) {
                vehicleProbeAuthorizationInProgress = false
                vehicleProbeInProgress = false
            }
            if (!current || isFinishing || isDestroyed) return@runOnUiThread
            pendingVehicleReplacement = attempt.heldCandidate
            pendingVehicleReplacementExpected = expectedSnapshot
            pendingVehicleLostFields = attempt.lostFields
            vehicleProbeOutcome = when {
                attempt.allowedOnlyOnce -> attempt.outcome.copy(
                    error = getString(R.string.vehicle_probe_allowed_once),
                )
                attempt.snapshotChanged -> attempt.outcome.copy(
                    capabilities = null,
                    error = getString(R.string.vehicle_probe_snapshot_changed),
                )
                else -> attempt.outcome
            }
            adbAccessState = attempt.outcome.access
            val activatedLegacyMode = activateLegacyModeOnSuccess &&
                vehicleProbeOutcome?.capabilities != null
            if (activatedLegacyMode) {
                BydOutputSettings.setLegacyVehicleProbe(this, true)
            }
            if (vehicleProbeOutcome?.capabilities != null) automaticVehicleValidationStarted = true
            Log.i(
                BYD_VEHICLE_TAG,
                "user vehicle probe access=${attempt.outcome.access} " +
                    "saved=${vehicleProbeOutcome?.capabilities != null} " +
                    "lost=${attempt.lostFields.joinToString()} " +
                    "error=${vehicleProbeOutcome?.error ?: "none"}",
            )
            render()
            if (activatedLegacyMode && vehicleDataSwitchesOn()) reconnectForVehicleSetting()
            runPendingAutomaticVehicleValidation()
        }
    }
}

/**
 * After the first saved probe, validation is automatic and never asks for authorization. ADB
 * transport failure keeps the saved snapshot; only two complete READY-but-unreadable checks
 * trigger one automatic field re-probe.
 */
internal fun DiPlayActivity.validateSavedVehicleConfigurationAutomatically() {
    if (!BydOutputSettings.legacyVehicleProbe(this)) return
    val saved = BydVehicleFieldStore.load(applicationContext) ?: return
    if (adbSwitchChangePending || vehicleAdbWorkInProgress()) {
        automaticVehicleValidationPending = true
        return
    }
    if (automaticVehicleValidationInProgress) {
        // A request during a run, such as a switch just turned on, runs once this one ends.
        automaticVehicleValidationPending = true
        return
    }
    if (automaticVehicleValidationStarted) return
    automaticVehicleValidationStarted = true
    automaticVehicleValidationInProgress = true
    val generation = ++vehicleValidationGeneration
    Log.i(BYD_VEHICLE_TAG, "automatic vehicle validation starting savedFirmware=${saved.firmwareKey}")
    if (page == "settings" && bydVehicleAdvancedExpanded) render()
    val backend = BydVehicleSettingsBackendProvider.current
    backend.execute("diplay-byd13-auto-validate") {
        val app = applicationContext
        val validation = runCatching {
            var status = backend.check(app, mayAsk = false)
            var outcome: BydVehicleProbeOutcome? = null
            var heldCandidate: BydVehicleCapabilities? = null
            var lostFields: Set<BydVehicleField> = emptySet()
            var snapshotChanged = false
            var readable = status.state == BydAdbAccess.State.READY && enabledVehicleDataReadable(saved, status)
            if (status.state == BydAdbAccess.State.READY && !enabledVehicleDataReadable(saved, status)) {
                Log.w(BYD_VEHICLE_TAG, "saved vehicle fields unreadable; validating once more")
                try {
                    Thread.sleep(VEHICLE_VALIDATION_RETRY_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                // A cancelled validation reads nothing more alongside the operation that replaced it.
                if (generation != vehicleValidationGeneration) {
                    return@runCatching VehicleValidationAttempt(
                        status = status,
                        snapshotChanged = true,
                    )
                }
                status = backend.check(app, mayAsk = false)
                readable = status.state == BydAdbAccess.State.READY && enabledVehicleDataReadable(saved, status)
                if (status.state == BydAdbAccess.State.READY && !readable) {
                    if (generation != vehicleValidationGeneration) {
                        return@runCatching VehicleValidationAttempt(
                            status = status,
                            snapshotChanged = true,
                        )
                    }
                    Log.w(BYD_VEHICLE_TAG, "saved vehicle fields still unreadable; automatic re-probe starting")
                    val candidate = backend.probe(app, persist = false)
                    if (generation != vehicleValidationGeneration) {
                        return@runCatching VehicleValidationAttempt(
                            status = status,
                            snapshotChanged = true,
                        )
                    }
                    outcome = candidate
                    candidate.capabilities?.let { next ->
                        val replacement = synchronized(vehicleOperationLock) {
                            if (generation != vehicleValidationGeneration) null
                            else BydVehicleFieldStore.replaceAutomatically(app, saved, next)
                        } ?: return@runCatching VehicleValidationAttempt(
                            status = status,
                            snapshotChanged = true,
                        )
                        when {
                            replacement.saved -> Unit
                            replacement.snapshotChanged -> {
                                snapshotChanged = true
                                outcome = null
                            }
                            else -> {
                                heldCandidate = next
                                lostFields = replacement.lostFields
                                outcome = BydVehicleProbeOutcome(candidate.access)
                            }
                        }
                    }
                }
            }
            VehicleValidationAttempt(
                status = status,
                outcome = outcome,
                heldCandidate = heldCandidate,
                lostFields = lostFields,
                snapshotChanged = snapshotChanged,
                savedFieldsReadable = readable,
            )
        }
        runOnUiThread {
            val current = generation == vehicleValidationGeneration
            if (current) automaticVehicleValidationInProgress = false
            if (!current || isFinishing || isDestroyed) return@runOnUiThread
            adbCheckFailed = validation.isFailure
            validation.exceptionOrNull()?.let { Log.w(BYD_VEHICLE_TAG, "automatic vehicle validation failed", it) }
            validation.getOrNull()?.let { result ->
                adbAccessState = result.outcome?.access ?: result.status.state
                when {
                    result.snapshotChanged -> Unit
                    result.savedFieldsReadable && result.outcome == null -> {
                        // An open offer to replace stays: this check may not have read its lost fields.
                        vehicleProbeOutcome = null
                    }
                    result.lostFields.isNotEmpty() -> {
                        vehicleProbeOutcome = result.outcome
                        pendingVehicleReplacement = result.heldCandidate
                        pendingVehicleReplacementExpected = saved
                        pendingVehicleLostFields = result.lostFields
                    }
                    result.outcome != null -> {
                        vehicleProbeOutcome = result.outcome
                        pendingVehicleReplacement = null
                        pendingVehicleLostFields = emptySet()
                    }
                }
                Log.i(
                    BYD_VEHICLE_TAG,
                    "automatic vehicle validation access=${adbAccessState} " +
                        "reprobed=${result.outcome != null} " +
                        "saved=${result.outcome?.capabilities != null && result.lostFields.isEmpty()} " +
                        "lost=${result.lostFields.joinToString()} " +
                        "snapshotChanged=${result.snapshotChanged} " +
                        "error=${result.outcome?.error ?: "none"}",
                )
            }
            if (page == "settings" && bydVehicleAdvancedExpanded) {
                render()
            }
            runPendingAutomaticVehicleValidation()
        }
    }
}

internal fun DiPlayActivity.scheduleAutomaticVehicleValidationInternal() {
    if (!BydOutputSettings.legacyVehicleProbe(this)) {
        automaticVehicleValidationPending = false
        handler.removeCallbacks(automaticVehicleValidation)
        return
    }
    automaticVehicleValidationStarted = false
    automaticVehicleValidationPending = true
    handler.removeCallbacks(automaticVehicleValidation)
    handler.post(automaticVehicleValidation)
}

internal fun DiPlayActivity.cancelAutomaticVehicleValidationForUserOperationInternal(
    resumeAfter: Boolean,
): BydVehicleCapabilities? = synchronized(vehicleOperationLock) {
    handler.removeCallbacks(automaticVehicleValidation)
    automaticVehicleValidationPending = resumeAfter
    if (resumeAfter) automaticVehicleValidationStarted = false
    vehicleValidationGeneration++
    automaticVehicleValidationInProgress = false
    BydVehicleFieldStore.load(applicationContext)
}

internal fun DiPlayActivity.runPendingAutomaticVehicleValidationInternal() {
    if (!automaticVehicleValidationPending || adbSwitchChangePending ||
        vehicleAdbWorkInProgress() || automaticVehicleValidationInProgress) return
    handler.removeCallbacks(automaticVehicleValidation)
    handler.post(automaticVehicleValidation)
}

/** Whether [status] has every reading an enabled switch needs; null [capabilities] is default mode. */
internal fun DiPlayActivity.enabledVehicleDataReadable(
    capabilities: BydVehicleCapabilities?,
    status: BydAdbAccess.Status,
): Boolean {
    if (BydOutputSettings.batteryToIphone(this) && capabilities?.batterySupported != false &&
        (status.batteryPercent == null || status.rangeKm == null)) return false
    if (BydOutputSettings.wheelSpeedToIphone(this) && capabilities?.motionSupported != false &&
        (status.speedKmh == null || status.gear == null)) return false
    if (BydOutputSettings.videoWhileParked(this) && capabilities?.gearSupported != false && status.gear == null) return false
    return true
}

internal fun DiPlayActivity.adbLinkStatusText(state: BydAdbAccess.State): String = when (state) {
    BydAdbAccess.State.READY -> getString(R.string.adb_access_ready)
    BydAdbAccess.State.NOT_APPROVED -> getString(R.string.adb_enabled_not_approved)
    BydAdbAccess.State.ADB_OFF -> getString(R.string.adb_off)
    BydAdbAccess.State.PAIRING_ONLY -> getString(R.string.adb_pairing_only)
}

internal fun DiPlayActivity.gearLetter(value: Int): String = when (value) {
    1 -> "P"
    2 -> "R"
    3 -> "N"
    else -> "D"
}

internal fun DiPlayActivity.reconnectForVehicleSetting() {
    if (CarPlayBackgroundSession.hasSession()) connect(AirPlayPersistence.loadWirelessEnabled(this))
}

internal fun DiPlayActivity.vehicleDataSwitchesOn() = BydOutputSettings.batteryToIphone(this) ||
    BydOutputSettings.wheelSpeedToIphone(this) || BydOutputSettings.videoWhileParked(this)

