package org.samesame.notes.desktop.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.samesame.notes.core.designsystem.component.AppPillButton
import org.samesame.notes.core.designsystem.icon.AppIcons
import org.samesame.notes.core.designsystem.theme.LocalChromeTokens
import org.samesame.notes.core.designsystem.theme.SameSameTheme
import org.samesame.notes.desktop.strings.LocalStrings
import org.samesame.notes.desktop.strings.Res
import org.samesame.notes.feature.onboarding.OnboardingStateMachine
import org.samesame.notes.feature.onboarding.OnboardingStep
import org.samesame.notes.platform.api.ChromeDensityChoice
import org.samesame.notes.platform.api.DesktopSettings
import org.samesame.notes.platform.api.HotkeyAvailability
import org.samesame.notes.platform.api.OpenNotesIn

/**
 * First-run onboarding flow (`desktop-ux.md` 5.10) backed by `feature:onboarding`'s [OnboardingStateMachine].
 * Runs once when a fresh data directory is created; every step can be skipped.
 */
@Composable
fun OnboardingWindowContent(
    machine: OnboardingStateMachine,
    desktopSettings: DesktopSettings,
    hotkeyAvailability: HotkeyAvailability,
    onUpdateDesktop: ((DesktopSettings) -> DesktopSettings) -> Unit,
    onChooseFiles: () -> Unit,
    onChooseFolder: () -> Unit,
    onDone: () -> Unit,
    dropOverlay: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val colors = SameSameTheme.colors
    val tokens = LocalChromeTokens.current

    Box(modifier.fillMaxSize().background(colors.background).padding(28.dp)) {
        Column(Modifier.fillMaxSize().widthIn(max = 560.dp).align(Alignment.Center)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    s.string(Res.string.desktop_onboarding_skip),
                    color = colors.textSecondary,
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = tokens.buttonText)),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable {
                        machine.skip()
                        onDone()
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (machine.step) {
                    OnboardingStep.Welcome -> {
                        Icon(AppIcons.Notes, contentDescription = null, tint = colors.accent, modifier = Modifier.size(56.dp))
                        Spacer(Modifier.height(16.dp))
                        Text(
                            s.string(Res.string.desktop_onboarding_title),
                            color = colors.textPrimary,
                            style = LocalTextStyle.current.merge(TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold)),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            s.string(Res.string.desktop_onboarding_subtitle),
                            color = colors.textSecondary,
                            style = LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp)),
                            textAlign = TextAlign.Center,
                        )
                    }

                    OnboardingStep.BringNotes -> {
                        Text(
                            s.string(Res.string.desktop_onboarding_bring_title),
                            color = colors.textPrimary,
                            style = LocalTextStyle.current.merge(TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold)),
                        )
                        Spacer(Modifier.height(14.dp))
                        SettingsGroupCard {
                            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(s.string(Res.string.desktop_onboarding_from_file), color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                                Text(s.string(Res.string.desktop_onboarding_from_file_hint), color = colors.textSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    AppPillButton(s.string(Res.string.desktop_onboarding_choose_files), onChooseFiles, Modifier.weight(1f))
                                    AppPillButton(s.string(Res.string.desktop_onboarding_choose_folder), onChooseFolder, Modifier.weight(1f))
                                }
                                val st = machine.importStatus
                                if (st.running) {
                                    Text("${st.done}/${st.total}…", color = colors.accent)
                                } else if (st.imported > 0 || st.failed > 0 || st.error != null) {
                                    Text(
                                        st.error ?: s.plural(Res.plurals.feature_settings_result_imported, st.imported, st.imported),
                                        color = if (st.error != null) colors.textSecondary else colors.accent,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        AppPillButton(
                            s.string(Res.string.desktop_onboarding_start_fresh),
                            onClick = { machine.startFresh() },
                            modifier = Modifier.width(200.dp),
                        )
                    }

                    OnboardingStep.DesktopExtras -> {
                        Text(
                            s.string(Res.string.desktop_onboarding_extras_title),
                            color = colors.textPrimary,
                            style = LocalTextStyle.current.merge(TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold)),
                        )
                        Spacer(Modifier.height(14.dp))
                        SettingsGroupCard {
                            SettingsDropdownRow(
                                title = s.string(Res.string.desktop_settings_density),
                                currentLabel = if (desktopSettings.chromeDensity == ChromeDensityChoice.Compact) {
                                    s.string(Res.string.desktop_settings_density_compact)
                                } else {
                                    s.string(Res.string.desktop_settings_density_comfortable)
                                },
                                choices = listOf(
                                    ChromeDensityChoice.Compact to s.string(Res.string.desktop_settings_density_compact),
                                    ChromeDensityChoice.Comfortable to s.string(Res.string.desktop_settings_density_comfortable),
                                ),
                                selected = desktopSettings.chromeDensity,
                                onSelect = { v -> onUpdateDesktop { it.copy(chromeDensity = v) } },
                            )
                            SettingsRowDivider()
                            SettingsDropdownRow(
                                title = s.string(Res.string.desktop_settings_open_notes_in),
                                currentLabel = if (desktopSettings.openNotesIn == OpenNotesIn.NotePane) {
                                    s.string(Res.string.desktop_settings_open_notes_pane)
                                } else {
                                    s.string(Res.string.desktop_settings_open_notes_window)
                                },
                                choices = listOf(
                                    OpenNotesIn.NotePane to s.string(Res.string.desktop_settings_open_notes_pane),
                                    OpenNotesIn.NewWindow to s.string(Res.string.desktop_settings_open_notes_window),
                                ),
                                selected = desktopSettings.openNotesIn,
                                onSelect = { v -> onUpdateDesktop { it.copy(openNotesIn = v) } },
                            )
                            SettingsRowDivider()
                            when (hotkeyAvailability) {
                                HotkeyAvailability.Available -> SettingsRow(
                                    s.string(Res.string.desktop_settings_quick_note_hotkey),
                                    checked = desktopSettings.quickNoteHotkey,
                                    onChecked = { v -> onUpdateDesktop { it.copy(quickNoteHotkey = v) } },
                                )
                                is HotkeyAvailability.Unsupported -> SettingsRow(
                                    s.string(Res.string.desktop_settings_quick_note_hotkey),
                                    summary = "${s.string(Res.string.desktop_settings_quick_note_hotkey_wayland)} (${hotkeyAvailability.reason})",
                                )
                            }
                        }
                    }

                    OnboardingStep.Done -> Unit
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (machine.step != OnboardingStep.Welcome) {
                    AppPillButton(s.string(Res.string.desktop_onboarding_back), { machine.back() }, Modifier.width(120.dp))
                } else {
                    Spacer(Modifier.width(120.dp))
                }
                val primaryLabel = if (machine.step == OnboardingStep.DesktopExtras) {
                    s.string(Res.string.desktop_onboarding_done)
                } else {
                    s.string(Res.string.desktop_onboarding_continue)
                }
                AppPillButton(
                    primaryLabel,
                    onClick = {
                        machine.next()
                        if (machine.step == OnboardingStep.Done) onDone()
                    },
                    modifier = Modifier.width(140.dp),
                )
            }
        }
        dropOverlay()
    }
}
