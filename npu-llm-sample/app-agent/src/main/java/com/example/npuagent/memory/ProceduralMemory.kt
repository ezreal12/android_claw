package com.example.npuagent.memory

import com.example.npullmengine.AppLogger as Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Procedure(
    val name: String,
    val steps: List<String> = emptyList(),
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastFailureReason: String? = null,
    val learnedFix: String? = null,
    val confidence: Float = 0.5f
)

class ProceduralMemory(private val baseDir: File) {
    private val procDir = File(baseDir, "procedural").also { it.mkdirs() }
    private val procFile = File(procDir, "procedures.json")

    companion object {
        private const val TAG = "ProceduralMemory"
    }

    init {
        if (!procFile.exists()) procFile.writeText("[]")
    }

    private fun loadAll(): MutableList<Procedure> {
        return try {
            val arr = JSONArray(procFile.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val steps = mutableListOf<String>()
                val stepsArr = obj.optJSONArray("steps")
                if (stepsArr != null) {
                    for (j in 0 until stepsArr.length()) steps.add(stepsArr.getString(j))
                }
                Procedure(
                    name = obj.getString("name"),
                    steps = steps,
                    successCount = obj.optInt("success_count", 0),
                    failureCount = obj.optInt("failure_count", 0),
                    lastFailureReason = obj.optString("last_failure_reason", null),
                    learnedFix = obj.optString("learned_fix", null),
                    confidence = obj.optDouble("confidence", 0.5).toFloat()
                )
            }.toMutableList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load procedures", e)
            mutableListOf()
        }
    }

    private fun saveAll(procs: List<Procedure>) {
        val arr = JSONArray()
        procs.forEach { p ->
            arr.put(JSONObject().apply {
                put("name", p.name)
                put("steps", JSONArray(p.steps))
                put("success_count", p.successCount)
                put("failure_count", p.failureCount)
                put("last_failure_reason", p.lastFailureReason ?: "")
                put("learned_fix", p.learnedFix ?: "")
                put("confidence", p.confidence.toDouble())
            })
        }
        procFile.writeText(arr.toString(2))
    }

    fun getProcedure(name: String): Procedure? = loadAll().find { it.name == name }

    fun saveProcedure(procedure: Procedure) {
        val procs = loadAll()
        val idx = procs.indexOfFirst { it.name == procedure.name }
        if (idx >= 0) procs[idx] = procedure else procs.add(procedure)
        saveAll(procs)
        Log.d(TAG, "Procedure saved: ${procedure.name}")
    }

    fun recordSuccess(name: String) {
        val procs = loadAll()
        val idx = procs.indexOfFirst { it.name == name }
        if (idx >= 0) {
            val p = procs[idx]
            procs[idx] = p.copy(
                successCount = p.successCount + 1,
                confidence = ((p.successCount + 1).toFloat() / (p.successCount + p.failureCount + 1)).coerceIn(0f, 1f)
            )
            saveAll(procs)
            Log.d(TAG, "Success recorded: $name")
        }
    }

    fun recordFailure(name: String, reason: String) {
        val procs = loadAll()
        val idx = procs.indexOfFirst { it.name == name }
        if (idx >= 0) {
            val p = procs[idx]
            procs[idx] = p.copy(
                failureCount = p.failureCount + 1,
                lastFailureReason = reason,
                confidence = (p.successCount.toFloat() / (p.successCount + p.failureCount + 1)).coerceIn(0f, 1f)
            )
            saveAll(procs)
            Log.w(TAG, "Failure recorded: $name - $reason")
        }
    }

    fun getFrequentProcedures(limit: Int = 5): List<Procedure> {
        return loadAll().sortedByDescending { it.successCount + it.failureCount }.take(limit)
    }
}
