package app.cccompare.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.cccompare.android.shell.AppShell
import app.cccompare.android.ui.AppUi
import app.cccompare.android.ui.source.uiEnv
import app.cccompare.android.theme.CcCompareTheme

/** The only activity. Everything else is Compose navigation inside [AppShell]. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val env = appContainer.uiEnv()
        setContent {
            CcCompareTheme {
                AppUi(env)
            }
        }
    }
}
