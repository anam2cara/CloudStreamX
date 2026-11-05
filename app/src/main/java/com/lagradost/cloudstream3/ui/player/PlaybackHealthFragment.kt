package com.lagradost.cloudstream3.ui.player

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setSystemBarsPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Read-only Playback Health dashboard. It displays locally stored telemetry and does not
 * influence provider ordering or playback selection.
 */
class PlaybackHealthFragment : Fragment() {
    private lateinit var content: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var refreshButton: Button

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val context = requireContext()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resolveThemeColor(android.R.attr.colorBackground))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val toolbar = MaterialToolbar(context).apply {
            title = getString(R.string.playback_health_title)
            setNavigationIcon(R.drawable.ic_baseline_arrow_back_24)
            setNavigationOnClickListener {
                activity?.onBackPressedDispatcher?.onBackPressed()
            }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(56)
        ))

        val scroll = ScrollView(context)
        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        statusText = TextView(context).apply {
            text = getString(R.string.playback_health_loading)
            textSize = 14f
            setPadding(0, dp(12), 0, dp(12))
        }
        content.addView(statusText)

        refreshButton = Button(context).apply {
            text = getString(R.string.playback_health_refresh)
            setOnClickListener { loadHistory() }
        }
        content.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.END })

        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setSystemBarsPadding()
        loadHistory()
    }

    private fun loadHistory() {
        if (!::content.isInitialized || !::statusText.isInitialized) return
        statusText.text = getString(R.string.playback_health_loading)

        viewLifecycleOwner.lifecycleScope.launch {
            val records = withContext(Dispatchers.IO) {
                PlaybackHealthTracker.getHistory()
            }
            render(records)
        }
    }

    private fun render(records: List<PlaybackHealthRecord>) {
        content.removeAllViews()
        statusText.text = ""
        content.addView(statusText)
        content.addView(refreshButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.END })

        addText(getString(R.string.playback_health_summary), 13f, true)
            .setPadding(0, dp(8), 0, dp(8))

        val finished = records.filter { it.finishedAtMs != null }
        val firstFrames = finished.count { it.startupTimeMs != null }
        val averageStartup = finished.mapNotNull { it.startupTimeMs }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toLong()
        val failures = finished.count {
            it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME ||
                it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_AFTER_START
        }
        val bufferingEvents = finished.sumOf { it.bufferingCount }
        val bufferingMs = finished.sumOf { it.bufferingDurationMs }
        val failedBeforeFirstFrame = finished.count {
            it.outcome == PlaybackHealthTracker.OUTCOME_FAILED_BEFORE_FIRST_FRAME &&
                it.startupTimeMs == null
        }
        val evaluatedStartupAttempts = firstFrames + failedBeforeFirstFrame

        val startupRateText = if (evaluatedStartupAttempts == 0) {
            getString(R.string.playback_health_unknown)
        } else {
            getString(
                R.string.playback_health_first_frame_rate,
                firstFrames,
                evaluatedStartupAttempts,
                firstFrames * 100 / evaluatedStartupAttempts
            )
        }

        addText(getString(R.string.playback_health_total_records, records.size), 15f)
        addText(startupRateText, 15f)
        addText(
            getString(
                R.string.playback_health_average_startup,
                averageStartup?.let { "${it} ms" } ?: getString(R.string.playback_health_unknown)
            ),
            15f
        )
        addText(getString(R.string.playback_health_failures, failures), 15f)
        addText(
            getString(
                R.string.playback_health_buffering,
                formatDuration(bufferingMs),
                bufferingEvents
            ),
            15f
        )

        addDivider()

        addText(getString(R.string.playback_health_recent), 13f, true)
            .setPadding(0, dp(8), 0, dp(8))

        if (records.isEmpty()) {
            addText(getString(R.string.playback_health_empty), 14f)
            return
        }

        val dateFormat = DateFormat.getDateTimeInstance(
            DateFormat.SHORT,
            DateFormat.SHORT,
            Locale.getDefault()
        )
        records.take(20).forEach { record ->
            val source = listOf(record.providerName, record.serverName)
                .filter { it.isNotBlank() }
                .joinToString(" • ")
            val details = buildList {
                add(record.outcome.replace('_', ' '))
                record.startupTimeMs?.let { add("First frame: ${it} ms") }
                if (record.bufferingCount > 0) {
                    add("Buffering: ${record.bufferingCount} events, ${formatDuration(record.bufferingDurationMs)}")
                }
                record.failureDomain?.let { add("Failure: $it") }
            }.joinToString("  |  ")

            addText(source.ifBlank { getString(R.string.playback_health_unknown) }, 15f, true)
            addText(dateFormat.format(Date(record.startedAtMs)), 12f)
            addText(details, 13f)
            addDivider()
        }
    }

    private fun addText(text: String, sizeSp: Float, bold: Boolean = false): TextView {
        return TextView(requireContext()).apply {
            this.text = text
            textSize = sizeSp
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(resolveThemeColor(android.R.attr.textColorPrimary))
            setPadding(0, dp(4), 0, dp(4))
            content.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private fun addDivider() {
        val divider = View(requireContext()).apply {
            setBackgroundColor(resolveThemeColor(android.R.attr.textColorSecondary))
            alpha = 0.18f
        }
        content.addView(divider, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
    }

    private fun resolveThemeColor(attribute: Int): Int {
        val value = android.util.TypedValue()
        requireContext().theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) {
            androidx.core.content.ContextCompat.getColorStateList(
                requireContext(), value.resourceId
            )?.defaultColor ?: value.data
        } else {
            value.data
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun formatDuration(milliseconds: Long): String {
        val totalSeconds = milliseconds.coerceAtLeast(0L) / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return if (minutes > 0L) "${minutes}m ${seconds}s" else "${seconds}s"
    }
}