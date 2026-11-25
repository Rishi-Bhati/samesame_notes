package org.samesame.notes.feature.camera

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LateBindGuardTest {
    @Test fun aProviderArrivingAfterDisposeIsNotBound() {
        val events = ArrayList<String>()
        val guard = LateBindGuard<String> { events += "unbind $it" }
        guard.dispose()
        guard.onReady("p") { events += "bind $it" }
        assertThat(events).isEmpty()
    }

    @Test fun aBoundProviderIsUnboundOnDispose() {
        val events = ArrayList<String>()
        val guard = LateBindGuard<String> { events += "unbind $it" }
        guard.onReady("p") { events += "bind $it" }
        guard.dispose()
        guard.dispose()
        assertThat(events).containsExactly("bind p", "unbind p").inOrder()
    }
}
