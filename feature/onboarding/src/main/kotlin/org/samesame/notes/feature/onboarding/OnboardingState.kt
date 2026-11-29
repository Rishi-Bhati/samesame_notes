package org.samesame.notes.feature.onboarding

/** Steps of the first-run flow (desktop-ux.md 5.10). Every step can be skipped. */
enum class OnboardingStep { Welcome, BringNotes, DesktopExtras, Done }

/** Result of importing phone exports or note files during onboarding. */
data class OnboardingImportStatus(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val imported: Int = 0,
    val failed: Int = 0,
    val error: String? = null,
)

/**
 * Pure state machine for the first-run onboarding flow (desktop-ux.md 5.10).
 * Persists completion via [OnboardingStore] so a fresh data dir shows it once.
 */
class OnboardingStateMachine(
    private val store: OnboardingStore,
    val syncAvailable: Boolean = false,
) {
    var step: OnboardingStep = if (store.isCompleted()) OnboardingStep.Done else OnboardingStep.Welcome
        private set

    var importStatus: OnboardingImportStatus = OnboardingImportStatus()
        private set

    fun next() {
        step = when (step) {
            OnboardingStep.Welcome -> OnboardingStep.BringNotes
            OnboardingStep.BringNotes -> OnboardingStep.DesktopExtras
            OnboardingStep.DesktopExtras -> finish()
            OnboardingStep.Done -> OnboardingStep.Done
        }
    }

    fun back() {
        step = when (step) {
            OnboardingStep.Welcome, OnboardingStep.Done -> step
            OnboardingStep.BringNotes -> OnboardingStep.Welcome
            OnboardingStep.DesktopExtras -> OnboardingStep.BringNotes
        }
    }

    fun startFresh() {
        step = OnboardingStep.DesktopExtras
    }

    fun skip(): OnboardingStep = finish().also { step = it }

    fun updateImport(status: OnboardingImportStatus) {
        importStatus = status
    }

    fun completeImportAndContinue() {
        if (!importStatus.running && step == OnboardingStep.BringNotes) {
            step = OnboardingStep.DesktopExtras
        }
    }

    private fun finish(): OnboardingStep {
        store.markCompleted()
        return OnboardingStep.Done
    }
}

/** Persists whether first-run onboarding has finished (and whether the one-time Ctrl+K tip was dismissed). */
interface OnboardingStore {
    fun isCompleted(): Boolean
    fun markCompleted()
    fun isPaletteTipDismissed(): Boolean
    fun dismissPaletteTip()
}

class InMemoryOnboardingStore(
    private var completed: Boolean = false,
    private var tipDismissed: Boolean = false,
) : OnboardingStore {
    override fun isCompleted(): Boolean = completed
    override fun markCompleted() { completed = true }
    override fun isPaletteTipDismissed(): Boolean = tipDismissed
    override fun dismissPaletteTip() { tipDismissed = true }
}
