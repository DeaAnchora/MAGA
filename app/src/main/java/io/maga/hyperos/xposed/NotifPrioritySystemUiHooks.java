package io.maga.hyperos.xposed;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService.Ranking;
import android.service.notification.StatusBarNotification;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import io.maga.hyperos.notif.NotificationPriorityPolicy;
import io.maga.hyperos.notif.SecurePrefs;

import static io.maga.hyperos.notif.NotifPriorityStore.IMPORTANCE;
import static io.maga.hyperos.notif.NotifPriorityStore.LIST;
import static io.maga.hyperos.notif.NotifPriorityStore.PIN;

final class NotifPrioritySystemUiHooks {
    private static final String PREFIX = "com.android.systemui.statusbar.notification.";
    private static final String COLLECTION = PREFIX + "collection.";
    private static final String PREV_AMBIENT = "prevAmbient";

    private final Class<?> listEntry, fallback;
    private final Field top, entries, attach, section, sbn;
    private final Method representative, getSbn;
    private final RebuildAccess rebuild;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<Class<?>> installed = new HashSet<>();
    private final Set<String> warnings = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Build> current = new ThreadLocal<>();
    private final ThreadLocal<Boolean> ambientOverride = new ThreadLocal<>();
    private volatile Set<String> cache = Set.of();
    private volatile boolean importanceEnabled = true;
    private volatile WeakReference<Object> builderRef = new WeakReference<>(null);
    private boolean observing;

    private static final class Build {
        final Object builder, comparator;
        final Set<String> pins;
        final Map<Object, Object> sections = new IdentityHashMap<>();
        final Set<Object> pinned = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean indexed, failed;

        Build(Object builder, Object comparator, Set<String> pins) {
            this.builder = builder;
            this.comparator = comparator;
            this.pins = pins;
        }
    }

    private static final class RebuildAccess {
        final Field pipelineState, state;
        final Method rebuildIfBefore;

        RebuildAccess(Class<?> builder) {
            pipelineState = field(builder, "mPipelineState");
            state = field(pipelineState.getType(), "mState");
            rebuildIfBefore = XposedHelpers.findMethodExact(builder, "rebuildListIfBefore", int.class);
        }
    }

    private void warn(String step, Throwable error) {
        if (warnings.add(step)) {
            XposedBridge.log("MAGA/notif: " + step + " (" + error.getClass().getSimpleName() + ")");
        }
    }

    private static Field field(Class<?> owner, String name) {
        return XposedHelpers.findField(owner, name);
    }

    private static Field optional(Class<?> owner, String name) {
        try {
            return field(owner, name);
        } catch (NoSuchFieldError ignored) {
            return null;
        }
    }

    NotifPrioritySystemUiHooks(ClassLoader loader) throws Exception {
        Class<?> builder = loader.loadClass(COLLECTION + "ShadeListBuilder");
        Class<?> notification = loader.loadClass(COLLECTION + "NotificationEntry");
        listEntry = loader.loadClass(COLLECTION + "ListEntry");
        top = optional(builder, "mTopLevelComparator");
        entries = field(builder, "mNotifList");
        fallback = XposedHelpers.findClassIfExists(COLLECTION + "ShadeListBuilder$$ExternalSyntheticLambda1", loader);
        // findField walks superclasses: PipelineEntry owns attachState on HyperOS 4.
        attach = field(listEntry, "attachState");
        section = field(attach.getType(), "section");
        representative = XposedHelpers.findMethodExact(listEntry, "getRepresentativeEntry");
        sbn = optional(notification, "mSbn");
        getSbn = sbn == null ? XposedHelpers.findMethodExact(notification, "getSbn") : null;

        RebuildAccess rebuildAccess = null;
        try {
            rebuildAccess = new RebuildAccess(builder);
        } catch (Throwable error) {
            warn("shade rebuild install", error);
        }
        rebuild = rebuildAccess;

        XposedHelpers.findAndHookMethod(builder, "buildList", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                p.setObjectExtra("previous", current.get());
                current.remove();
                try {
                    Set<String> pins = cache;
                    if (!pins.isEmpty()) {
                        current.set(new Build(p.thisObject, top == null ? null : top.get(p.thisObject), pins));
                    }
                } catch (Throwable error) {
                    warn("build", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                Build previous = (Build) p.getObjectExtra("previous");
                if (previous == null) current.remove();
                else current.set(previous);
            }
        });
        XposedBridge.hookAllConstructors(builder, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable()) return;
                builderRef = new WeakReference<>(p.thisObject);
                try {
                    Object comparator = top == null ? null : top.get(p.thisObject);
                    install(comparator != null ? comparator.getClass() : fallback);
                } catch (Throwable error) {
                    warn("comparator install", error);
                }
                try {
                    observe();
                } catch (Throwable error) {
                    warn("config observer", error);
                }
            }
        });
        try {
            installAmbient(loader, notification);
        } catch (Throwable error) {
            warn("ambient icon hook install", error);
        }
    }

    private void installAmbient(ClassLoader loader, Class<?> notification) throws ClassNotFoundException {
        Class<?> store = loader.loadClass(PREFIX + "domain.interactor.ActiveNotificationsStoreBuilder");
        Field provider = field(store, "sectionStyleProvider");
        Field lowPriority = field(provider.getType(), "lowPrioritySections");
        Field rankingField = optional(notification, "mRanking");
        Method getRanking = rankingField == null ? XposedHelpers.findMethodExact(notification, "getRanking") : null;
        XposedHelpers.findAndHookMethod(store, "toModel", notification, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                p.setObjectExtra(PREV_AMBIENT, ambientOverride.get());
                // A nested call must not inherit the outer entry's override.
                ambientOverride.set(Boolean.FALSE);
                if (!importanceEnabled) return;
                try {
                    Object entry = p.args[0];
                    Object rawRanking = rankingField == null ? getRanking.invoke(entry) : rankingField.get(entry);
                    if (!(rawRanking instanceof Ranking ranking) || !NotificationPriorityPolicy.shouldForceAmbient(
                            true, ranking.getImportance(), ranking.isAmbient())) return;

                    Object style = provider.get(p.thisObject);
                    Object rawSet = lowPriority.get(style);
                    if (!AmbientOverrideSet.isWrapped(rawSet)) {
                        Set<?> delegate = rawSet == null ? Collections.emptySet() : (Set<?>) rawSet;
                        lowPriority.set(style, new AmbientOverrideSet(delegate, ambientOverride));
                    }
                    // Let the original method compute isAmbient before its existingModels comparison.
                    ambientOverride.set(Boolean.TRUE);
                } catch (Throwable error) {
                    warn("ambient icon model", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                Boolean previous = (Boolean) p.getObjectExtra(PREV_AMBIENT);
                if (previous == null) ambientOverride.remove();
                else ambientOverride.set(previous);
            }
        });
        XposedBridge.log("MAGA/notif: ambient icon hook ready");
    }

    private synchronized void observe() {
        if (observing) return;
        Context context = AndroidAppHelper.currentApplication();
        if (context == null) throw new IllegalStateException("Application not available");
        var resolver = context.getContentResolver();
        var observer = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean ignored) {
                refresh(context);
                scheduleShadeRebuild();
            }
        };
        try {
            for (String key : new String[]{LIST, PIN, IMPORTANCE}) {
                resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer);
            }
        } catch (Throwable error) {
            resolver.unregisterContentObserver(observer);
            throw error;
        }
        observing = true;
        refresh(context);
    }

    private void refresh(Context context) {
        try {
            cache = SecurePrefs.on(context, PIN) ? SecurePrefs.pins(context) : Set.of();
        } catch (Throwable error) {
            cache = Set.of();
            warn("pin config", error);
        }
        try {
            importanceEnabled = SecurePrefs.on(context, IMPORTANCE);
        } catch (Throwable error) {
            importanceEnabled = false;
            warn("importance config", error);
        }
    }

    private void scheduleShadeRebuild() {
        try {
            if (Looper.myLooper() == mainHandler.getLooper()) rebuildShadeIfIdle(true);
            else mainHandler.post(() -> rebuildShadeIfIdle(true));
        } catch (Throwable error) {
            warn("shade rebuild schedule", error);
        }
    }

    private void rebuildShadeIfIdle(boolean retry) {
        try {
            Object builder = builderRef.get();
            if (builder == null || rebuild == null) return;
            if (rebuild.state.getInt(rebuild.pipelineState.get(builder)) == 0) {
                rebuild.rebuildIfBefore.invoke(builder, 0);
            } else if (retry) {
                mainHandler.post(() -> rebuildShadeIfIdle(false));
            }
        } catch (Throwable error) {
            warn("shade rebuild", error);
        }
    }

    private synchronized void install(Class<?> comparator) throws Exception {
        if (comparator == null || installed.contains(comparator)) return;
        Method compare = comparator.getDeclaredMethod("compare", Object.class, Object.class);
        XposedBridge.hookMethod(compare, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                Build b = current.get();
                if (b == null || b.failed || (b.comparator != null && b.comparator != p.thisObject)) return;
                try {
                    // Index the populated top-level list before replacing any comparison result.
                    if (!b.indexed) index(b);
                    Object a = p.args[0], d = p.args[1];
                    Object s = b.sections.get(a);
                    if (s == null) return;
                    int n = NotificationPriorityPolicy.orderPinned(s, b.sections.get(d),
                            b.pinned.contains(a), b.pinned.contains(d));
                    if (n != 0) p.setResult(n);
                } catch (Throwable error) {
                    b.failed = true;
                    warn("compare", error);
                }
            }
        });
        installed.add(comparator);
        XposedBridge.log("MAGA/notif: comparator " + comparator.getName());
    }

    private void index(Build b) throws Exception {
        for (Object entry : (List<?>) entries.get(b.builder)) {
            if (entry == null || !attach.getDeclaringClass().isInstance(entry)) continue;
            Object state = attach.get(entry);
            Object s = state == null ? null : section.get(state);
            if (s == null) continue;
            b.sections.put(entry, s);
            // BundleEntry participates as unpinned; only ListEntry has a representative.
            if (!listEntry.isInstance(entry)) continue;
            Object rep = representative.invoke(entry);
            Object raw = rep == null ? null : (sbn == null ? getSbn.invoke(rep) : sbn.get(rep));
            if (raw instanceof StatusBarNotification item
                    && UserHandle.getUserHandleForUid(0).equals(item.getUser())
                    && item.getPackageName() != null && b.pins.contains(item.getPackageName())) {
                b.pinned.add(entry);
            }
        }
        b.indexed = true;
    }
}
