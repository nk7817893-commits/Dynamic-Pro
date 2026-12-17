package com.custom.islandpro.ui

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.custom.islandpro.databinding.ItemAllowedAppBinding

data class InstalledAppItem(
    val packageName: String,
    val appName: String,
    val icon: Drawable?,
    val isAllowed: Boolean
)

class AllowedAppsAdapter(
    private val onToggleChanged: (packageName: String, isAllowed: Boolean) -> Unit
) : ListAdapter<InstalledAppItem, AllowedAppsAdapter.AppViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAllowedAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AppViewHolder(
        private val binding: ItemAllowedAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: InstalledAppItem) {
            binding.tvAppName.text = item.appName
            binding.tvPackageName.text = item.packageName
            if (item.icon != null) {
                binding.ivAppIcon.setImageDrawable(item.icon)
            } else {
                binding.ivAppIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            }

            binding.switchAllowed.setOnCheckedChangeListener(null)
            binding.switchAllowed.isChecked = item.isAllowed
            binding.switchAllowed.setOnCheckedChangeListener { _, isChecked ->
                onToggleChanged(item.packageName, isChecked)
            }

            binding.root.setOnClickListener {
                binding.switchAllowed.toggle()
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<InstalledAppItem>() {
        override fun areItemsTheSame(oldItem: InstalledAppItem, newItem: InstalledAppItem): Boolean {
            return oldItem.packageName == newItem.packageName
        }

        override fun areContentsTheSame(oldItem: InstalledAppItem, newItem: InstalledAppItem): Boolean {
            return oldItem.packageName == newItem.packageName &&
                oldItem.appName == newItem.appName &&
                oldItem.isAllowed == newItem.isAllowed
        }
    }
}
