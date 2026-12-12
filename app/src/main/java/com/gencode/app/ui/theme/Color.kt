package com.gencode.app.ui.theme

import androidx.compose.ui.graphics.Color

/*
 * GenCode AMOLED paleti (bkz. docs/TASARIM_PLANI.md §2).
 * Zemin saf siyah; yükseklik gölgeyle değil nötr gri tonlarla anlatılır.
 * Jetchat'ten gelen eski mavi/sarı tonlar kaldırıldı.
 */

// Zemin ve yüzey kademeleri
val AmoledBlack = Color(0xFF000000)
val Surface0 = Color(0xFF050506)
val Surface1 = Color(0xFF0B0B0D)
val Surface2 = Color(0xFF111114)
val Surface3 = Color(0xFF18181C)
val Surface4 = Color(0xFF202025)
val Surface5 = Color(0xFF26262B)

// Çizgiler
val Hairline = Color(0xFF1F1F24)
val Outline = Color(0xFF3A3A42)

// Metin
val TextPrimary = Color(0xFFF2F2F5)
val TextSecondary = Color(0xFF9A9AA5)

// Tek renkli vurgu (birincil/ikincil): logoyla aynı beyaz-gri dil.
val Chalk = Color(0xFFF2F2F5)
val OnChalk = Color(0xFF000000)
val ChalkContainer = Color(0xFF26262B)
val OnChalkContainer = Color(0xFFF2F2F5)
val ChalkDeep = Color(0xFF5A5A63)
val Ash = Color(0xFFB4B4BC)
val OnAsh = Color(0xFF000000)
val AshContainer = Color(0xFF17171A)
val OnAshContainer = Color(0xFFE6E6EA)

// Eski renkli vurgular: yalnızca anlam taşıyan yerlerde (diff ekleme rengi gibi) kullanılır.
// Vurgu: iris
val Iris = Color(0xFF9D8CFF)
val IrisDeep = Color(0xFF6E5CF0)
val OnIris = Color(0xFF0A0420)
val IrisContainer = Color(0xFF231C4D)
val OnIrisContainer = Color(0xFFE4DEFF)

// Vurgu: nane (ikincil / başarı)
val Mint = Color(0xFF5EEAD4)
val OnMint = Color(0xFF00201B)
val MintContainer = Color(0xFF0E2E2A)
val OnMintContainer = Color(0xFFC8FFF4)

// Üçüncül: kehribar (uyarı, kota)
val Amber = Color(0xFFFFC56B)
val OnAmber = Color(0xFF2A1800)
val AmberContainer = Color(0xFF33240A)
val OnAmberContainer = Color(0xFFFFE6BF)

// Hata
val Rose = Color(0xFFFF6B81)
val OnRose = Color(0xFF2B0008)
val RoseContainer = Color(0xFF3A0D16)
val OnRoseContainer = Color(0xFFFFD9DF)

// ---- Açık tema ---------------------------------------------------------------------------------
// Aynı tek renkli dil, ters çevrilmiş: beyaz zemin, yükseklik açık gri tonlarla, vurgu neredeyse siyah.
val PaperWhite = Color(0xFFFFFFFF)
val LightSurface0 = Color(0xFFFAFAFB)
val LightSurface1 = Color(0xFFF5F5F7)
val LightSurface2 = Color(0xFFEFEFF2)
val LightSurface3 = Color(0xFFE8E8EC)
val LightSurface4 = Color(0xFFE1E1E6)
val LightSurface5 = Color(0xFFD9D9DF)
val LightHairline = Color(0xFFE3E3E8)
val LightOutline = Color(0xFFC4C4CC)
val LightTextPrimary = Color(0xFF111114)
val LightTextSecondary = Color(0xFF5E5E68)

val Ink = Color(0xFF111114)
val OnInk = Color(0xFFFFFFFF)
val InkContainer = Color(0xFFE4E4E9)
val OnInkContainer = Color(0xFF111114)
val Graphite = Color(0xFF4A4A52)
val OnGraphite = Color(0xFFFFFFFF)
val GraphiteContainer = Color(0xFFEDEDF1)
val OnGraphiteContainer = Color(0xFF1C1C21)

val AmberDark = Color(0xFF9A5B00)
val AmberLightContainer = Color(0xFFFFE9C7)
val OnAmberLightContainer = Color(0xFF3A2400)
val RoseDark = Color(0xFFC0264A)
val RoseLightContainer = Color(0xFFFFE0E6)
val OnRoseLightContainer = Color(0xFF410010)

// Diff'te eklenen satır rengi açık zeminde okunabilsin diye koyulaştırılmış nane.
val MintDark = Color(0xFF0F766E)
