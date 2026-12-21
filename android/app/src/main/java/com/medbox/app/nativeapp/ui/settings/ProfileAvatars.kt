package com.medbox.app.nativeapp.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.medbox.app.R

internal data class ProfileAvatar(val id: String, val name: String, val image: Int)

// Preserve the web library's IDs for migrated profiles and backups.
internal val profileAvatars = listOf(
    ProfileAvatar("grandma_glasses", "眼镜奶奶", R.drawable.avatar_01_grandma),
    ProfileAvatar("grandpa_beard", "白胡爷爷", R.drawable.avatar_02_grandpa),
    ProfileAvatar("doctor_male", "仁心医生", R.drawable.avatar_03_doctor_male),
    ProfileAvatar("doctor_female", "温柔护士", R.drawable.avatar_04_doctor_female),
    ProfileAvatar("father_warm", "暖心爸爸", R.drawable.avatar_05_father),
    ProfileAvatar("mother_smile", "知心妈妈", R.drawable.avatar_06_mother),
    ProfileAvatar("boy_glasses", "活力男孩", R.drawable.avatar_07_boy),
    ProfileAvatar("girl_ponytail", "马尾小妹", R.drawable.avatar_08_girl),
    ProfileAvatar("teen_student", "清爽青年", R.drawable.avatar_09_teen),
    ProfileAvatar("young_lady", "知性女性", R.drawable.avatar_10_lady),
    ProfileAvatar("middle_aged_uncle", "敦厚大叔", R.drawable.avatar_11_uncle),
    ProfileAvatar("elderly_caregiver", "护老天使", R.drawable.avatar_12_caregiver),
    ProfileAvatar("little_toddler", "萌萌小宝", R.drawable.avatar_13_toddler),
    ProfileAvatar("golden_retriever", "暖心金毛", R.drawable.avatar_14_dog),
    ProfileAvatar("calico_cat", "治愈三花", R.drawable.avatar_15_cat),
    ProfileAvatar("smart_pill_bot", "药盒伙伴", R.drawable.avatar_16_robot),
    ProfileAvatar("hebao_mascot", "盒宝", R.drawable.avatar_17_hebao)
)

internal fun profileAvatar(id: String) = profileAvatars.firstOrNull { it.id == id } ?: profileAvatars.first()

@Composable
internal fun ProfileAvatarGrid(selected: String, onSelect: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val columns = (maxWidth / 54.dp).toInt().coerceIn(3, 6)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            profileAvatars.chunked(columns).forEach { avatars ->
                Row(Modifier.fillMaxWidth()) {
                    avatars.forEach { avatar ->
                        val active = avatar.id == selected
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Image(
                                painterResource(avatar.image), avatar.name,
                                Modifier.size(54.dp).clip(CircleShape)
                                    .selectable(active, role = Role.RadioButton) { onSelect(avatar.id) }
                                    .testTag("avatar_${avatar.id}")
                                    .then(if (active) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                                    .padding(4.dp).clip(CircleShape)
                            )
                        }
                    }
                    repeat(columns - avatars.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
