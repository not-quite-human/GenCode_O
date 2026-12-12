package com.gencode.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.gencode.app.R
import com.gencode.app.ui.theme.LocalDarkTheme

/** Açılış ekranının ekranda kalma süresi (ms). */
const val SPLASH_MIN_MS = 1_000L

/**
 * Açılış ekranı: logo ve hemen altında "GenCode" yazısı, ikisi birlikte ekranın tam ortasında.
 * Tam ekran ve opaktır (koyu temada siyah, açık temada beyaz); arkasındaki ana ekran görünmez.
 */
@Composable
fun GenCodeSplash(modifier: Modifier = Modifier) {
    val dark = LocalDarkTheme.current
    Box(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("splash"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(if (dark) R.drawable.ic_logo_mark else R.drawable.ic_logo_mark_light),
                contentDescription = null,
                modifier = Modifier.size(width = 80.dp, height = 98.dp),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.app_name),
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
