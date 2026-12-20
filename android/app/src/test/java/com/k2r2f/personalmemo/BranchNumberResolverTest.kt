package com.k2r2f.personalmemo

import com.k2r2f.personalmemo.data.sync.BranchNumberResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchNumberResolverTest {

    @Test
    fun allocateBranchNo_createsFirstAvailableBranch() {
        assertEquals("5-1", BranchNumberResolver.allocateBranchNo("5", setOf("5")))
        assertEquals("5-2", BranchNumberResolver.allocateBranchNo("5", setOf("5", "5-1")))
        assertEquals("5-3", BranchNumberResolver.allocateBranchNo("5", setOf("5", "5-1", "5-2")))
    }

    @Test
    fun allocateBranchNo_staysFlatWhenBranchItselfConflicts() {
        // 5-1 がさらに競合しても 5-1-1 ではなくルート 5 基準の 5-2 になること
        assertEquals("5-2", BranchNumberResolver.allocateBranchNo("5-1", setOf("5", "5-1")))
        assertEquals("5-3", BranchNumberResolver.allocateBranchNo("5-2", setOf("5", "5-1", "5-2")))
    }

    @Test
    fun allocateNextSimpleNo_ignoresBranchNumbersAndIncrementsMaxInteger() {
        assertEquals("1", BranchNumberResolver.allocateNextSimpleNo(emptySet()))
        assertEquals("6", BranchNumberResolver.allocateNextSimpleNo(setOf("1", "2", "5", "5-1", "5-2")))
    }

    @Test
    fun appendConflictOriginNote_appendsOnceWithoutDuplication() {
        val first = BranchNumberResolver.appendConflictOriginNote("本文テスト", "5")
        assertEquals("本文テスト\n※競合元番号: 5", first)

        val second = BranchNumberResolver.appendConflictOriginNote(first, "5")
        assertEquals(first, second)

        val emptyBody = BranchNumberResolver.appendConflictOriginNote("", "5")
        assertEquals("※競合元番号: 5", emptyBody)
    }

    @Test
    fun generateMemoId_producesUniquePrefixedIds() {
        val id1 = BranchNumberResolver.generateMemoId(1_700_000_000_000L)
        val id2 = BranchNumberResolver.generateMemoId(1_700_000_000_000L)
        assertTrue(id1.startsWith("memo_"))
        assertTrue(id2.startsWith("memo_"))
        assertNotEquals(id1, id2)
    }
}
