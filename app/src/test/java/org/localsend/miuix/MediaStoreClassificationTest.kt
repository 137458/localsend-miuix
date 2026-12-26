package org.localsend.miuix

import org.junit.Assert.assertEquals
import org.junit.Test
import org.localsend.miuix.network.MediaStoreCategory
import org.localsend.miuix.network.classifyMediaStoreCategory

class MediaStoreClassificationTest {
    @Test
    fun disabledCategorizationKeepsAllFilesInDownloads() {
        assertEquals(MediaStoreCategory.DOWNLOADS, classifyMediaStoreCategory("image/jpeg", isCategorized = false))
    }

    @Test
    fun categorizedMimeTypesMapToTheirMediaCollections() {
        assertEquals(MediaStoreCategory.IMAGE, classifyMediaStoreCategory("image/png", isCategorized = true))
        assertEquals(MediaStoreCategory.VIDEO, classifyMediaStoreCategory("VIDEO/mp4", isCategorized = true))
        assertEquals(MediaStoreCategory.AUDIO, classifyMediaStoreCategory("audio/mpeg", isCategorized = true))
        assertEquals(MediaStoreCategory.DOWNLOADS, classifyMediaStoreCategory("application/pdf", isCategorized = true))
    }
}
