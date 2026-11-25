package org.samesame.notes.feature.composer.session

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

class GuardedTest {
    @Test fun valueIsReturned() = runTest {
        var failed = false
        assertThat(orNullOnFailure({ failed = true }) { 7 }).isEqualTo(7)
        assertThat(failed).isFalse()
    }

    @Test fun failureIsReportedNotThrown() = runTest {
        var failure: Exception? = null
        val r: Int? = orNullOnFailure<Int>({ failure = it }) { throw IOException("container damaged") }
        assertThat(r).isNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    @Test fun cancellationIsRethrown() = runTest {
        val e = runCatching { orNullOnFailure<Int>({}) { throw CancellationException("gone") } }.exceptionOrNull()
        assertThat(e).isInstanceOf(CancellationException::class.java)
    }
}
