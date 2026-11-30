package com.lagradost.cloudstream3.ui.settings.extensions

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.plugins.PluginWrapper

fun RecyclerView.attachPluginSwipe(
    onDelete: (PluginWrapper) -> Unit
) {
    val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(217, 54, 54)
    }

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    val helper = ItemTouchHelper(
        object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {

            override fun onMove(
                recyclerView: RecyclerView,
                source: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun getSwipeThreshold(
                viewHolder: RecyclerView.ViewHolder
            ): Float = 0.35f

            override fun onSwiped(
                viewHolder: RecyclerView.ViewHolder,
                direction: Int
            ) {
                val position = viewHolder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return

                val pluginAdapter =
                    this@attachPluginSwipe.adapter as? PluginAdapter ?: return

                val item = pluginAdapter.getItemOrNull(position)
                pluginAdapter.notifyItemChanged(position)

                item?.let {
                    onDelete(it.pluginWrapper)
                }
            }

            override fun onChildDraw(
                canvas: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX < 0f) {
                    val row = viewHolder.itemView
                    val density = recyclerView.resources.displayMetrics.density
                    val actionWidth = 92f * density

                    val revealedLeft =
                        (row.right + dX).coerceAtLeast(row.left.toFloat())

                    canvas.drawRect(
                        revealedLeft,
                        row.top.toFloat(),
                        row.right.toFloat(),
                        row.bottom.toFloat(),
                        backgroundPaint
                    )

                    textPaint.textSize = 14f * density

                    val baseline = (row.top + row.bottom) / 2f -
                        (textPaint.ascent() + textPaint.descent()) / 2f

                    canvas.drawText(
                        "HAPUS",
                        row.right - actionWidth / 2f,
                        baseline,
                        textPaint
                    )
                }

                super.onChildDraw(
                    canvas,
                    recyclerView,
                    viewHolder,
                    dX,
                    dY,
                    actionState,
                    isCurrentlyActive
                )
            }
        }
    )

    helper.attachToRecyclerView(this)
}
