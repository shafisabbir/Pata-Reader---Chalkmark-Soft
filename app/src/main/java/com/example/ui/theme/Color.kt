package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Literary Kindle Sanctuary Palette — Warm Ivory Paper & Nocturnal Brass Lamp
val AmberPrimaryLight = Color(0xFF8E5410)
val OnAmberPrimaryLight = Color(0xFFFFFBF5)
val AmberContainerLight = Color(0xFFFFE0B5)
val OnAmberContainerLight = Color(0xFF331B00)

val SageSecondaryLight = Color(0xFF35684F)
val OnSageSecondaryLight = Color(0xFFF6FBF8)
val SageContainerLight = Color(0xFFCDE9D9)
val OnSageContainerLight = Color(0xFF0A2E1D)

val TerracottaTertiaryLight = Color(0xFFA24433)
val OnTerracottaTertiaryLight = Color(0xFFFFF8F6)
val TerracottaContainerLight = Color(0xFFFFDAD3)
val OnTerracottaTertiaryContainerLight = Color(0xFF3F0C04)

val PaperBackgroundLight = Color(0xFFFAF6EE)
val PaperSurfaceLight = Color(0xFFFAF6EE)
val PaperSurfaceVariantLight = Color(0xFFEDE5D6)
val PaperSurfaceContainerLowLight = Color(0xFFF5EFE4)
val PaperSurfaceContainerLight = Color(0xFFEFE8DA)
val PaperSurfaceContainerHighLight = Color(0xFFE7DEC9)
val InkOnPaperLight = Color(0xFF1B1A17)
val InkMutedLight = Color(0xFF5A5346)
val OutlineLight = Color(0xFFC9BEA9)
val OutlineVariantLight = Color(0xFFDFD6C5)

// Nocturnal Library Dark Mode Palette
val GoldPrimaryDark = Color(0xFFE8AD52)
val OnGoldPrimaryDark = Color(0xFF2C1700)
val GoldContainerDark = Color(0xFF53340B)
val OnGoldContainerDark = Color(0xFFFFE2B8)

val SageSecondaryDark = Color(0xFF85C1A0)
val OnSageSecondaryDark = Color(0xFF06291A)
val SageContainerDark = Color(0xFF1D4834)
val OnSageContainerDark = Color(0xFFCBEAD8)

val TerracottaTertiaryDark = Color(0xFFE68C7B)
val OnTerracottaTertiaryDark = Color(0xFF471108)
val TerracottaContainerDark = Color(0xFF6B2418)
val OnTerracottaContainerDark = Color(0xFFFFDAD3)

val MidnightBackgroundDark = Color(0xFF11151B)
val MidnightSurfaceDark = Color(0xFF11151B)
val MidnightSurfaceVariantDark = Color(0xFF212832)
val MidnightSurfaceContainerLowDark = Color(0xFF161B23)
val MidnightSurfaceContainerDark = Color(0xFF1C232D)
val MidnightSurfaceContainerHighDark = Color(0xFF242D39)
val ParchmentOnDark = Color(0xFFEDE6D9)
val ParchmentMutedDark = Color(0xFFA7A093)
val OutlineDark = Color(0xFF47505E)
val OutlineVariantDark = Color(0xFF2D3643)

// Book Cover Spine Accents (8 refined cloth-bound book hues)
val BookCoverPalette = listOf(
    Color(0xFF264653), // Deep Teal Cloth
    Color(0xFF7F3B2D), // Oxblood Leather
    Color(0xFF2E4E3F), // Forest Buckram
    Color(0xFF3E3A5E), // Indigo Linen
    Color(0xFF8A5A2B), // Ochre Spine
    Color(0xFF4D3B32), // Walnut Binding
    Color(0xFF2B4C6F), // Prussian Blue
    Color(0xFF6B3E52)  // Plum Velvet
)

// Annotation Swatch Palette
val AnnotationColorHexes = listOf(
    "#F5C542", // Warm Gold Highlighter
    "#6EC6FF", // Sky Ink
    "#81C784", // Mint Sage
    "#F48FB1", // Rose Blossom
    "#FFAB73", // Apricot Amber
    "#CE93D8"  // Soft Lavender
)

fun parseHexColor(hex: String, fallback: Color = Color(0xFFF5C542)): Color {
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: Exception) {
        fallback
    }
}
