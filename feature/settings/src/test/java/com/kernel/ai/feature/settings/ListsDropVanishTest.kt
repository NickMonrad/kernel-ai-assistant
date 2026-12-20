package com.kernel.ai.feature.settings

import android.content.Context
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.CheckedStateMutation
import com.kernel.ai.core.memory.lists.ListLifecycle
import com.kernel.ai.core.memory.lists.OrderKey
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.nextcloud.NextcloudSyncAdapter
import com.kernel.ai.core.memory.repository.ListMutationRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2842 S21 sequence: "tape" edited to "tape roll" stays top-level; "string" with sub-item "bow" and
 * ticked "knot" is dragged as a group. After the drop every ACTIVE row must still be rendered.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListsDropVanishTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val dao = mockk<ListItemDao>(relaxed = true)
    private val listNameDao = mockk<ListNameDao>(relaxed = true)
    private val scheduler = mockk<ListNotificationScheduler>(relaxed = true)
    private val listMutations = mockk<ListMutationRepository>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val store = FakePreferencesDataStore()
    private val rows = MutableStateFlow<List<ListItemEntity>>(emptyList())
    private val collector = CoroutineScope(dispatcher)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { dao.observeAll() } returns flowOf(emptyList())
        every { dao.observeByList(1L) } returns rows
        every { listNameDao.observeActiveLists() } returns flowOf(emptyList())
        coEvery { dao.getAllByListUnordered(1L) } answers { rows.value }
        coEvery { dao.getById(any()) } answers { rows.value.firstOrNull { it.id == firstArg<Long>() } }
        coEvery { listMutations.moveItem(any(), any(), any()) } answers {
            val id = firstArg<Long>()
            val parent = secondArg<String?>()
            val key = thirdArg<String>()
            rows.value = rows.value.map {
                if (it.id == id) it.copy(parentItemId = parent, orderKey = OrderKey.canonical(key)) else it
            }
            CheckedStateMutation()
        }
    }

    @AfterEach
    fun tearDown() {
        collector.coroutineContext.cancelChildren()
        Dispatchers.resetMain()
    }

    private val nextcloudAdapter = mockk<NextcloudSyncAdapter>(relaxed = true).apply {
        every { observeListBindings() } returns flowOf(emptyList())
        every { observeAccountConfigured() } returns MutableStateFlow(false)
    }

    private fun row(
        id: Long,
        itemId: String,
        orderKey: String,
        text: String = itemId,
        parentItemId: String? = null,
        checked: Boolean = false,
    ) = ListItemEntity(
        id = id,
        listId = 1L,
        text = text,
        itemId = itemId,
        parentItemId = parentItemId,
        orderKey = orderKey,
        checked = checked,
        lifecycle = ListLifecycle.ACTIVE.name,
    )

    private fun activeRowIds(vm: ListsViewModel): Set<Long> {
        val hierarchy = vm.observeDisplayedHierarchy(1L).value
        return (hierarchy.activeGroups + hierarchy.completedGroups)
            .flatMap { group -> listOf(group.parent.id) + group.children.map { it.id } }
            .toSet()
    }

    @Test
    fun `dragging a parent group with its sub-item keeps every active row projected`() {
        // Persisted order: pegs (completed), string (+ bow, knot ticked), tape roll.
        rows.value = listOf(
            row(1L, "stable-pegs", "0", text = "pegs", checked = true),
            row(2L, "stable-string", "1", text = "string"),
            row(3L, "stable-bow", "0", text = "bow", parentItemId = "stable-string"),
            row(4L, "stable-knot", "1", text = "knot", parentItemId = "stable-string", checked = true),
            row(5L, "stable-tape", "2", text = "tape roll"),
        )
        val vm = ListsViewModel(
            dao,
            listNameDao,
            scheduler,
            context,
            listMutations,
            testListsUiPreferences(dispatcher, store, listNameDao),
            nextcloudAdapter,
        ).apply { ioDispatcher = dispatcher }
        vm.bindItemList(1L)
        vm.enterManualHierarchyEditing()
        collector.launch { vm.observeDisplayedHierarchy(1L).collect {} }
        val visible = vm.observeDisplayedHierarchy(1L).value.activeGroups
        assertEquals(setOf(1L, 2L, 3L, 5L), activeRowIds(vm))

        // Drag "string" (its visible child bow comes with it) to the end of the active list.
        val completeActive = completeEffectiveGroups(rows.value).filterNot { it.parent.checked }
        val placement = requireNotNull(
            (hierarchyPlacementResult(
                completeGroups = completeActive,
                visibleGroups = visible,
                collapsedParentItemIds = emptySet(),
                draggedRowId = 2L,
                target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
            ) as? HierarchyPlacementResult.Placed)?.placement,
        )

        vm.moveItemFromDrag(1L, placement)

        val persistedIds = rows.value.filter { !it.checked }.map { it.id }.toSet()
        assertTrue(5L in activeRowIds(vm), "tape roll vanished after the drop; rows=${rows.value}")
        assertTrue(persistedIds.all { it in activeRowIds(vm) }, "active rows missing: ${persistedIds - activeRowIds(vm)}")
    }
}
