package app.pumping.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.pumping.ui.shell.LocalSettingsPage

/**
 * Navigation between a managed list (My pumps, My formulas) and its editor (followup 17 CP5). Inside Settings the
 * editor is the page's nested detail, so Back goes editor → list → Settings, beside the list on wide windows, and
 * survives rotation. Opened from a log editor ("Manage pumps"), it is local saved state.
 */
@Stable
class ManagerNav(val sub: String?, val open: (String) -> Unit, val close: () -> Unit, val finish: () -> Unit, val inSettings: Boolean) {
    val adding get() = sub == ADD
    val editing: String? get() = sub?.takeIf { it.startsWith(EDIT) }?.removePrefix(EDIT)
    companion object {
        const val ADD = "add"
        const val EDIT = "edit:"
    }
}

@Composable
fun rememberManagerNav(): ManagerNav {
    val page = LocalSettingsPage.current
    var local by rememberSaveable { mutableStateOf<String?>(null) }
    return if (page != null) ManagerNav(page.sub, page::openSub, page::closeSub, page::finishSub, true)
    else ManagerNav(local, { local = it }, { local = null }, { local = null }, false)
}
