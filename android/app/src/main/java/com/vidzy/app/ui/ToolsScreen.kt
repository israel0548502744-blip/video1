package com.vidzy.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vidzy.app.Nav
import com.vidzy.app.Tab

/**
 * Tools: the model lab, and for testing the app the benchmark and the reports (which also hold the
 * settings). They used to be bottom-bar tabs; here they stay one tap away without crowding everyday use.
 */
@Composable
fun ToolsScreen() {
    val ctx = LocalContext.current
    Screen("כלים") {
        Section(Modifier.enter(0)) {
            val lab = com.vidzy.app.lab.Lab.running
            NavRow(Icons.Rounded.Science, "מעבדת המודלים",
                if (lab == null) "רעיון אחד על כמה מודלים, זה לצד זה, ודירוג" else "השוואה רצה עכשיו: ${lab.finished} מתוך ${lab.items.size}") {
                com.vidzy.app.lab.LabNav.open()
            }
            RowDivider()
            NavRow(Icons.Rounded.Speed, "מדידת מהירות", "כמה זמן לוקח כל שלב, בדיקת NPU, השוואה בין ריצות") { Nav.go(Tab.BENCH) }
            RowDivider()
            NavRow(Icons.Rounded.BugReport, "דוחות ותקלות", "כל ריצה עם השלבים שלה, קריסות, יומן, הגדרות ושליחת דוח") { Nav.go(Tab.REPORTS) }
        }
        Section(Modifier.enter(1), title = "חום הטלפון") {
            HeatChip()
            Text("יצירה ארוכה מחממת את הטלפון. כשהוא חם מדי היצירה עוצרת לקירור וממשיכה לבד.", color = C.Sub, fontSize = 12.sp)
        }
        if (!notificationsOn(ctx)) Section(Modifier.enter(2)) {
            NavRow(Icons.Rounded.NotificationsOff, "ההתראות כבויות",
                "בלי התראות לא רואים התקדמות מחוץ לאפליקציה ולא יודעים כשהסרטון מוכן. נגיעה פותחת את ההגדרות") {
                openNotificationSettings(ctx)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

fun notificationsOn(ctx: android.content.Context): Boolean = runCatching {
    ctx.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
}.getOrDefault(true)

fun openNotificationSettings(ctx: android.content.Context) {
    runCatching {
        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { com.vidzy.app.log.L.w("ui", "could not open notification settings: ${it.message}") }
}
