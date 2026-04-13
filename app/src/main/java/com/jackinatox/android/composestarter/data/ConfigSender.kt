package com.jackinatox.android.composestarter.data

import android.content.Context
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.AvailabilityException
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await

class ConfigSender(context: Context) {
    private val dataClient = Wearable.getDataClient(context);

    suspend fun sendConfig(url: String, apiKey: String): Result<Unit> {
        return try {
            val available = try {
                GoogleApiAvailability.getInstance()
                    .checkApiAvailability(dataClient)
                    .await()
                true
            } catch (e: AvailabilityException) {
                // API is not available in this device.
                false
            }

            if (!available) return Result.failure(Exception("Wearable Data Layer API not available on this device"));

            val request = PutDataMapRequest.create("/config/initialSetup").setUrgent().apply {
                dataMap.putString("url", url)
                dataMap.putString("api_key", apiKey)
            }.asPutDataRequest();

            dataClient.putDataItem(request).await();
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e);
        }
    }

}