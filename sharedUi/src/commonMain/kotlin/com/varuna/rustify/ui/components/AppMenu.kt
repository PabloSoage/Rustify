// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/components/AppMenu.kt
package com.varuna.rustify.ui.components

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone

/** The menu a button opens, the same everywhere. */
@Composable
fun AppMenu(open: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(open, onClose, containerColor = solid(0x28), shape = rounded(18.dp), content = content)
}

/** One thing to do or, with [chosen], one of several to choose. [badge] counts what is waiting there. */
@Composable
fun AppMenuItem(label: String, icon: ImageVector? = null, chosen: Boolean = false, badge: Int = 0, onClick: () -> Unit) {
    val tint = if (chosen) AccentColor else Color.White
    DropdownMenuItem(
        text = { Text(label, color = tint) },
        leadingIcon = icon?.let {
            { BadgedBox({ if (badge > 0) Badge(containerColor = AccentColor, contentColor = Color.Black) { Text("$badge") } }) { Icon(it, contentDescription = null, tint = if (chosen) AccentColor else Color(0xFFBDBDBD)) } }
        },
        onClick = onClick,
    )
}

@Composable
fun AppMenuDivider() = HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = tone(0x3A))
