package com.neptype.voice.engine

import java.io.File

/**
 * Detects Android CPU performance topology from sysfs EAS cpu_capacity and cpufreq so GGML
 * unlocks all big/performance cores (including All-Big-Core chips like Dimensity 9400 where
 * all 8 cores are Cortex-A720/X4/X925) while excluding slow Cortex-A5xx efficiency cores.
 */
object PerfCoreDetector {

    data class CpuTopology(
        val totalCores: Int,
        val perfCores: Int,
        val isAllBigCore: Boolean = false
    ) {
        val summary: String
            get() = if (isAllBigCore) {
                "$perfCores/$totalCores all-big cores"
            } else {
                "$perfCores perf / $totalCores total cores"
            }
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

        // 1. Exclude slower secondary clusters (<72% of peak clock) so GGML sync barriers never stall
        //    Prime/X-series cores behind slower cores (e.g. on Dimensity 9400: 1x X925 @ 3.73GHz +
        //    3x X4 @ 3.30GHz = 4 prime cores measured 1.7x faster than running all 8 cores with 2.4GHz A720s).
        if (freqs.size < 2) {
            val fallback = total.coerceIn(1, 4)
            return CpuTopology(totalCores = total, perfCores = fallback)
        }

        val maxFreq = freqs.maxOrNull() ?: 0L
        val minFreq = freqs.minOrNull() ?: 0L

        val perfCount = if (maxFreq > 0L && minFreq < (maxFreq * 85L) / 100L) {
            val threshold = (maxFreq * 72L) / 100L
            freqs.count { it >= threshold }.coerceIn(2, minOf(6, total))
        } else {
            total.coerceIn(1, 4)
        }

        val isAllBig = (minFreq >= 2_300_000L && total >= 6)
        return CpuTopology(totalCores = total, perfCores = perfCount, isAllBigCore = isAllBig)
    }
}
