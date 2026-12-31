package com.smartledger

import android.media.ExifInterface
import com.smartledger.ui.theme.atomicReplaceFile
import com.smartledger.ui.theme.computeInSampleSize
import com.smartledger.ui.theme.exifRotationDegrees
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomPhotoStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun smallAndInvalidSizesDoNotLoopOrUpscale() {
        assertEquals(1, computeInSampleSize(64, 64))
        assertEquals(1, computeInSampleSize(2400, 1600))
        assertEquals(1, computeInSampleSize(0, 8000))
        assertEquals(1, computeInSampleSize(8000, -1))
        assertEquals(1, computeInSampleSize(8000, 6000, 0))
        assertEquals(1, computeInSampleSize(8000, 6000, -1))
    }

    @Test fun largePhotosAndThumbnailsAreBoundedBeforeDecoding() {
        assertEquals(2, computeInSampleSize(3024, 4032))
        assertEquals(4, computeInSampleSize(8192, 6144))
        assertEquals(8, computeInSampleSize(12288, 16384))
        assertEquals(16, computeInSampleSize(2400, 1800, 160))
        for (longest in listOf(1, 2399, 2400, 2401, 4800, 4801, 16384, 200000, Int.MAX_VALUE)) {
            val sample = computeInSampleSize(longest, 1)
            assertTrue(sample >= 1 && sample and (sample - 1) == 0)
            assertTrue(longest <= 2400L * sample)
            assertTrue(sample == 1 || longest > 2400L * (sample / 2))
        }
    }

    @Test fun exifRotatesBeforeMirroringLeftToRight() {
        assertEquals(0f to false, exifRotationDegrees(ExifInterface.ORIENTATION_UNDEFINED))
        assertEquals(0f to false, exifRotationDegrees(ExifInterface.ORIENTATION_NORMAL))
        assertEquals(0f to false, exifRotationDegrees(-1))
        assertEquals(0f to true, exifRotationDegrees(ExifInterface.ORIENTATION_FLIP_HORIZONTAL))
        assertEquals(180f to false, exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(180f to true, exifRotationDegrees(ExifInterface.ORIENTATION_FLIP_VERTICAL))
        assertEquals(90f to true, exifRotationDegrees(ExifInterface.ORIENTATION_TRANSPOSE))
        assertEquals(90f to false, exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(270f to true, exifRotationDegrees(ExifInterface.ORIENTATION_TRANSVERSE))
        assertEquals(270f to false, exifRotationDegrees(ExifInterface.ORIENTATION_ROTATE_270))
    }

    @Test fun firstPhotoCreatesParentAndMovesTheWholeFile() {
        val temp = folder.newFile("photo.tmp").apply { writeText("first") }
        val target = File(folder.root, "skins/photo.webp")
        atomicReplaceFile(temp, target)
        assertEquals("first", target.readText())
        assertFalse(temp.exists())
    }

    @Test fun replacementLeavesOnlyTheNewPhoto() {
        val target = folder.newFile("photo.webp").apply { writeText("original") }
        val temp = folder.newFile("photo.tmp").apply { writeText("new") }
        atomicReplaceFile(temp, target)
        assertEquals("new", target.readText())
        assertFalse(temp.exists())
    }

    @Test fun missingOrEmptySourceCannotDestroyAnExistingPhoto() {
        val target = folder.newFile("photo.webp").apply { writeText("original") }
        val temp = File(folder.root, "photo.tmp")
        for (empty in listOf(false, true)) {
            if (empty) temp.createNewFile()
            assertThrows(IOException::class.java) { atomicReplaceFile(temp, target) }
            assertFalse(temp.exists())
            assertEquals("original", target.readText())
        }
    }

    @Test fun failedMoveCleansTheEncodedTemp() {
        val temp = folder.newFile("photo.tmp").apply { writeText("new") }
        val blocked = folder.newFile("skins").apply { writeText("untouched") }
        assertThrows(IOException::class.java) { atomicReplaceFile(temp, File(blocked, "photo.webp")) }
        assertFalse(temp.exists())
        assertEquals("untouched", blocked.readText())
    }

    @Test fun partialEncodeIsNeverPublished() {
        val target = folder.newFile("photo.webp").apply { writeText("original") }
        val temp = File(folder.root, "photo.tmp")
        assertThrows(IOException::class.java) {
            atomicReplaceFile(temp, target) {
                temp.writeText("partial")
                throw IOException("out of space")
            }
        }
        assertFalse(temp.exists())
        assertEquals("original", target.readText())
    }
}
