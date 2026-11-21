package app.morphe.extension.newx.misc;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AuthenticatorDescription;
import android.content.Context;
import android.os.SystemClock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.crimera.settings.StringSetSetting;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Utils;

/**
 * Likes a post once a download of its media has actually started. The like goes through X's own
 * post-actions repository, with the same call its like button makes.
 */
@SuppressWarnings("unused")
public final class AutoLikeDownloads {
    private static final String DISABLED_ACCOUNTS_KEY =
            "newx.content.inline_download.auto_like_disabled_accounts";

    // X's own keys; the patch fails when the app no longer declares them.
    private static final String CURRENT_USER_ID_KEY = "current_user_id";
    private static final String ACCOUNT_USER_ID_KEY = "account_user_id";
    private static final String ACCOUNT_USERNAME_KEY = "com.twitter.android.username";

    // Each account session has its own repository, which stops working once the session ends.
    private static final Map<Long, Object> REPOSITORIES = new ConcurrentHashMap<>();
    private static volatile Object lastRepository;
    // Inline downloads only carry their filename context to the point they are queued.
    private static final Map<Object, Object> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    // The post model only shows the like after a round trip; never like it twice as the same account.
    private static final Map<Object, Long> LIKED = Collections.synchronizedMap(new WeakHashMap<>());

    // Like buttons drawn as not liked, by the state that makes X play the like animation.
    private static final Map<Object, Boolean> UNLIKED_BUTTONS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final long ANIMATION_WINDOW_MS = 5_000;
    private static volatile long animateUntil;

    private AutoLikeDownloads() {
    }

    static void remember(Object presenter) {
        if (presenter == null || !patched()) return;
        try {
            Object repository = getPostActionRepository(presenter);
            if (repository == null || repository == lastRepository) return;
            REPOSITORIES.put(getAccountId(repository), repository);
            lastRepository = repository;
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Failed to read the NewX post-actions repository", exception);
        }
    }

    /** Links an inline download's filename context to its post until a file is queued. */
    static void track(Object postContext, Object post) {
        if (postContext != null && post != null && patched()) PENDING.put(postContext, post);
    }

    /** A file of the tracked inline download was queued or saved. */
    static void downloaded(Object postContext) {
        Object post = takePending(postContext);
        if (post != null) like(post);
    }

    static Object takePending(Object postContext) {
        return postContext == null ? null : PENDING.remove(postContext);
    }

    /** One of X's own download buttons saved media of this timeline or contextual post. */
    static void nativeDownloaded(Object post, boolean contextualPost) {
        if (post == null || !patched()) return;
        try {
            like(contextualPost ? post : InlineDownloadButton.contextualPostOf(post));
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Failed to resolve the downloaded NewX post", exception);
        }
    }

    private static void like(Object post) {
        if (post == null) return;
        try {
            long currentUserId = currentUserId();
            Object repository = currentUserId > 0 ? REPOSITORIES.get(currentUserId) : lastRepository;
            if (repository == null) {
                NewXLogger.printInfo(() -> "Auto-like skipped: no post-actions repository seen yet");
                return;
            }
            Long accountId = getAccountId(repository);
            if (!isEnabled(accountId.toString())) return;
            Object entries = getInlineActionEntries(InlineDownloadButton.canonicalPostOf(post));
            if (hasUnlike(entries) || accountId.equals(LIKED.put(post, accountId))) return;
            animateUntil = SystemClock.elapsedRealtime() + ANIMATION_WINDOW_MS;
            likePost(repository, post);
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Failed to like the downloaded NewX post", exception);
        }
    }

    /**
     * Injection point, whenever a like button is drawn. X only animates a like that was tapped on
     * the button itself, so start the animation when an auto-like turns a drawn button to liked.
     */
    public static void onLikeButton(Object animating, boolean liked) {
        if (!liked) {
            UNLIKED_BUTTONS.put(animating, Boolean.TRUE);
        } else if (UNLIKED_BUTTONS.remove(animating) != null && SystemClock.elapsedRealtime() < animateUntil) {
            NewXUtils.runOnUiThread(() -> setState(animating, Boolean.TRUE));
        }
    }

    private static long currentUserId() {
        Context context = Utils.getContext();
        return context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE)
                .getLong(CURRENT_USER_ID_KEY, -1);
    }

    /** User id to handle of every account logged in to this app. */
    static Map<String, String> accounts(Context context) {
        AccountManager manager = AccountManager.get(context);
        Map<String, String> accounts = new LinkedHashMap<>();
        for (AuthenticatorDescription authenticator : manager.getAuthenticatorTypes()) {
            if (!context.getPackageName().equals(authenticator.packageName)) continue;
            for (Account account : manager.getAccountsByType(authenticator.type)) {
                String id = manager.getUserData(account, ACCOUNT_USER_ID_KEY);
                if (id == null) continue;
                String username = manager.getUserData(account, ACCOUNT_USERNAME_KEY);
                accounts.put(id, username != null ? username : account.name);
            }
        }
        return accounts;
    }

    public static StringSetSetting disabledAccounts() {
        return Holder.DISABLED_ACCOUNTS;
    }

    static boolean isEnabled(String accountId) {
        return !disabledAccounts().get().contains(accountId);
    }

    static void setEnabled(String accountId, boolean enabled) {
        disabledAccounts().save(withAccount(disabledAccounts().get(), accountId, !enabled));
    }

    static Set<String> withAccount(Set<String> accounts, String accountId, boolean present) {
        Set<String> updated = new LinkedHashSet<>(accounts);
        if (present) updated.add(accountId);
        else updated.remove(accountId);
        return Collections.unmodifiableSet(updated);
    }

    private static final class Holder {
        private static final StringSetSetting DISABLED_ACCOUNTS =
                new StringSetSetting(DISABLED_ACCOUNTS_KEY, Collections.emptySet(), false);
    }

    /** A liked post offers Unfavorite where an unliked one offers Favorite. */
    static boolean hasUnlike(Object entries) {
        if (!(entries instanceof Iterable<?> actions)) return false;
        for (Object action : actions) {
            if (action != null && "Unfavorite".equals(InlineActionFilter.inlineActionName(action))) return true;
        }
        return false;
    }

    // Bridges below are filled in at patch time.

    private static boolean patched() {
        return false;
    }

    private static Object getPostActionRepository(Object presenter) {
        throw unpatchedBridge("getPostActionRepository");
    }

    private static long getAccountId(Object repository) {
        throw unpatchedBridge("getAccountId");
    }

    private static Object getInlineActionEntries(Object canonicalPost) {
        throw unpatchedBridge("getInlineActionEntries");
    }

    private static void likePost(Object repository, Object post) {
        throw unpatchedBridge("likePost");
    }

    private static void setState(Object state, Object value) {
        throw unpatchedBridge("setState");
    }

    private static IllegalStateException unpatchedBridge(String name) {
        return new IllegalStateException("NewX auto-like bridge was not patched: " + name);
    }
}
