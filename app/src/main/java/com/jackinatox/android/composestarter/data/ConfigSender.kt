package com.jackinatox.android.composestarter.data

import android.content.Context
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

class ConfigSender(context: Context) {
    private val messageClient = Wearable.getMessageClient(context)

    suspend fun sendConfig(nodeId: String, url: String, apiKey: String): Result<Unit> {
        return try {
            val payload = JSONObject().apply {
                put("url", url)
                put("api_key", apiKey)
            }.toString().toByteArray(Charsets.UTF_8)

            messageClient.sendMessage(nodeId, "/config/initialSetup", payload).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
