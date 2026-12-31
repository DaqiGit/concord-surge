package io.concordsurge.ui.requests

import io.concordsurge.shared.model.RequestFilterMode
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestFilterStateTest {

    @Test
    fun longPressExcludesAndResetsActiveModeWhenTargetWasSelected() {
        var state = RequestFilterState(mode = RequestFilterMode.REJECT)
        state = applyFilterLongPress(state, RequestFilterMode.REJECT)
        assertEquals(RequestFilterMode.ALL, state.mode)
        assertEquals(setOf(RequestFilterMode.REJECT), state.excluded)

        // Multiple exclusions can coexist.
        state = applyFilterLongPress(state, RequestFilterMode.DIRECT)
        assertEquals(RequestFilterMode.ALL, state.mode)
        assertEquals(setOf(RequestFilterMode.REJECT, RequestFilterMode.DIRECT), state.excluded)

        // Clicking an excluded pill removes only its exclusion without changing mode.
        state = applyFilterClick(state, RequestFilterMode.PROXY)
        assertEquals(RequestFilterMode.PROXY, state.mode)
        state = applyFilterClick(state, RequestFilterMode.REJECT)
        assertEquals(RequestFilterMode.PROXY, state.mode)
        assertEquals(setOf(RequestFilterMode.DIRECT), state.excluded)

        // Long-pressing an already excluded pill also removes its exclusion.
        state = applyFilterLongPress(state, RequestFilterMode.DIRECT)
        assertEquals(RequestFilterMode.PROXY, state.mode)
        assertEquals(emptySet<RequestFilterMode>(), state.excluded)
    }

    @Test
    fun allCannotBeExcluded() {
        val initial = RequestFilterState(mode = RequestFilterMode.ALL, excluded = setOf(RequestFilterMode.FAILED))
        val after = applyFilterLongPress(initial, RequestFilterMode.ALL)
        assertEquals(initial, after)
    }
}
