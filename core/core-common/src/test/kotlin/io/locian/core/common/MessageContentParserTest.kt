// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 Aman Kumar. All rights reserved.

package io.locian.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageContentParserTest {

    @Test
    fun `stripThinkingBlocks removes standard think block`() {
        val raw = "<think>Internal reasoning about SQLite WAL mode.</think>\nUse WAL mode for fast writes."
        assertEquals("Use WAL mode for fast writes.", MessageContentParser.stripThinkingBlocks(raw))
    }

    @Test
    fun `stripThinkingBlocks removes prefilled think closing tag`() {
        val raw = "Thinking steps without opening tag\n</think>\nFinal concise answer."
        assertEquals("Final concise answer.", MessageContentParser.stripThinkingBlocks(raw))
    }

    @Test
    fun `stripThinkingBlocks removes thought block`() {
        val raw = "<thought>Step 1\nStep 2</thought>Here is the Kotlin snippet."
        assertEquals("Here is the Kotlin snippet.", MessageContentParser.stripThinkingBlocks(raw))
    }

    @Test
    fun `parse preserves plain text when no tags present`() {
        val parsed = MessageContentParser.parse("Plain answer without tags")
        assertNull(parsed.thinking)
        assertEquals("Plain answer without tags", parsed.response)
    }

    @Test
    fun `parse handles gemma channel thought tags and strips empty thinking only responses`() {
        val gemma = "<|channel>thought\nVerifying capital city.\n<channel|>The capital of Japan is Tokyo."
        val parsed = MessageContentParser.parse(gemma)
        assertEquals("Verifying capital city.", parsed.thinking)
        assertEquals("The capital of Japan is Tokyo.", parsed.response)
        assertEquals("The capital of Japan is Tokyo.", MessageContentParser.stripThinkingBlocks(gemma))
        assertEquals("", MessageContentParser.stripThinkingBlocks("<think>incomplete only</think>"))
    }
}
