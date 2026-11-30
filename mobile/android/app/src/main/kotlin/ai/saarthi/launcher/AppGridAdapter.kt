package ai.saarthi.launcher

import ai.saarthi.R
import ai.saarthi.device.DeviceApp
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView

/**
 * High-contrast elderly-friendly app grid backed by real PackageManager evidence.
 */
class AppGridAdapter(
    private val apps: List<DeviceApp>,
    private val onLaunch: (DeviceApp) -> Unit,
) : BaseAdapter() {

    override fun getCount(): Int = apps.size

    override fun getItem(position: Int): DeviceApp = apps[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(parent.context)
            .inflate(R.layout.item_launcher_app, parent, false)
        val icon = view.findViewById<ImageView>(R.id.launcher_app_icon)
        val label = view.findViewById<TextView>(R.id.launcher_app_label)
        val app = apps[position]

        label.text = app.label
        icon.setImageDrawable(
            runCatching {
                view.context.packageManager.getApplicationIcon(app.packageName)
            }.getOrNull()
        )
        view.contentDescription = app.label
        view.setOnClickListener { onLaunch(app) }
        return view
    }
}
