package org.schabi.newpipe.sleep

import android.app.Dialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.DialogSleepTimerBinding
import org.schabi.newpipe.util.Localization.assureCorrectAppLanguage
import java.util.Calendar

/**
 * Starts, extends and stops the sleep timer, and edits its settings. Settings are saved as soon as
 * they are changed, so they can also be edited without starting a timer.
 */
class SleepTimerDialog : DialogFragment() {

    private lateinit var binding: DialogSleepTimerBinding
    private lateinit var preferences: SleepTimerPreferences

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        assureCorrectAppLanguage(requireContext())
        SleepTimerManager.cancelIfStale()
        preferences = SleepTimerPreferences(requireContext())
        binding = DialogSleepTimerBinding.inflate(LayoutInflater.from(requireContext()))

        setupAmount()
        setupOptions()
        binding.startButton.setOnClickListener { onStartClicked() }
        binding.stopButton.setOnClickListener { SleepTimerManager.dismiss() }
        SleepTimerManager.status.observe(this, ::onStatusChanged)

        return AlertDialog.Builder(requireContext())
            .setTitle(R.string.sleep_timer_length_title)
            .setView(binding.root)
            .create()
    }

    override fun onStop() {
        // Not while typing, which would also save half-typed numbers
        saveEnteredAmount()
        super.onStop()
    }

    private fun setupAmount() {
        binding.mode.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item,
            // in the order of SleepTimerMode
            listOf(
                getString(R.string.sleep_timer_unit_minutes),
                getString(R.string.sleep_timer_unit_videos)
            )
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.mode.setSelection(preferences.mode.ordinal)
        binding.mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val mode = SleepTimerMode.entries[pos]
                if (mode != preferences.mode) {
                    saveEnteredAmount()
                    preferences.mode = mode
                    binding.amount.setText(preferences.amount.toString())
                    updateModeViews()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.amount.setText(preferences.amount.toString())
        binding.amount.doAfterTextChanged {
            binding.amount.error = null
            updateHint()
        }
        binding.amount.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                onStartClicked()
            }
            false // also closes the keyboard
        }
    }

    private fun setupOptions() {
        binding.shakeToReset.isChecked = preferences.shakeToReset
        binding.shakeToReset.setOnCheckedChangeListener { _, checked ->
            preferences.shakeToReset = checked
        }
        binding.vibrate.isChecked = preferences.vibrate
        binding.vibrate.setOnCheckedChangeListener { _, checked -> preferences.vibrate = checked }
        binding.autoEnable.isChecked = preferences.autoEnable
        binding.autoEnable.setOnCheckedChangeListener { _, checked ->
            preferences.autoEnable = checked
            updateAutoEnableRange()
        }
        binding.autoEnableFrom.setOnClickListener {
            pickTime(preferences.autoEnableFrom) { preferences.autoEnableFrom = it }
        }
        binding.autoEnableTo.setOnClickListener {
            pickTime(preferences.autoEnableTo) { preferences.autoEnableTo = it }
        }
        updateAutoEnableRange()
    }

    private fun onStatusChanged(status: SleepTimerStatus?) {
        binding.setupContainer.isVisible = status == null
        binding.runningContainer.isVisible = status != null
        updateModeViews()
        if (status == null) {
            return
        }

        binding.remaining.text = status.format(requireContext())
        when (status.mode) {
            SleepTimerMode.TIME -> {
                setupExtendButton(binding.extendFew, R.string.sleep_timer_extend_minutes, 5)
                setupExtendButton(binding.extendSome, R.string.sleep_timer_extend_minutes, 10)
                setupExtendButton(binding.extendMany, R.string.sleep_timer_extend_minutes, 30)
            }

            SleepTimerMode.VIDEOS -> {
                setupExtendButton(binding.extendFew, R.string.sleep_timer_extend_videos, 1)
                setupExtendButton(binding.extendSome, R.string.sleep_timer_extend_videos, 2)
                setupExtendButton(binding.extendMany, R.string.sleep_timer_extend_videos, 3)
            }
        }
    }

    private fun setupExtendButton(button: Button, textRes: Int, amount: Int) {
        button.text = getString(textRes, amount)
        button.setOnClickListener { SleepTimerManager.extend(amount) }
    }

    private fun onStartClicked() {
        val amount = getEnteredAmount()
        if (amount == null) {
            binding.amount.error = getString(R.string.sleep_timer_invalid_amount)
        } else if (!SleepTimerManager.hasPlayer) {
            Toast.makeText(requireContext(), R.string.sleep_timer_no_player, Toast.LENGTH_SHORT)
                .show()
        } else {
            preferences.amount = amount
            SleepTimerManager.start(requireContext())
            dismiss()
        }
    }

    /** Keeps the previous amount if the entered one is not valid. */
    private fun saveEnteredAmount() {
        getEnteredAmount()?.let { preferences.amount = it }
    }

    private fun getEnteredAmount(): Int? =
        binding.amount.text.toString().toIntOrNull()?.takeIf { it > 0 }

    private fun updateModeViews() {
        val mode = SleepTimerManager.status.value?.mode ?: preferences.mode
        binding.shakeToReset.isVisible = mode == SleepTimerMode.TIME
            && ShakeDetector.isSupported(requireContext())
        updateHint()
    }

    private fun updateHint() {
        val videosLeft = SleepTimerManager.videosLeftToPlay
        binding.hint.text = when {
            preferences.mode == SleepTimerMode.TIME ->
                getString(R.string.sleep_timer_counts_while_playing)
            videosLeft != null && (getEnteredAmount() ?: 0) > videosLeft ->
                resources.getQuantityString(
                    R.plurals.sleep_timer_exceeds_queue, videosLeft, videosLeft
                )
            else -> getString(R.string.sleep_timer_ends_with_video)
        }
    }

    private fun updateAutoEnableRange() {
        binding.autoEnableRange.isVisible = preferences.autoEnable
        binding.autoEnableFrom.text = getString(
            R.string.sleep_timer_auto_enable_from, formatMinuteOfDay(preferences.autoEnableFrom)
        )
        binding.autoEnableTo.text = getString(
            R.string.sleep_timer_auto_enable_to, formatMinuteOfDay(preferences.autoEnableTo)
        )
    }

    private fun pickTime(minuteOfDay: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(
            requireContext(),
            { _, hour, minute ->
                onPicked(hour * 60 + minute)
                updateAutoEnableRange()
            },
            minuteOfDay / 60, minuteOfDay % 60, DateFormat.is24HourFormat(requireContext())
        ).show()
    }

    private fun formatMinuteOfDay(minuteOfDay: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
            set(Calendar.MINUTE, minuteOfDay % 60)
        }
        return DateFormat.getTimeFormat(requireContext()).format(calendar.time)
    }

    companion object {
        private const val TAG = "SleepTimerDialog"

        @JvmStatic
        fun show(fragmentManager: FragmentManager) {
            if (!fragmentManager.isStateSaved && fragmentManager.findFragmentByTag(TAG) == null) {
                SleepTimerDialog().show(fragmentManager, TAG)
            }
        }
    }
}
