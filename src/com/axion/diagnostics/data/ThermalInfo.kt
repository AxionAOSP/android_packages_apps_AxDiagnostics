/*
 * Copyright 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.axion.diagnostics.data

import java.io.File
import java.util.Locale

data class ThermalZone(
    val name: String,
    val type: String,
    val temperatureC: Float,
    val tripPoints: List<TripPoint>
)

data class TripPoint(
    val type: String,
    val temperatureC: Float
)

data class CoolingDevice(
    val name: String,
    val type: String,
    val currentState: Int,
    val maxState: Int
)

data class ThermalSnapshot(
    val zones: List<ThermalZone>,
    val coolingDevices: List<CoolingDevice>,
    val maxTemperature: Float,
    val hottest: String
)

object ThermalCollector {

    fun collect(): ThermalSnapshot {
        var thermalDir = File("/sys/class/thermal/")
        if (!thermalDir.exists() || thermalDir.listFiles()?.isEmpty() == true) {
            thermalDir = File("/sys/devices/virtual/thermal/")
        }
        return collectFrom(thermalDir)
    }

    internal fun collectFrom(thermalDir: File): ThermalSnapshot {
        val zones = mutableListOf<ThermalZone>()

        if (thermalDir.exists()) {
            thermalDir.listFiles()?.filter { it.name.startsWith("thermal_zone") }?.sortedBy {
                it.name.removePrefix("thermal_zone").toIntOrNull() ?: 0
            }?.forEach { zoneDir ->
                val type = readFileText(File(zoneDir, "type"))
                if (isNonTemperatureThermalZone(type)) return@forEach

                val temp = readFileText(File(zoneDir, "temp")).toLongOrNull() ?: 0L
                // Support both millidegrees (standard, e.g. 43000) and degrees (legacy, e.g. 43)
                val tempC = if (kotlin.math.abs(temp) > 200L) temp / 1000f else temp.toFloat()

                val trips = mutableListOf<TripPoint>()
                var tripIdx = 0
                while (true) {
                    val tripTempFile = File(zoneDir, "trip_point_${tripIdx}_temp")
                    val tripTypeFile = File(zoneDir, "trip_point_${tripIdx}_type")
                    if (!tripTempFile.exists()) break
                    val tripTemp = readFileText(tripTempFile).toLongOrNull() ?: 0L
                    val tripType = readFileText(tripTypeFile)
                    val tripTempC = if (kotlin.math.abs(tripTemp) > 200L) tripTemp / 1000f else tripTemp.toFloat()
                    trips.add(TripPoint(tripType, tripTempC))
                    tripIdx++
                    if (tripIdx > 20) break
                }

                zones.add(ThermalZone(zoneDir.name, type, tempC, trips))
            }
        }

        val coolingDevices = mutableListOf<CoolingDevice>()
        thermalDir.listFiles()?.filter { it.name.startsWith("cooling_device") }?.sortedBy {
            it.name.removePrefix("cooling_device").toIntOrNull() ?: 0
        }?.forEach { cdDir ->
            val type = readFileText(File(cdDir, "type"))
            val curState = readFileText(File(cdDir, "cur_state")).toIntOrNull() ?: 0
            val maxState = readFileText(File(cdDir, "max_state")).toIntOrNull() ?: 0
            coolingDevices.add(CoolingDevice(cdDir.name, type, curState, maxState))
        }

        val maxTemp = zones.maxByOrNull { it.temperatureC }
        return ThermalSnapshot(
            zones = zones,
            coolingDevices = coolingDevices,
            maxTemperature = maxTemp?.temperatureC ?: 0f,
            hottest = maxTemp?.type ?: "none"
        )
    }

    private fun readFileText(file: File): String =
        runCatching { file.readText().trim() }.getOrDefault("")
}

// Kernel drivers such as QCOM BCL/PMIC5 and Pixel/Exynos OCP expose current (mA),
// voltage (mV), battery SoC (%), or synthetic mitigation thresholds under
// /sys/class/thermal/. Their readings are not temperatures and can trigger false
// overheating alerts (e.g. pm8150b-ibat-lvl0 reporting 80 mA as 80°C).
internal fun isNonTemperatureThermalZone(type: String): Boolean {
    val normalized = type.trim().lowercase(Locale.US)
    if (normalized.isEmpty()) return true
    if (normalized in NON_TEMPERATURE_EXACT_TYPES) return true

    val tokens = normalized.split(*ZONE_TOKEN_DELIMITERS).filter { it.isNotEmpty() }
    if (tokens.any { it in TEMPERATURE_HINT_TOKENS }) return false
    if ("limits" in tokens && "dcvs" in tokens) return true

    return tokens.any { token ->
        token in NON_TEMPERATURE_TOKENS ||
            NON_TEMPERATURE_TOKEN_PREFIXES.any { token.startsWith(it) }
    }
}

private val ZONE_TOKEN_DELIMITERS = charArrayOf('-', '_', ' ', '/')
private val TEMPERATURE_HINT_TOKENS = setOf("therm", "thermal", "temp", "tsens", "tz")
private val NON_TEMPERATURE_EXACT_TYPES = setOf("soc", "socd", "smpl_gm")
private val NON_TEMPERATURE_TOKENS = setOf("ibat", "vbat", "vph", "bcl", "lbat", "lmh", "ocp")
private val NON_TEMPERATURE_TOKEN_PREFIXES = listOf("vdroop")
