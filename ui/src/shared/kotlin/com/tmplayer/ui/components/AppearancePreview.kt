package com.tmplayer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tmplayer.data.Accent
import com.tmplayer.data.ThemeChoice
import com.tmplayer.data.pureBlackGround
import com.tmplayer.ui.i18n.LocalStrings
import com.tmplayer.ui.icons.TmIcons
import com.tmplayer.ui.theme.Corner
import com.tmplayer.ui.theme.Tone
import com.tmplayer.ui.theme.TmSchemes
import com.tmplayer.ui.theme.focusRing

/**
 * The Appearance page's live preview: a poster card with name, line, Play CTA and progress bar in
 * the active theme, accent, typeface and contrast, plus an optional live preset swatch strip
 * letting viewers compare System, Light, Dark, Night and Liquid AMOLED side-by-side.
 */
@Composable
fun AppearancePreview(
    modifier: Modifier = Modifier,
    currentTheme: ThemeChoice? = null,
    pureBlack: Boolean = false,
    accent: Accent = Accent.Default,
    onSelectTheme: ((ThemeChoice) -> Unit)? = null,
) {
    val s = LocalStrings.current
    val shape = RoundedCornerShape(Corner.Large)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Tone.surface)
                .border(1.dp, Tone.outline, shape)
                .padding(12.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val scheme = MaterialTheme.colorScheme
            Box(
                Modifier
                    .width(56.dp)
                    .height(84.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.verticalGradient(listOf(scheme.primaryContainer, scheme.tertiaryContainer))),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    s.settingsAppearancePreviewTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Tone.text,
                    maxLines = 1,
                )
                Text(
                    s.settingsAppearancePreviewLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = Tone.muted,
                    maxLines = 1,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Tone.surfaceHigh),
                ) {
                    Box(Modifier.fillMaxWidth(0.4f).height(4.dp).background(Tone.accent))
                }
            }
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(Tone.accent)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(TmIcons.Play, contentDescription = null, tint = Tone.onAccent, modifier = Modifier.size(16.dp))
                Text(s.commonPlay, style = MaterialTheme.typography.labelLarge, color = Tone.onAccent)
            }
        }

        if (currentTheme != null && onSelectTheme != null) {
            val systemDark = isSystemInDarkTheme()
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ThemeChoice.entries.forEach { preset ->
                    val dark = preset.isDark(systemDark)
                    val black = pureBlackGround(preset, pureBlack, systemDark)
                    val night = preset == ThemeChoice.Night
                    val previewScheme = TmSchemes.of(dark, black, accent, night)
                    val isSelected = preset == currentTheme
                    var focused by remember { mutableStateOf(false) }
                    val cardShape = RoundedCornerShape(Corner.Medium)
                    Column(
                        Modifier
                            .width(96.dp)
                            .clip(cardShape)
                            .background(previewScheme.background)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) previewScheme.primary else previewScheme.outlineVariant,
                                shape = cardShape,
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .focusRing(focused, cardShape)
                            .clickable(role = Role.RadioButton) { onSelectTheme(preset) }
                            .semantics { selected = isSelected }
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(28.dp)
                                .clip(RoundedCornerShape(Corner.Small))
                                .background(previewScheme.surfaceContainer)
                                .then(
                                    if (preset == ThemeChoice.LiquidAmoled) {
                                        Modifier.border(1.dp, previewScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(Corner.Small))
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Box(
                                Modifier
                                    .padding(end = 6.dp)
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(previewScheme.primary),
                            )
                        }
                        Text(
                            if (preset == ThemeChoice.LiquidAmoled) s.themeLiquidShort else preset.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = previewScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
