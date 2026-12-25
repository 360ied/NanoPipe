package org.schabi.newpipe.fragments;

import static android.widget.RelativeLayout.ABOVE;
import static android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM;
import static android.widget.RelativeLayout.ALIGN_PARENT_TOP;
import static android.widget.RelativeLayout.BELOW;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_BOTTOM;
import static com.google.android.material.tabs.TabLayout.INDICATOR_GRAVITY_TOP;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.ActionBar;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapterMenuWorkaround;
import androidx.preference.PreferenceManager;
import androidx.viewpager.widget.ViewPager;

import com.google.android.material.tabs.TabLayout;

import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.FragmentMainBinding;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.fragments.list.search.SearchFragment;
import org.schabi.newpipe.local.bookmark.BookmarkFragment;
import org.schabi.newpipe.local.feed.FeedFragment;
import org.schabi.newpipe.local.subscription.SubscriptionFragment;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.views.ScrollableTabLayout;

import java.util.function.Supplier;

public class MainFragment extends BaseFragment
        implements TabLayout.OnTabSelectedListener, BackPressable {
    private FragmentMainBinding binding;
    private HomeTabsPagerAdapter pagerAdapter;
    private boolean closeToolbarFilterOnIdle = false;

    private SharedPreferences prefs;
    private boolean mainTabsPositionBottom;
    private String mainTabsPositionKey;


    /*//////////////////////////////////////////////////////////////////////////
    // Fragment's LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        mainTabsPositionKey = getString(R.string.main_tabs_position_key);
        mainTabsPositionBottom = prefs.getBoolean(mainTabsPositionKey, false);
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_main, container, false);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);

        binding = FragmentMainBinding.bind(rootView);

        binding.mainTabLayout.setupWithViewPager(binding.pager);
        binding.mainTabLayout.addOnTabSelectedListener(this);
        binding.pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageScrollStateChanged(final int state) {
                if (state == ViewPager.SCROLL_STATE_IDLE && closeToolbarFilterOnIdle) {
                    closeToolbarFilterOnIdle = false;
                    closeToolbarFilterIfOpen();
                }
            }
        });
        binding.mainTabLayout.setTabRippleColor(binding.mainTabLayout.getTabRippleColor()
                .withAlpha(32));

        setupTabs();
        updateTabLayoutPosition();
    }

    @Override
    public void onResume() {
        super.onResume();

        final boolean newMainTabsPosition = prefs.getBoolean(mainTabsPositionKey, false);
        if (mainTabsPositionBottom != newMainTabsPosition) {
            mainTabsPositionBottom = newMainTabsPosition;
            updateTabLayoutPosition();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (binding != null) {
            binding.pager.setAdapter(null);
            binding = null;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Menu
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        if (DEBUG) {
            Log.d(TAG, "onCreateOptionsMenu() called with: "
                    + "menu = [" + menu + "], inflater = [" + inflater + "]");
        }
        inflater.inflate(R.menu.menu_main_fragment, menu);

        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == R.id.action_search) {
            try {
                final int selectedServiceId = ServiceHelper.getSelectedServiceId(activity);
                NavigationHelper.openSearchFragment(getFM(),
                        SearchFragment.getPersistedSearchServiceId(activity, selectedServiceId),
                        "");
            } catch (final Exception e) {
                ErrorUtil.showUiErrorSnackbar(this, "Opening search fragment", e);
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Tabs
    //////////////////////////////////////////////////////////////////////////*/

    private void setupTabs() {
        binding.pager.setOffscreenPageLimit(HomeTab.values().length);
        if (pagerAdapter == null) {
            pagerAdapter = new HomeTabsPagerAdapter(getChildFragmentManager());
        }
        binding.pager.setAdapter(pagerAdapter);
        // if there is a saved state, the tab shown last is restored after this
        binding.pager.setCurrentItem(HomeTab.DEFAULT.ordinal(), false);

        for (final HomeTab homeTab : HomeTab.values()) {
            final TabLayout.Tab tab = binding.mainTabLayout.getTabAt(homeTab.ordinal());
            if (tab != null) {
                tab.setIcon(homeTab.icon);
                tab.setContentDescription(homeTab.title);
            }
        }
        updateTitleForTab(binding.pager.getCurrentItem());
    }

    private void updateTitleForTab(final int tabPosition) {
        setTitle(getString(HomeTab.values()[tabPosition].title));
        final ActionBar actionBar = activity.getSupportActionBar();
        if (actionBar != null && actionBar.getCustomView() != null) {
            // a toolbar filter takes the place of the title, and brings it back when closed
            actionBar.setDisplayShowTitleEnabled(false);
        }
    }

    private void updateTabLayoutPosition() {
        final ScrollableTabLayout tabLayout = binding.mainTabLayout;
        final ViewPager viewPager = binding.pager;
        final boolean bottom = mainTabsPositionBottom;

        final RelativeLayout.LayoutParams tabParams =
                (RelativeLayout.LayoutParams) tabLayout.getLayoutParams();
        final RelativeLayout.LayoutParams pagerParams =
                (RelativeLayout.LayoutParams) viewPager.getLayoutParams();

        tabParams.removeRule(bottom ? ALIGN_PARENT_TOP : ALIGN_PARENT_BOTTOM);
        tabParams.addRule(bottom ? ALIGN_PARENT_BOTTOM : ALIGN_PARENT_TOP);
        pagerParams.removeRule(bottom ? BELOW : ABOVE);
        pagerParams.addRule(bottom ? ABOVE : BELOW, R.id.main_tab_layout);
        tabLayout.setSelectedTabIndicatorGravity(
                bottom ? INDICATOR_GRAVITY_TOP : INDICATOR_GRAVITY_BOTTOM);

        tabLayout.setLayoutParams(tabParams);
        viewPager.setLayoutParams(pagerParams);

        tabLayout.setBackgroundColor(ThemeHelper.resolveColorFromAttr(requireContext(),
                bottom ? android.R.attr.windowBackground : R.attr.colorPrimary));

        final int iconColor = bottom
                ? ThemeHelper.resolveColorFromAttr(requireContext(), android.R.attr.colorAccent)
                : Color.WHITE;
        tabLayout.setTabRippleColor(ColorStateList.valueOf(iconColor).withAlpha(32));
        tabLayout.setTabIconTint(ColorStateList.valueOf(iconColor));
        tabLayout.setSelectedTabIndicatorColor(iconColor);
    }

    @Override
    public void onTabSelected(final TabLayout.Tab selectedTab) {
        if (DEBUG) {
            Log.d(TAG, "onTabSelected() called with: selectedTab = [" + selectedTab + "]");
        }
        // a toolbar filter opened in another tab must not leak into the newly selected tab;
        // closing it is deferred until scrolling has settled to avoid dropping frames
        closeToolbarFilterOnIdle = true;
        updateTitleForTab(selectedTab.getPosition());
    }

    @Override
    public void onTabUnselected(final TabLayout.Tab tab) { }

    @Override
    public void onTabReselected(final TabLayout.Tab tab) {
        if (DEBUG) {
            Log.d(TAG, "onTabReselected() called with: tab = [" + tab + "]");
        }
        updateTitleForTab(tab.getPosition());
    }

    private void closeToolbarFilterIfOpen() {
        if (!isAdded()) {
            return;
        }
        if (activity.getSupportActionBar() == null
                || activity.getSupportActionBar().getCustomView() == null) {
            return;
        }
        for (final Fragment child : getChildFragmentManager().getFragments()) {
            if (child instanceof BackPressable) {
                ((BackPressable) child).onBackPressed();
            }
        }
    }

    @Override
    public boolean onBackPressed() {
        // delegate to the currently shown tab
        for (final Fragment child : getChildFragmentManager().getFragments()) {
            if (child instanceof BackPressable && child.isResumed()
                    && ((BackPressable) child).onBackPressed()) {
                return true;
            }
        }
        return false;
    }

    private enum HomeTab {
        SUBSCRIPTIONS(R.string.tab_subscriptions, R.drawable.ic_tv, SubscriptionFragment::new),
        WHATS_NEW(R.string.fragment_feed_title, R.drawable.ic_rss_feed, FeedFragment::new),
        BOOKMARKS(R.string.tab_bookmarks, R.drawable.ic_bookmark, BookmarkFragment::new);

        /** In the middle, so that every other tab is one swipe away. */
        private static final HomeTab DEFAULT = WHATS_NEW;

        @StringRes
        private final int title;
        @DrawableRes
        private final int icon;
        private final Supplier<BaseFragment> fragmentSupplier;

        HomeTab(@StringRes final int title, @DrawableRes final int icon,
                final Supplier<BaseFragment> fragmentSupplier) {
            this.title = title;
            this.icon = icon;
            this.fragmentSupplier = fragmentSupplier;
        }
    }

    private static final class HomeTabsPagerAdapter
            extends FragmentStatePagerAdapterMenuWorkaround {
        private HomeTabsPagerAdapter(final FragmentManager fragmentManager) {
            super(fragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
        }

        @NonNull
        @Override
        public Fragment getItem(final int position) {
            final BaseFragment fragment = HomeTab.values()[position].fragmentSupplier.get();
            fragment.useAsFrontPage(true);
            return fragment;
        }

        @Override
        public int getCount() {
            return HomeTab.values().length;
        }
    }
}
