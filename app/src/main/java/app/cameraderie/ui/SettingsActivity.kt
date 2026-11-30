package app.cameraderie.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import app.cameraderie.sony.SonyImportPreferences

class SettingsActivity : CameraderieActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = UiKit(this)
        val (scroll, body) = ui.page()
        val prefs = SonyImportPreferences(this)
        val privacy = ui.card(body, "Privacy")
        ui.add(privacy, ui.toggle("Allow gallery screenshots") { allowed ->
            runCatching { prefs.allowGalleryScreenshots = allowed }.onFailure {
                Toast.makeText(this, "Couldn’t save the screenshot preference.", Toast.LENGTH_SHORT).show()
            }
        }.apply { isChecked = prefs.allowGalleryScreenshots })
        ui.add(privacy, ui.action("App permissions") { openAppPermissionSettings(this) }, 8)

        val imports = ui.card(body, "Imports")
        ui.add(imports, ui.action("Default Sony photo import quality") { prefs.show(this) })
        ui.add(body, ui.action("About Cameraderie") {
            startActivity(Intent(this, AboutActivity::class.java))
        }, 16)
        WorkspacePage.install(this, scroll, WorkspacePage.SETTINGS, showTitle = true)
    }
}
