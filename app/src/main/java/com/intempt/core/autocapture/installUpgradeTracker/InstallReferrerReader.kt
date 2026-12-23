package com.intempt.core.autocapture.installUpgradeTracker

import android.content.Context
import android.net.Uri
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The raw install referrer strings. The platform classifies them; the SDK makes no paid or
 * organic decision. Deliberately not a `data class`: its `toString` must not print the values.
 */
internal class InstallReferrer(
    private val playReferrer: String? = null,
    private val clickSeconds: Long = 0,
    private val installBeginSeconds: Long = 0,
    private val metaReferrer: String? = null,
    private val metaClickThrough: Boolean? = null,
    private val metaTimestamp: Long = 0,
) {
    val isEmpty: Boolean get() = playReferrer.isNullOrEmpty() && metaReferrer.isNullOrEmpty()

    val hasMeta: Boolean get() = !metaReferrer.isNullOrEmpty()

    /** The `data` fields of the install event; only what is known. */
    fun toData(): Map<String, Any> {
        val data = mutableMapOf<String, Any>()
        if (!playReferrer.isNullOrEmpty()) data["install_referrer"] = playReferrer
        if (clickSeconds > 0) data["referrer_click_timestamp"] = clickSeconds
        if (installBeginSeconds > 0) data["install_begin_timestamp"] = installBeginSeconds
        if (!metaReferrer.isNullOrEmpty()) data["meta_install_referrer"] = metaReferrer
        metaClickThrough?.let { data["meta_is_click_through"] = it }
        if (metaTimestamp > 0) data["meta_actual_timestamp"] = metaTimestamp
        return data
    }

    /** This Play result plus the Meta fields of [meta]. */
    fun with(meta: InstallReferrer?): InstallReferrer =
        InstallReferrer(
            playReferrer,
            clickSeconds,
            installBeginSeconds,
            meta?.metaReferrer,
            meta?.metaClickThrough,
            meta?.metaTimestamp ?: 0,
        )
}

/** [complete] is false when Play could not answer and a later launch should ask again. */
internal class InstallReferrerResult(val referrer: InstallReferrer, val complete: Boolean)

internal interface InstallReferrerReader {
    suspend fun read(facebookAppId: String?): InstallReferrerResult
}

/** Google Play Install Referrer plus Meta's content providers, each bounded by [TIMEOUT_MS]. */
internal class PlayMetaInstallReferrerReader(private val context: Context) : InstallReferrerReader {
    private val scope = CoroutineScope(Dispatchers.IO)

    override suspend fun read(facebookAppId: String?): InstallReferrerResult {
        // A content query cannot be cancelled, so it runs on its own and is only awaited.
        val meta = scope.async { queryMeta(facebookAppId) }
        val play = readPlay()
        return InstallReferrerResult(play.referrer.with(withTimeoutOrNull(TIMEOUT_MS) { meta.await() }), play.complete)
    }

    // Play Store variants throw what they like, and every failure means "ask again later".
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun readPlay(): InstallReferrerResult {
        var client: InstallReferrerClient? = null
        return try {
            val connected = InstallReferrerClient.newBuilder(context).build().also { client = it }
            withTimeoutOrNull(TIMEOUT_MS) { connect(connected) } ?: unavailable()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            unavailable()
        } finally {
            runCatching { client?.endConnection() }
        }
    }

    private suspend fun connect(client: InstallReferrerClient): InstallReferrerResult =
        suspendCancellableCoroutine { continuation ->
            client.startConnection(
                object : InstallReferrerStateListener {
                    override fun onInstallReferrerSetupFinished(responseCode: Int) {
                        if (continuation.isActive) continuation.resume(answer(client, responseCode))
                    }

                    override fun onInstallReferrerServiceDisconnected() {
                        if (continuation.isActive) continuation.resume(unavailable())
                    }
                },
            )
        }

    private fun answer(
        client: InstallReferrerClient,
        responseCode: Int,
    ): InstallReferrerResult =
        when (responseCode) {
            InstallReferrerClient.InstallReferrerResponse.OK ->
                runCatching {
                    val details = client.installReferrer
                    InstallReferrerResult(
                        InstallReferrer(
                            playReferrer = details.installReferrer,
                            clickSeconds = details.referrerClickTimestampSeconds,
                            installBeginSeconds = details.installBeginTimestampSeconds,
                        ),
                        true,
                    )
                }.getOrElse { unavailable() }
            InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE,
            InstallReferrerClient.InstallReferrerResponse.SERVICE_DISCONNECTED,
            -> unavailable()
            else -> InstallReferrerResult(InstallReferrer(), true)
        }

    private fun unavailable() = InstallReferrerResult(InstallReferrer(), false)

    /** The first Meta app that has a referrer for [facebookAppId]; null when none does. */
    fun queryMeta(facebookAppId: String?): InstallReferrer? {
        if (facebookAppId == null || !facebookAppId.matches(APP_ID)) return null
        return META_AUTHORITIES.firstNotNullOfOrNull { queryProvider(it, facebookAppId) }
    }

    private fun queryProvider(
        authority: String,
        facebookAppId: String,
    ): InstallReferrer? =
        runCatching {
            context.contentResolver
                .query(Uri.parse("content://$authority/$facebookAppId"), META_COLUMNS, null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val referrer = cursor.getColumnIndex(META_COLUMNS[0])
                    val clickThrough = cursor.getColumnIndex(META_COLUMNS[1])
                    val timestamp = cursor.getColumnIndex(META_COLUMNS[2])
                    val value = if (referrer < 0) null else cursor.getString(referrer)
                    if (value.isNullOrEmpty()) return@use null
                    InstallReferrer(
                        metaReferrer = value,
                        metaClickThrough = if (clickThrough < 0) null else cursor.getInt(clickThrough) != 0,
                        metaTimestamp = if (timestamp < 0) 0 else cursor.getLong(timestamp),
                    )
                }
        }.getOrNull()

    private companion object {
        const val TIMEOUT_MS = 3_000L
        val APP_ID = Regex("[0-9]+")
        val META_COLUMNS = arrayOf("install_referrer", "is_ct", "actual_timestamp")
        val META_AUTHORITIES =
            listOf(
                "com.facebook.katana.provider.InstallReferrerProvider",
                "com.instagram.contentprovider.InstallReferrerProvider",
                "com.facebook.lite.provider.InstallReferrerProvider",
            )
    }
}
