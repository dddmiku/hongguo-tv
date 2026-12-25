package cn.hongguo.tv.update;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.cache.PlayerPreferences;

/**
 * 将纯状态机 {@link UpdateMonitor} 接入 Android 前台生命周期。
 *
 * 只有应用至少有一个 Activity 处于 started 状态时才调度网络检查；进程退后台立即停止。
 * 播放页等页面没有注册 PromptSink，因此检查结果只挂起，回到 MainActivity 才展示。
 */
public final class UpdateMonitorRuntime {

    private static final String TAG = "HgUpdate";
    private static final String PREFS = "hg_update_state";
    private static final String KEY_LAST_SUCCESS = "last_success_at";
    private static final String KEY_NEXT_ATTEMPT = "next_attempt_at";
    private static final String KEY_FAILURES = "failures";
    private static final String KEY_SEEN = "last_seen_key";
    private static final String KEY_PROMPTED = "last_prompted_key";

    public interface PromptSink {
        void onUpdateBadge(boolean available);

        void onAutoUpdatePrompt(Updater.Result result);
    }

    interface Checker {
        Updater.Result check(Context context);
    }

    private static volatile UpdateMonitorRuntime instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "tv-update-monitor");
        thread.setDaemon(true);
        return thread;
    });
    private UpdateMonitor monitor;
    private volatile Checker checker = Updater::check;
    private final Runnable checkRunnable = this::runScheduledCheck;
    private final WeakReference<Activity> noActivity = new WeakReference<>(null);

    private int startedCount;
    private boolean foreground;
    private boolean scheduled;
    private WeakReference<Activity> resumed = noActivity;
    private WeakReference<Activity> attached = noActivity;
    private PromptSink sink;

    private UpdateMonitorRuntime(Context context) {
        app = context.getApplicationContext();
        monitor = new UpdateMonitor(System::currentTimeMillis, new PrefsStore(app));
        if (app instanceof Application) {
            ((Application) app).registerActivityLifecycleCallbacks(new ForegroundCallbacks());
        }
    }

    public static UpdateMonitorRuntime get(Context context) {
        UpdateMonitorRuntime current = instance;
        if (current != null) return current;
        synchronized (UpdateMonitorRuntime.class) {
            current = instance;
            if (current == null) {
                current = new UpdateMonitorRuntime(context);
                instance = current;
            }
            return current;
        }
    }

    /** 在 Application.onCreate 中调用一次，提前注册前台生命周期回调。 */
    public static void install(Context context) {
        get(context);
    }

    public void attach(Activity activity, PromptSink promptSink) {
        attached = new WeakReference<>(activity);
        sink = promptSink;
        monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
        deliverBadge();
        deliverPendingPrompt();
        checkIfDue();
    }

    public void detach(Activity activity) {
        if (attached.get() == activity) {
            attached = noActivity;
            sink = null;
        }
    }

    /** 设置页切换自动更新开关后调用，立即应用开关并重排调度。 */
    public void refreshSettings() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::refreshSettings);
            return;
        }
        cancelScheduled();
        if (foreground) scheduleFromState();
    }

    /** 手动检查完成后同步去重与红点状态，避免返回首页再弹一次。 */
    public void recordManualResult(Updater.Result result) {
        monitor.recordManualResult(result);
        deliverBadge();
    }

    /** 仅同包设备测试用于替换网络请求；传 null 恢复真实检查器。 */
    void setCheckerForTest(Checker replacement) {
        checker = replacement == null ? Updater::check : replacement;
    }

    void resetMonitorForTest() {
        cancelScheduled();
        monitor = new UpdateMonitor(System::currentTimeMillis, new PrefsStore(app));
        monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
    }

    private void onForeground() {
        foreground = true;
        scheduleFromState();
    }

    private void onBackground() {
        foreground = false;
        cancelScheduled();
        attached = noActivity;
        sink = null;
    }

    private void scheduleFromState() {
        if (!foreground) {
            cancelScheduled();
            return;
        }
        monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
        long delay = monitor.nextCheckDelayMs();
        if (delay < 0) {
            cancelScheduled();
            return;
        }
        schedule(delay);
    }

    private void checkIfDue() {
        if (!foreground) return;
        monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
        if (!monitor.shouldCheck()) return;
        cancelScheduled();
        runScheduledCheck();
    }

    private void schedule(long delayMs) {
        cancelScheduled();
        scheduled = true;
        main.postDelayed(checkRunnable, Math.max(0L, delayMs));
    }

    private void cancelScheduled() {
        main.removeCallbacks(checkRunnable);
        scheduled = false;
    }

    private void runScheduledCheck() {
        scheduled = false;
        if (!foreground) return;
        monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
        if (!monitor.shouldCheck()) {
            scheduleFromState();
            return;
        }
        if (!hasInternet()) {
            if (monitor.beginCheck()) monitor.completeCheck(null);
            scheduleFromState();
            return;
        }
        if (!monitor.beginCheck()) {
            scheduleFromState();
            return;
        }
        worker.execute(() -> {
            Updater.Result result;
            try {
                result = checker.check(app);
            } catch (Throwable error) {
                Log.w(TAG, "自动更新检查异常");
                result = null;
            }
            final Updater.Result completed = result;
            main.post(() -> {
                monitor.completeCheck(completed);
                deliverBadge();
                deliverPendingPrompt();
                scheduleFromState();
            });
        });
    }

    private void deliverBadge() {
        PromptSink current = sink;
        if (current != null) current.onUpdateBadge(monitor.availableUpdate() != null);
    }

    private void deliverPendingPrompt() {
        PromptSink current = sink;
        Activity host = attached.get();
        if (!foreground || current == null || host == null || host != resumed.get()) return;
        Updater.Result result = monitor.takeAutoPrompt(true);
        if (result != null) current.onAutoUpdatePrompt(result);
    }

    private boolean hasInternet() {
        try {
            ConnectivityManager manager = (ConnectivityManager) app.getSystemService(
                    Context.CONNECTIVITY_SERVICE);
            if (manager == null) return true;
            Network network = manager.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            return capabilities != null
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable error) {
            return true;
        }
    }

    private final class ForegroundCallbacks implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityCreated(Activity activity, Bundle saved) {
        }

        @Override public void onActivityStarted(Activity activity) {
            startedCount++;
            if (startedCount == 1) onForeground();
        }

        @Override public void onActivityResumed(Activity activity) {
            resumed = new WeakReference<>(activity);
            if (activity == attached.get()) {
                monitor.setEnabled(PlayerPreferences.autoCheckUpdate(app));
                deliverBadge();
                deliverPendingPrompt();
                checkIfDue();
            }
        }

        @Override public void onActivityPaused(Activity activity) {
            if (resumed.get() == activity) resumed = noActivity;
            if (attached.get() == activity) detach(activity);
        }

        @Override public void onActivityStopped(Activity activity) {
            if (startedCount > 0) startedCount--;
            if (startedCount == 0) onBackground();
        }

        @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override public void onActivityDestroyed(Activity activity) {
            if (attached.get() == activity) detach(activity);
            if (resumed.get() == activity) resumed = noActivity;
        }
    }

    private static final class PrefsStore implements UpdateMonitor.Store {
        private final SharedPreferences prefs;

        PrefsStore(Context context) {
            prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }

        @Override public UpdateMonitor.State load() {
            UpdateMonitor.State state = new UpdateMonitor.State();
            state.lastSuccessAt = prefs.getLong(KEY_LAST_SUCCESS, 0L);
            state.nextAttemptAt = prefs.getLong(KEY_NEXT_ATTEMPT, 0L);
            state.failures = prefs.getInt(KEY_FAILURES, 0);
            state.lastSeenKey = prefs.getString(KEY_SEEN, "");
            state.lastPromptedKey = prefs.getString(KEY_PROMPTED, "");
            return state;
        }

        @Override public void save(UpdateMonitor.State state) {
            prefs.edit()
                    .putLong(KEY_LAST_SUCCESS, state.lastSuccessAt)
                    .putLong(KEY_NEXT_ATTEMPT, state.nextAttemptAt)
                    .putInt(KEY_FAILURES, state.failures)
                    .putString(KEY_SEEN, state.lastSeenKey)
                    .putString(KEY_PROMPTED, state.lastPromptedKey)
                    .apply();
        }
    }
}
