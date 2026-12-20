package com.neptype.voice.engine

import java.io.File

/**
 * Detects Android big.LITTLE CPU topology from sysfs cpufreq so GGML threads run
 * exclusively on Prime + Performance cores instead of stalling at barriers behind
 * slow efficiency cores.
 */
object PerfCoreDetector {

    data class CpuTopology(
        val totalCores: Int,
        val perfCores: Int
    ) {
        val summary: String
            get() = "$perfCores perf / $totalCores total cores"
    }

    val topology: CpuTopology by lazy { detect() }

    fun resolveThreadCount(userSetting: Int): Int {
        return if (userSetting > 0) userSetting else topology.perfCores
    }

    private fun detect(): CpuTopology {
        val total = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val freqs = ArrayList<Long>(total)

        for (i in 0 until total) {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            val khz = runCatching {
                if (f.canRead()) f.readText().trim().toLongOrNull() else null
            }.getOrNull()
            if (khz != null && khz > 0L) {
                freqs.add(khz)
            }
        }

        if (freqs.size < 2) {
            val fallback = total.coerceIn(1, 4)
            return CpuTopology(totalCores = total, perfCores = fallback)
        }

        val maxFreq = freqs.maxOrNull() ?: 0L
        val minFreq = freqs.minOrNull() ?: 0L

        // Heterogeneous big.LITTLE SoC: exclude slow efficiency cluster (<72% of peak freq)
        val perfCount = if (maxFreq > 0L && minFreq < (maxFreq * 85L) / 100L) {
            val threshold = (maxFreq * 72L) / 100L
            freqs.count { it >= threshold }.coerceIn(2, minOf(6, total))
        } else {
            // Homogeneous CPU: cap at 4-6 to avoid memory-bandwidth saturation
            total.coerceIn(1, 4)
        }

        return CpuTopology(totalCores = total, perfCores = perfCount)
    }
}
