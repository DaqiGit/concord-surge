package io.concordsurge.core.runtime

import io.concordsurge.core.config.ProfileStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileDeletionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var store: ProfileStore
    private lateinit var active: String

    @Before
    fun setUp() {
        store = ProfileStore(folder.newFolder())
        active = store.createProfile("mine", "mode: direct\n", activate = true).id
    }

    @Test
    fun theFallbackRunsBeforeAnythingIsDeleted() = runTest {
        val applied = mutableListOf<String>()
        val result = ProfileDeletion(store) { profile, _ ->
            assertEquals("still active while applying", active, store.activeProfile().id)
            assertEquals("mode: direct\n", store.readYaml(active))
            applied += profile.id
            emptyList()
        }.delete(active)
        assertTrue(result.ok)
        assertEquals(listOf("default"), applied)
        assertEquals("default", store.activeProfile().id)
        assertEquals(1, store.listProfiles().second.size)
    }

    @Test
    fun aFallbackThatDoesNotLoadLeavesEverythingInPlace() = runTest {
        val error = runCatching {
            ProfileDeletion(store) { _, _ -> error("bad config") }.delete(active)
        }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("bad config"))
        assertEquals(active, store.activeProfile().id)
        assertEquals("mode: direct\n", store.readYaml(active))
    }

    @Test
    fun anInactiveProfileIsDeletedWithoutTouchingTheCore() = runTest {
        ProfileDeletion(store) { _, _ -> error("must not be called") }.delete("default")
        assertEquals(listOf(active), store.listProfiles().second.map { it.id })
    }

    @Test
    fun theLastProfileStays() = runTest {
        store.delete("default")
        assertTrue(runCatching { ProfileDeletion(store) { _, _ -> emptyList() }.delete(active) }.isFailure)
        assertEquals(active, store.activeProfile().id)
    }
}
