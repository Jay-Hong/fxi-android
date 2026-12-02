package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeManifest
import com.jay.fxi.data.entitlements.purge.TargetDisposition
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NewsCacheRetentionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun N01() = runBlocking {
        val news = checkNotNull(PurgeManifest.byId("file:news_cache"))
        val raw = File("src/androidTest/assets/fixtures/v122/news_cache.json").readBytes()
        for ((index, bytes) in listOf(raw, byteArrayOf(0), null).withIndex()) {
            val file = folder.newFolder("case-$index").resolve("news_cache.json")
            if (bytes != null) file.writeBytes(bytes)
            val modified = file.lastModified()
            for (cause in PurgeCause.entries) {
                assertEquals("N01 retains compatible news for each cause", TargetDisposition.NOT_APPLICABLE,
                    NewsCacheRetention.disposition(news, PurgeScope.USER, cause))
                assertNull("N01 applies only to the exact news ID",
                    NewsCacheRetention.disposition(news.copy(id = "file:another"), PurgeScope.USER, cause))
                assertNull("N01 leaves capability to its owner", NewsCacheRetention.disposition(news, PurgeScope.CAPABILITY, cause))
            }
            assertNull("N01 leaves uninterpretable causes owed", NewsCacheRetention.disposition(news, PurgeScope.USER, null))
            if (bytes == null) assertFalse("N01 keeps absence", file.exists())
            else assertArrayEquals("N01 preserves news bytes", bytes, file.readBytes())
            assertEquals("N01 preserves modification time", modified, file.lastModified())
        }
    }
}
