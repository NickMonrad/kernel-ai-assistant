package com.kernel.ai.debug.stt

import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class SizeRequestTest {
    private val onlyM: (Asr4AllSize) -> Boolean = { it == Asr4AllSize.M }

    @Test
    fun absent_size_leaves_the_active_size_alone() {
        assertEquals(SizeRequest.Unchanged, sizeRequest(null, onlyM))
    }

    @Test
    fun downloaded_size_is_selected() {
        assertEquals(SizeRequest.Select(Asr4AllSize.M), sizeRequest("M", onlyM))
    }

    @Test
    fun size_without_complete_files_is_refused_so_the_active_size_is_not_swept() {
        val request = sizeRequest("L", onlyM)
        assertInstanceOf(SizeRequest.Refuse::class.java, request)
    }

    @Test
    fun unshipped_size_is_refused_even_if_reported_downloaded() {
        val request = sizeRequest("S") { true }
        assertInstanceOf(SizeRequest.Refuse::class.java, request)
    }

    @Test
    fun unknown_size_name_is_refused() {
        val request = sizeRequest("XL", onlyM)
        assertInstanceOf(SizeRequest.Refuse::class.java, request)
    }
}
