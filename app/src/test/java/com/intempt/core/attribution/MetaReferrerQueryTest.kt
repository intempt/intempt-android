package com.intempt.core.attribution

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.intempt.core.autocapture.installUpgradeTracker.PlayMetaInstallReferrerReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** The Meta install referrer content providers (Facebook, Instagram, Facebook Lite). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class MetaReferrerQueryTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val reader = PlayMetaInstallReferrerReader(context)

    private class Provider(private val referrer: String?) : ContentProvider() {
        var queried: Uri? = null

        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queried = uri
            val value = referrer ?: throw SecurityException("denied")
            return MatrixCursor(arrayOf("install_referrer", "is_ct", "actual_timestamp")).apply {
                addRow(arrayOf<Any>(value, 1, 1700000000L))
            }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }

    private fun register(
        authority: String,
        referrer: String?,
    ) = Provider(referrer).also { ShadowContentResolver.registerProviderInternal(authority, it) }

    @Test
    fun `maps the columns and puts the app id in the path`() {
        val provider = register("com.instagram.contentprovider.InstallReferrerProvider", "payload")

        val meta = reader.queryMeta("123")!!.toData()

        assertEquals("payload", meta["meta_install_referrer"])
        assertEquals(true, meta["meta_is_click_through"])
        assertEquals(1700000000L, meta["meta_actual_timestamp"])
        assertEquals("/123", provider.queried?.path)
    }

    @Test
    fun `Facebook wins over Instagram`() {
        register("com.facebook.katana.provider.InstallReferrerProvider", "facebook")
        register("com.instagram.contentprovider.InstallReferrerProvider", "instagram")

        assertEquals("facebook", reader.queryMeta("123")!!.toData()["meta_install_referrer"])
    }

    @Test
    fun `a provider that throws is skipped`() {
        register("com.facebook.katana.provider.InstallReferrerProvider", null)
        register("com.facebook.lite.provider.InstallReferrerProvider", "lite")

        assertEquals("lite", reader.queryMeta("123")!!.toData()["meta_install_referrer"])
    }

    @Test
    fun `no app id, a non-numeric app id or no app installed gives nothing`() {
        val provider = register("com.facebook.katana.provider.InstallReferrerProvider", "facebook")

        assertNull(reader.queryMeta(null))
        assertNull(reader.queryMeta("12/../3"))
        assertNull(provider.queried)
        ShadowContentResolver.reset()
        assertNull(reader.queryMeta("123"))
    }
}
