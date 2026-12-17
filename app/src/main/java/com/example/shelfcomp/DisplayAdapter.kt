package com.example.shelfcomp

import android.content.Intent
import android.graphics.Color
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.shelfcomp.data.DisplayEntity
import kotlin.math.roundToInt

class DisplayAdapter : ListAdapter<DisplayEntity, DisplayAdapter.DisplayViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DisplayViewHolder {
        val context = parent.context
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val displayId = AppCompatTextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, 0, 0, context.dp(8))
            textSize = 18f
        }

        val image = AppCompatImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            adjustViewBounds = true
            minimumHeight = context.dp(160)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.LTGRAY)
            contentDescription = "Planogram image"
        }

        row.addView(displayId)
        row.addView(image)
        return DisplayViewHolder(row, image, displayId)
    }

    override fun onBindViewHolder(holder: DisplayViewHolder, position: Int) {
        val item = getItem(position)
        holder.displayId.text = item.displayId
        holder.itemView.setOnClickListener { view ->
            view.context.startActivity(
                Intent(view.context, PlanogramDetailActivity::class.java).apply {
                    putExtra(PlanogramDetailActivity.EXTRA_DISPLAY_ID, item.displayId)
                }
            )
        }

        // Always use the display-level Planogram image, never AfterImagePath.
        val imageUrl = item.planogramUrl
        if (imageUrl.isNullOrBlank()) {
            holder.image.setImageResource(android.R.drawable.ic_menu_gallery)
        } else {
            holder.image.load(imageUrl) {
                crossfade(true)
                placeholder(android.R.drawable.ic_menu_gallery)
                error(android.R.drawable.ic_menu_gallery)
            }
        }
    }

    class DisplayViewHolder(
        itemView: android.view.View,
        val image: ImageView,
        val displayId: AppCompatTextView
    ) : RecyclerView.ViewHolder(itemView)

    private companion object {
        val DIFF_CALLBACK = object : DiffUtil.ItemCallback<DisplayEntity>() {
            override fun areItemsTheSame(oldItem: DisplayEntity, newItem: DisplayEntity) =
                oldItem.displayId == newItem.displayId

            override fun areContentsTheSame(oldItem: DisplayEntity, newItem: DisplayEntity) =
                oldItem == newItem
        }
    }
}

private fun android.content.Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).roundToInt()
