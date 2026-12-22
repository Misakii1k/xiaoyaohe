package com.medbox.app.nativeapp.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object MedboxShapeRadii {
    val ExtraSmall = 4.dp
    val Small = 8.dp
    val Medium = 12.dp
    val Large = 16.dp
    val ExtraLarge = 28.dp
}

val MedboxShapes = Shapes(
    extraSmall = RoundedCornerShape(MedboxShapeRadii.ExtraSmall),
    small = RoundedCornerShape(MedboxShapeRadii.Small),
    medium = RoundedCornerShape(MedboxShapeRadii.Medium),
    large = RoundedCornerShape(MedboxShapeRadii.Large),
    extraLarge = RoundedCornerShape(MedboxShapeRadii.ExtraLarge)
)

val MedboxPillShape = CircleShape

object MedboxSpacing {
    val Space1 = 4.dp
    val Space2 = 8.dp
    val Space3 = 12.dp
    val Space4 = 16.dp
    val Space5 = 20.dp
    val Space6 = 24.dp
    val Space7 = 32.dp
    val Space8 = 40.dp

    // Semantic spacing rhythm: tight within groups, breathable between sections.
    val GroupItemGap = 4.dp
    val CardGap = 12.dp
    val SectionGap = 20.dp
    val PageHorizontal = 16.dp
    val PageTop = 12.dp
    val PageBottom = 108.dp
    val CardPadding = 16.dp
}

object MedboxElevation {
    val None = 0.dp
    val Card = 1.dp
    val Raised = 3.dp
    val Sheet = 6.dp
    val BorderWidth = 1.dp
    val SelectedBorderWidth = 2.dp
}

object MedboxTouchTargets {
    val Standard = 48.dp
    val CareMode = 52.dp
}
