package com.bluechat.data.db

import kotlin.test.Test
import kotlin.test.assertEquals

class CapabilityColumnTest {

    @Test
    fun `round trips a set - sorted`() {
        val column = CapabilityColumn.encode(setOf("interaction.vote", "conversations"))
        assertEquals("conversations,interaction.vote", column)
        assertEquals(setOf("conversations", "interaction.vote"), CapabilityColumn.decode(column))
    }

    @Test
    fun `none is an empty string - and a missing column is none`() {
        assertEquals("", CapabilityColumn.encode(emptySet()))
        assertEquals(emptySet(), CapabilityColumn.decode(""))
        assertEquals(emptySet(), CapabilityColumn.decode(null))
    }

    @Test
    fun `names from the air that would break the encoding are dropped`() {
        assertEquals("ok", CapabilityColumn.encode(setOf("ok", "a,b", " ", "")))
    }
}
