package com.github.andreyasadchy.xtra.ui.settings

import android.os.Bundle
import androidx.navigation.NavDirections
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.SettingsNavGraphDirections
import com.github.andreyasadchy.xtra.model.ui.SettingsSearchItem
import com.google.android.material.appbar.AppBarLayout

/** Lists [NewSettingsRegistry]'s highlights; each row opens its setting. */
class WhatsNewSettingsFragment : MaterialPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(context)
        // Titles and screens come from the settings themselves. Search already leaves out what
        // this build or device lacks, so What's new can't offer it either.
        val settings = settingsSearchItems(context, settingsSearchScreens(context)).associateBy { it.key }
        NewSettingsRegistry.groups().forEach { (version, highlights) ->
            val available = highlights.mapNotNull { highlight -> settings[highlight.key]?.let { highlight to it } }
            if (available.isEmpty()) return@forEach
            val group = addGroup(
                if (version != null) getString(R.string.whats_new_group_version, version) else getString(R.string.whats_new_group_earlier),
            )
            available.forEach { (highlight, setting) -> group.addHighlight(highlight, setting) }
        }
        addGroup(getString(R.string.whats_new_group_changelog)).addRow(
            key = "changelog",
            title = getString(R.string.changelog),
            summary = getString(R.string.settings_changelog_summary),
        ) { open(SettingsNavGraphDirections.actionGlobalChangelogSettingsFragment()) }
    }

    private fun addGroup(title: String): PreferenceCategory = PreferenceCategory(requireContext()).also {
        it.title = title
        it.isIconSpaceReserved = false
        preferenceScreen.addPreference(it)
    }

    private fun PreferenceGroup.addHighlight(highlight: SettingHighlight, setting: SettingsSearchItem) {
        val location = listOfNotNull(setting.location, setting.section).joinToString(" · ")
        addRow(highlight.key, highlight.title?.let(::getString) ?: setting.title, "${getString(highlight.description)}\n$location") {
            (requireActivity() as? SettingsActivity)?.searchItem = highlight.key
            open(setting.navDirections)
        }
    }

    private fun PreferenceGroup.addRow(key: String, title: CharSequence?, summary: CharSequence, onClick: () -> Unit) {
        addPreference(Preference(context).apply {
            // Prefixed so the row is never taken for the setting it points at.
            this.key = KEY_PREFIX + key
            this.title = title
            this.summary = summary
            isPersistent = false
            isSingleLineTitle = false
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                onClick()
                true
            }
        })
    }

    /** Stacked on this screen, in wide windows too, so Back returns here for the next highlight. */
    private fun open(directions: NavDirections) {
        requireActivity().findViewById<AppBarLayout>(R.id.appBar)?.setExpanded(true)
        findNavController().navigate(directions)
    }

    internal companion object {
        const val KEY_PREFIX = "whats_new:"
    }
}
