package com.gencode.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.core.model.AppMode
import com.gencode.app.core.settings.ThemeMode
import com.gencode.app.ui.components.AmoledCard
import com.gencode.app.ui.components.GenCodeLogo
import com.gencode.app.ui.components.GlassSurface
import com.gencode.app.ui.components.glassSource
import com.gencode.app.ui.components.rememberGlassState

/** Görünüm ayarları ve değiştiricileri (AppViewModel'den gelir). */
data class AppearanceSettings(
    val animationsEnabled: Boolean,
    val glassEnabled: Boolean,
    val themeMode: ThemeMode,
    val onThemeModeChange: (ThemeMode) -> Unit,
    val onAnimationsChange: (Boolean) -> Unit,
    val onGlassChange: (Boolean) -> Unit,
)

/**
 * Ayarlar: gruplanmış yuvarlak kartlar (Mod, Tema, Görünüm, Hakkında). Liste cam üst çubuğun altından akar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentMode: AppMode?,
    appearance: AppearanceSettings,
    onModeSelected: (AppMode) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glass = rememberGlassState()
    val density = LocalDensity.current
    var topBarPx by remember { mutableIntStateOf(0) }
    val topBarHeight = with(density) { topBarPx.toDp() }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().glassSource(glass),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topBarHeight + 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionHeader(R.string.settings_mode_header) }
            item {
                AmoledCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.selectableGroup().padding(vertical = 4.dp)) {
                        ModeOption(R.string.mode_server, R.string.mode_server_desc, currentMode == AppMode.SERVER) {
                            onModeSelected(AppMode.SERVER)
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        ModeOption(R.string.mode_client, R.string.mode_client_desc, currentMode == AppMode.CLIENT) {
                            onModeSelected(AppMode.CLIENT)
                        }
                    }
                }
            }
            item {
                Text(
                    text = stringResource(R.string.settings_mode_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }

            item { SectionHeader(R.string.settings_theme_header) }
            item {
                AmoledCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.selectableGroup().padding(vertical = 4.dp)) {
                        ThemeMode.entries.forEachIndexed { index, mode ->
                            if (index > 0) {
                                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            ModeOption(mode.label(), mode.description(), appearance.themeMode == mode) {
                                appearance.onThemeModeChange(mode)
                            }
                        }
                    }
                }
            }

            item { SectionHeader(R.string.settings_appearance_header) }
            item {
                AmoledCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        SwitchRow(
                            title = R.string.settings_animations,
                            body = R.string.settings_animations_desc,
                            checked = appearance.animationsEnabled,
                            onChange = appearance.onAnimationsChange,
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        SwitchRow(
                            title = R.string.settings_glass,
                            body = R.string.settings_glass_desc,
                            checked = appearance.glassEnabled,
                            onChange = appearance.onGlassChange,
                        )
                    }
                }
            }

            item { SectionHeader(R.string.settings_about_header) }
            item { AboutCard() }
        }

        GlassSurface(
            state = glass,
            modifier = Modifier.fillMaxWidth().onSizeChanged { topBarPx = it.height },
            border = false,
        ) {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun SectionHeader(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 8.dp, top = 12.dp),
    )
}

@Composable
private fun ModeOption(
    @StringRes label: Int,
    @StringRes desc: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@StringRes
private fun ThemeMode.label(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system
    ThemeMode.LIGHT -> R.string.settings_theme_light
    ThemeMode.DARK -> R.string.settings_theme_dark
}

@StringRes
private fun ThemeMode.description(): Int = when (this) {
    ThemeMode.SYSTEM -> R.string.settings_theme_system_desc
    ThemeMode.LIGHT -> R.string.settings_theme_light_desc
    ThemeMode.DARK -> R.string.settings_theme_dark_desc
}

@Composable
private fun SwitchRow(
    @StringRes title: Int,
    @StringRes body: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun AboutCard() {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    AmoledCard(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            GenCodeLogo(Modifier.size(48.dp))
            Column {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.settings_about_version, version),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.settings_about_design),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
