package org.schabi.newpipe.local.subscription.item

import android.view.View
import androidx.appcompat.widget.SearchView
import com.xwray.groupie.viewbinding.BindableItem
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.SubscriptionsHeaderBinding

/** The title of the list of subscriptions, next to a field to search in them. */
class SubscriptionsHeaderItem(
    private val searchListener: (String) -> Unit
) : BindableItem<SubscriptionsHeaderBinding>() {

    private var currentQuery = ""

    fun updateSearchQuery(query: String) {
        currentQuery = query
        notifyChanged()
    }

    override fun getLayout(): Int = R.layout.subscriptions_header

    override fun bind(viewBinding: SubscriptionsHeaderBinding, position: Int) {
        val searchView = viewBinding.subscriptionSearch
        // showing the current query must not be mistaken for an input
        searchView.setOnQueryTextListener(null)
        if (searchView.query.toString() != currentQuery) {
            searchView.setQuery(currentQuery, false)
        }

        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = true

            override fun onQueryTextChange(newText: String?): Boolean {
                val query = newText.orEmpty()
                currentQuery = query
                searchListener(query)
                return true
            }
        })
    }

    override fun initializeViewBinding(view: View) = SubscriptionsHeaderBinding.bind(view)
}
