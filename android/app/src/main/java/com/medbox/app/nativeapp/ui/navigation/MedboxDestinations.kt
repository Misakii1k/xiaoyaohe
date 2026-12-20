package com.medbox.app.nativeapp.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Five primary navigation entries aligned 1:1 with `design/design.md` & `src/app/navigation.ts`.
 */
enum class PrimaryDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String
) {
    Today("today", "今日", Icons.Rounded.Home, "今日用药"),
    Medications("meds", "药品", Icons.Rounded.Medication, "药品库"),
    Sorting("scan", "分药", Icons.Rounded.ViewModule, "分药向导"),
    Inventory("inventory", "库存", Icons.Rounded.Inventory2, "库存管理"),
    Settings("settings", "我的", Icons.Rounded.Person, "我的与设置")
}

object SecondaryRoutes {
    const val MED_CREATE = "meds/create"
    const val MED_EDIT_PATTERN = "meds/edit/{medId}"
    const val HISTORY = "history"
    const val ASSISTANT = "assistant"
    const val MIGRATION = "migration"
    const val SETTINGS_REMINDERS = "settings/reminders"
    const val SETTINGS_APPEARANCE = "settings/appearance"
    const val SETTINGS_AI = "settings/ai"
    const val SETTINGS_STORAGE = "settings/storage"
    const val SETTINGS_SYNC = "settings/sync"
    const val SETTINGS_CLOUD = "settings/cloud"
    const val SETTINGS_KEEP_ALIVE = "settings/keep-alive"
    const val SETTINGS_UPDATE = "settings/update"
    const val SETTINGS_ABOUT = "settings/about"

    fun medEdit(medId: String): String = "meds/edit/$medId"
}
