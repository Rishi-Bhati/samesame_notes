package org.samesame.notes.feature.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateMachineTest {
    @Test fun `fresh store starts at Welcome and advances through steps`() {
        val store = InMemoryOnboardingStore()
        val sm = OnboardingStateMachine(store)
        assertEquals(OnboardingStep.Welcome, sm.step)
        sm.next()
        assertEquals(OnboardingStep.BringNotes, sm.step)
        sm.startFresh()
        assertEquals(OnboardingStep.DesktopExtras, sm.step)
        sm.back()
        assertEquals(OnboardingStep.BringNotes, sm.step)
        sm.next()
        assertEquals(OnboardingStep.DesktopExtras, sm.step)
        sm.next()
        assertEquals(OnboardingStep.Done, sm.step)
        assertTrue(store.isCompleted())
    }

    @Test fun `skip marks completed from any step`() {
        val store = InMemoryOnboardingStore()
        val sm = OnboardingStateMachine(store)
        assertFalse(store.isCompleted())
        assertEquals(OnboardingStep.Done, sm.skip())
        assertEquals(OnboardingStep.Done, sm.step)
        assertTrue(store.isCompleted())
    }

    @Test fun `already completed store starts at Done`() {
        val store = InMemoryOnboardingStore(completed = true)
        val sm = OnboardingStateMachine(store)
        assertEquals(OnboardingStep.Done, sm.step)
    }

    @Test fun `import progress blocks continue while running`() {
        val sm = OnboardingStateMachine(InMemoryOnboardingStore())
        sm.next()
        sm.updateImport(OnboardingImportStatus(running = true, done = 1, total = 3))
        sm.completeImportAndContinue()
        assertEquals(OnboardingStep.BringNotes, sm.step)
        sm.updateImport(OnboardingImportStatus(running = false, done = 3, total = 3, imported = 3))
        sm.completeImportAndContinue()
        assertEquals(OnboardingStep.DesktopExtras, sm.step)
    }
}
