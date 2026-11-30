package app.cameraderie.ui

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import app.cameraderie.MainActivity
import app.cameraderie.R
import app.cameraderie.gallery.media.history.ImportedImagesActivity
import app.cameraderie.projects.ProjectsActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView

internal enum class WorkspacePage(val label: Int, val icon: Int, val activity: Class<out CameraderieActivity>) {
    CAMERAS(R.string.nav_cameras, R.drawable.ic_nav_camera, MainActivity::class.java),
    LIBRARY(R.string.nav_library, R.drawable.ic_gallery, ImportedImagesActivity::class.java),
    PROJECTS(R.string.nav_projects, R.drawable.ic_nav_projects, ProjectsActivity::class.java),
    SETTINGS(R.string.nav_settings, R.drawable.ic_nav_settings, SettingsActivity::class.java),
    ;

    private fun intent(context: Context) = Intent(context, activity).putExtra(EXTRA_WORKSPACE, true)

    companion object {
        private const val EXTRA_WORKSPACE = "workspaceDestination"

        fun isDestination(intent: Intent) = intent.getBooleanExtra(EXTRA_WORKSPACE, false)

        fun install(activity: CameraderieActivity, content: View, page: WorkspacePage?, showTitle: Boolean = false) {
            val ui = UiKit(activity)
            val root = ui.column().apply { setBackgroundColor(ui.tone.background) }
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
            if (showTitle && page != null) ui.add(root, MaterialToolbar(activity).apply {
                setTitle(page.label)
                setTitleTextColor(ui.tone.text)
                isAccessibilityHeading = true
            })
            root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            if (page != null) root.addView(BottomNavigationView(activity).apply {
                labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
                isItemHorizontalTranslationEnabled = false
                setLabelFontScalingEnabled(true)
                setLabelMaxLines(2)
                val label = TextView(activity).apply { setTextAppearance(itemTextAppearanceActive) }
                val requiredWidth = entries.maxOf { label.paint.measureText(activity.getString(it.label)) } + ui.dp(8)
                if (requiredWidth * entries.size > activity.resources.configuration.screenWidthDp * activity.resources.displayMetrics.density) {
                    setItemTextAppearanceActive(R.style.TextAppearance_Cameraderie_Nav_Compact)
                    setItemTextAppearanceInactive(R.style.TextAppearance_Cameraderie_Nav_Compact)
                }
                for (destination in entries) menu.add(0, destination.label, destination.ordinal, destination.label)
                    .setIcon(destination.icon)
                selectedItemId = page.label
                setOnItemSelectedListener { item ->
                    val destination = entries.first { it.label == item.itemId }
                    if (destination != page) {
                        val target = destination.intent(activity).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        if (destination == CAMERAS) {
                            target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        activity.startActivity(target)
                        // Cameras anchors the workspace. Switching tabs replaces the other root.
                        if (page != CAMERAS) activity.finish()
                    }
                    false
                }
            }, LinearLayout.LayoutParams(-1, -2))
            activity.setContentView(root)
        }
    }
}
