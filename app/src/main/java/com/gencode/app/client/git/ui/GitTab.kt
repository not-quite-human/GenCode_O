package com.gencode.app.client.git.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gencode.app.R
import com.gencode.app.client.git.GitViewModel
import com.gencode.app.client.github.GitHubViewModel
import com.gencode.app.client.github.ui.GitHubTasksScreen

/** Git sekmesinin iki bölümü: sunucudaki yerel depo ve GitHub görevleri (OpenCode GitHub entegrasyonu). */
private enum class GitPane { LOCAL, GITHUB }

/**
 * Git sekmesi kabuğu: üstte bölüm seçici, altında seçili bölüm. GitHub görevleri sunucu bağlantısı
 * gerektirmez; yerel depo bölümü gerektirir.
 */
@Composable
fun GitTab(
    gitVm: GitViewModel,
    gitHubVm: @Composable () -> GitHubViewModel,
    suggestions: List<String>,
    onOpenServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pane by rememberSaveable { mutableIntStateOf(GitPane.LOCAL.ordinal) }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = pane == GitPane.LOCAL.ordinal,
                onClick = { pane = GitPane.LOCAL.ordinal },
                label = { Text(stringResource(R.string.git_pane_local)) },
            )
            FilterChip(
                selected = pane == GitPane.GITHUB.ordinal,
                onClick = { pane = GitPane.GITHUB.ordinal },
                label = { Text(stringResource(R.string.git_pane_github)) },
            )
        }
        when (GitPane.entries[pane]) {
            GitPane.LOCAL -> GitScreen(
                vm = gitVm,
                suggestions = suggestions,
                onOpenServers = onOpenServers,
                modifier = Modifier.weight(1f),
            )
            GitPane.GITHUB -> GitHubTasksScreen(vm = gitHubVm(), modifier = Modifier.weight(1f))
        }
    }
}
