package com.neptype.voice.engine

import java.io.File

/**
 * Detects Android CPU performance topology from sysfs cpufreq so GGML unlocks prime/big
 * cores (and pins inference threads to them via sched_setaffinity) while excluding slower
 * secondary/efficiency clusters that stall GGML sync barriers.
 */
object PerfCoreDetector {

    data class CpuTopology(
        val totalCores: Int,
        val perfCores: Int,
        val isAllBigCore: Boolean = false,
        val primeCoreIndices: IntArray = IntArray(0)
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
        val coreFreqs = ArrayList<Pair<Int, Long>>(total)

        for (i in 0 until total) {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            val khz = runCatching {
                if (f.canRead()) f.readText().trim().toLongOrNull() else null
            }.getOrNull()
            if (khz != null && khz > 0L) {
                coreFreqs.add(i to khz)
            }
        }

        if (coreFreqs.size < 2) {
            val fallback = total.coerceIn(1, 4)
            return CpuTopology(totalCores = total, perfCores = fallback)
        }

        val maxFreq = coreFreqs.maxOf { it.second }
        val minFreq = coreFreqs.minOf { it.second }

        val primeCores = if (maxFreq > 0L && minFreq < (maxFreq * 85L) / 100L) {
            val threshold = (maxFreq * 72L) / 100L
            coreFreqs
                .filter { it.second >= threshold }
                .sortedByDescending { it.second }
                .take(6)
                .map { it.first }
        } else {
            emptyList()
        }

        val perfCount = if (primeCores.size >= 2) {
            primeCores.size.coerceIn(2, minOf(6, total))
        } else {
            total.coerceIn(1, 4)
        }

        val isAllBig = (minFreq >= 2_300_000L && total >= 6)
        return CpuTopology(
            totalCores = total,
            perfCores = perfCount,
            isAllBigCore = isAllBig,
            primeCoreIndices = if (primeCores.size >= 2) primeCores.toIntArray() else IntArray(0)
        )
    }
}
