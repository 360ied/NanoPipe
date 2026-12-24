package org.schabi.newpipe.local.feed

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import org.schabi.newpipe.R
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.local.feed.service.FeedLoadService.RequestException

/** Offers to unsubscribe from channels which are gone, one dialog after the other. */
class UnavailableChannelsPrompt(
    private val context: Context,
    private val repository: DatabaseFeedRepository
) {
    private var dialog: AlertDialog? = null
    private var lookup: Disposable? = null

    /** @param onDone called once the user went through all [errors] or doesn't want to anymore */
    fun show(errors: List<RequestException>, onDone: () -> Unit) {
        dismiss()
        val error = errors.firstOrNull() ?: return onDone()
        val showNext = { show(errors.drop(1), onDone) }
        lookup = repository.subscription(error.subscriptionId)
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { showDialog(it, error.cause, showNext, onDone) },
                { showNext() },
                { showNext() } // unsubscribed in the meantime
            )
    }

    /** Closes the current dialog without considering the prompt done. */
    fun dismiss() {
        lookup?.dispose()
        lookup = null
        dialog?.dismiss()
        dialog = null
    }

    private fun showDialog(
        subscription: SubscriptionEntity,
        cause: Throwable?,
        showNext: () -> Unit,
        onDone: () -> Unit
    ) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val fastModeKey = context.getString(R.string.feed_use_dedicated_fetch_method_key)
        val builder = AlertDialog.Builder(context)
            .setTitle(R.string.feed_load_error)
            .setPositiveButton(R.string.unsubscribe) { _, _ ->
                repository.unsubscribe(subscription).subscribe()
                showNext()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onDone() }
            .setOnCancelListener { onDone() }

        var message = context.getString(R.string.feed_load_error_account_info, subscription.name)
        if (cause is AccountTerminatedException) {
            message += "\n" + context.getString(R.string.feed_load_error_terminated_new)
        } else if (preferences.getBoolean(fastModeKey, false)) {
            message += "\n" + context.getString(R.string.feed_load_error_fast_unknown)
            builder.setNeutralButton(R.string.feed_use_dedicated_fetch_method_disable_button) { _, _ ->
                preferences.edit { putBoolean(fastModeKey, false) }
                onDone()
            }
        } else if (!cause?.message.isNullOrEmpty()) {
            message += "\n" + cause.message
        }
        dialog = builder.setMessage(message).show()
    }
}
