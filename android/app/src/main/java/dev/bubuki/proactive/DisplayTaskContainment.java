package dev.bubuki.proactive;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.res.Resources;
import android.graphics.Rect;
import android.hardware.display.VirtualDisplay;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Strict task containment & ATM reflection helpers isolating VirtualDisplay tasks from physical Display 0 & phone freeform windows. */
@android.annotation.SuppressLint({"PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi"})
final class DisplayTaskContainment {
    volatile int baselineMainTaskId = -1;
    volatile String baselineMainPkg = "";
    volatile String baselineMainComponent = "";
    volatile String baselineVirtualTopPkg = "";
    volatile long lastVirtualActionUptime = 0L;
    volatile int lastPromotedTaskId = -1;
    volatile String lastPromotedPkg = "";
    volatile int prePromoteMainTaskId = -1;
    volatile String prePromoteMainPkg = "";
    volatile String prePromoteMainComponent = "";
    volatile boolean containmentSuspended = false;
    final Set<Integer> preActionMainTaskIds = Collections.synchronizedSet(new HashSet<>());

    private static final int ACTIVITY_TYPE_HOME = 2;
    private static final int ACTIVITY_TYPE_RECENTS = 3;

    private static Object getFieldOrMethod(Object obj, String fieldName, String methodName) {
        if (obj == null) return null;
        try {
            Field f = obj.getClass().getField(fieldName);
            Object v = f.get(obj);
            if (v != null) return v;
        } catch (Throwable ignored) {}
        try {
            Method m = obj.getClass().getMethod(methodName);
            Object v = m.invoke(obj);
            if (v != null) return v;
        } catch (Throwable ignored) {}
        return null;
    }

    static int getTaskActivityType(Object taskInfo) {
        if (taskInfo == null) return 0;
        try {
            Object cfg = getFieldOrMethod(taskInfo, "configuration", "getConfiguration");
            if (cfg != null) {
                Object winCfg = getFieldOrMethod(cfg, "windowConfiguration", "getWindowConfiguration");
                if (winCfg != null) {
                    Object type = winCfg.getClass().getMethod("getActivityType").invoke(winCfg);
                    if (type instanceof Integer) return (Integer) type;
                }
            }
        } catch (Throwable ignored) {}
        try {
            Object topType = getFieldOrMethod(taskInfo, "topActivityType", "getActivityType");
            if (topType instanceof Integer) return (Integer) topType;
        } catch (Throwable ignored) {}
        return 0;
    }

    static boolean isHomeOrLauncherTask(Object taskInfo) {
        if (taskInfo == null) return true;
        int actType = getTaskActivityType(taskInfo);
        if (actType == ACTIVITY_TYPE_HOME || actType == ACTIVITY_TYPE_RECENTS) return true;
        try {
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            ComponentName top = (ComponentName) taskInfoCls.getField("topActivity").get(taskInfo);
            ComponentName base = (ComponentName) taskInfoCls.getField("baseActivity").get(taskInfo);
            String pkg = top != null ? top.getPackageName() : (base != null ? base.getPackageName() : "");
            return isHomeOrLauncherPackage(pkg);
        } catch (Throwable ignored) {}
        return false;
    }

    static Object findTopFullscreenTaskOnDisplay(Object atm, int targetDisplayId) {
        if (atm == null || targetDisplayId < 0) return null;
        try {
            Field displayField = Class.forName("android.app.TaskInfo").getField("displayId");
            Object firstNonFloating = null;
            for (Object t : queryTasksOnDisplay(atm, targetDisplayId)) {
                if (t == null || displayField.getInt(t) != targetDisplayId) continue;
                if (isFloatingOrMultiWindowTask(t)) continue;
                if (firstNonFloating == null) firstNonFloating = t;
                if (isTaskVisible(t)) return t;
            }
            return firstNonFloating;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isTaskTopFullscreenOnDisplay(Object atm, int taskId, int targetDisplayId) {
        if (atm == null || taskId <= 0 || targetDisplayId < 0) return false;
        try {
            Object top = findTopFullscreenTaskOnDisplay(atm, targetDisplayId);
            if (top == null) return false;
            return Class.forName("android.app.TaskInfo").getField("taskId").getInt(top) == taskId;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isMainDisplayAtHome(Object atm) {
        if (atm == null) return false;
        Object top = findTopFullscreenTaskOnDisplay(atm, Display.DEFAULT_DISPLAY);
        if (top != null) return isHomeOrLauncherTask(top);
        return isHomeOrLauncherPackage(DisplayInputHelper.topPackageOnDisplay(Display.DEFAULT_DISPLAY));
    }

    static int getTaskWindowingMode(Object taskInfo) {
        if (taskInfo == null) return 0;
        try {
            Object cfg = getFieldOrMethod(taskInfo, "configuration", "getConfiguration");
            if (cfg == null) return 0;
            Object winCfg = getFieldOrMethod(cfg, "windowConfiguration", "getWindowConfiguration");
            if (winCfg == null) return 0;
            Object mode = winCfg.getClass().getMethod("getWindowingMode").invoke(winCfg);
            return (mode instanceof Integer) ? (Integer) mode : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static boolean isFloatingOrMultiWindowTask(Object taskInfo) {
        if (taskInfo == null) return false;
        int mode = getTaskWindowingMode(taskInfo);
        // 1 = WINDOWING_MODE_FULLSCREEN, 0 = UNDEFINED; 2 = PINNED(PiP), 3/4/6 = SPLIT/MULTI, 5 = FREEFORM, >=100 = OEM freeform
        if (mode >= 2) return true;
        if (mode == 0) {
            try {
                Object cfg = getFieldOrMethod(taskInfo, "configuration", "getConfiguration");
                if (cfg != null) {
                    Object winCfg = getFieldOrMethod(cfg, "windowConfiguration", "getWindowConfiguration");
                    if (winCfg != null) {
                        Object b = winCfg.getClass().getMethod("getBounds").invoke(winCfg);
                        if (b instanceof Rect) {
                            Rect r = (Rect) b;
                            DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
                            if (!r.isEmpty() && dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                                int maxW = Math.max(dm.widthPixels, dm.heightPixels);
                                int minW = Math.min(dm.widthPixels, dm.heightPixels);
                                int bw = Math.min(r.width(), r.height());
                                int bh = Math.max(r.width(), r.height());
                                if (bw < (minW * 88) / 100 && bh < (maxW * 88) / 100) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    static boolean isTaskVisible(Object taskInfo) {
        if (taskInfo == null) return false;
        try {
            Object vis = taskInfo.getClass().getField("isVisible").get(taskInfo);
            if (vis instanceof Boolean) return (Boolean) vis;
        } catch (Throwable ignored) {}
        try {
            Object vis = taskInfo.getClass().getMethod("isVisible").invoke(taskInfo);
            if (vis instanceof Boolean) return (Boolean) vis;
        } catch (Throwable ignored) {}
        try {
            Object vis = taskInfo.getClass().getField("isVisibleRequested").get(taskInfo);
            if (vis instanceof Boolean) return (Boolean) vis;
        } catch (Throwable ignored) {}
        try {
            Object foc = taskInfo.getClass().getField("isFocused").get(taskInfo);
            if (foc instanceof Boolean && (Boolean) foc) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    void onBeforeVirtualInteraction(int displayId, Set<String> managedVirtualPackages) {
        if (containmentSuspended || displayId <= 0) return;
        lastVirtualActionUptime = SystemClock.uptimeMillis();
        try {
            String vdTop = DisplayInputHelper.topPackageOnDisplay(displayId);
            baselineVirtualTopPkg = vdTop != null ? vdTop : "";
            if (vdTop != null && !vdTop.isEmpty() && !"dev.bubuki.proactive".equals(vdTop) && !isHomeOrLauncherPackage(vdTop)) {
                managedVirtualPackages.add(vdTop);
            }
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field displayField = taskInfoCls.getField("displayId");
            Field taskIdField = taskInfoCls.getField("taskId");
            Field topField = taskInfoCls.getField("topActivity");
            Field baseField = taskInfoCls.getField("baseActivity");
            preActionMainTaskIds.clear();
            baselineMainTaskId = -1;
            baselineMainPkg = "";
            baselineMainComponent = "";
            int idx = 0;
            for (Object t : queryTasksOnDisplay(atm, Display.DEFAULT_DISPLAY)) {
                if (t == null || displayField.getInt(t) != Display.DEFAULT_DISPLAY) continue;
                int tid = taskIdField.getInt(t);
                if (tid > 0) preActionMainTaskIds.add(tid);

                ComponentName top = (ComponentName) topField.get(t);
                ComponentName base = (ComponentName) baseField.get(t);
                String topPkg = top != null ? top.getPackageName() : "";
                String basePkg = base != null ? base.getPackageName() : "";
                boolean floating = isFloatingOrMultiWindowTask(t);
                boolean visible = isTaskVisible(t);

                if (floating || visible || idx == 0) {
                    if (!topPkg.isEmpty()) managedVirtualPackages.remove(topPkg);
                    if (!basePkg.isEmpty()) managedVirtualPackages.remove(basePkg);
                }
                idx++;
            }
            Object topMain = findTopFullscreenTaskOnDisplay(atm, Display.DEFAULT_DISPLAY);
            if (topMain != null && !isHomeOrLauncherTask(topMain)) {
                int tid = taskIdField.getInt(topMain);
                ComponentName top = (ComponentName) topField.get(topMain);
                ComponentName base = (ComponentName) baseField.get(topMain);
                String topPkg = top != null ? top.getPackageName() : (base != null ? base.getPackageName() : "");
                if (tid > 0 && !topPkg.isEmpty() && !managedVirtualPackages.contains(topPkg)) {
                    baselineMainTaskId = tid;
                    baselineMainPkg = topPkg;
                    ComponentName comp = top != null ? top : base;
                    baselineMainComponent = comp != null ? comp.flattenToShortString() : "";
                }
            }
        } catch (Throwable ignored) {}
    }

    void scheduleEscapeContainment(
        ScheduledExecutorService timer,
        java.util.function.Supplier<VirtualDisplay> displaySupplier,
        Set<String> managedVirtualPackages,
        int displayId
    ) {
        scheduleEscapeContainment(timer, displaySupplier, managedVirtualPackages, displayId, false);
    }

    void scheduleEscapeContainment(
        ScheduledExecutorService timer,
        java.util.function.Supplier<VirtualDisplay> displaySupplier,
        Set<String> managedVirtualPackages,
        int displayId,
        boolean restoreMainOnHome
    ) {
        if (containmentSuspended || displayId <= 0) return;
        final long triggerUptime = SystemClock.uptimeMillis();
        lastVirtualActionUptime = triggerUptime;
        int[] delaysMs = restoreMainOnHome ? new int[]{70, 200, 450, 780} : new int[]{70, 200, 450};
        final long maxWindowMs = restoreMainOnHome ? 1200L : 850L;
        for (int d : delaysMs) {
            timer.schedule(() -> {
                try {
                    containEscapedTasks(displaySupplier.get(), managedVirtualPackages, displayId, triggerUptime, maxWindowMs, restoreMainOnHome);
                } catch (Throwable ignored) {}
            }, d, TimeUnit.MILLISECONDS);
        }
    }

    static boolean didVirtualAppSwitch(String beforeVdPkg, String afterVdPkg) {
        if (beforeVdPkg == null || afterVdPkg == null) return false;
        String b = beforeVdPkg.trim();
        String a = afterVdPkg.trim();
        if (b.isEmpty() || a.isEmpty()) return false;
        return !b.equals(a);
    }

    static boolean shouldRecapturePreExistingMainTask(
        int tid,
        int idx,
        int mainBeforeTaskId,
        boolean matchesTarget,
        boolean isPreExisting
    ) {
        if (!isPreExisting) return true;
        // If a dormant background task from Display 0 was mistakenly brought to top (idx == 0)
        // on Display 0 by a launch targeting that exact package, recapture it onto VirtualDisplay.
        return idx == 0 && matchesTarget && tid > 0 && tid != mainBeforeTaskId;
    }

    void capturePrePromoteMainBaseline() {
        prePromoteMainTaskId = -1;
        prePromoteMainPkg = "";
        prePromoteMainComponent = "";
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Object topMain = findTopFullscreenTaskOnDisplay(atm, Display.DEFAULT_DISPLAY);
            if (topMain != null && !isHomeOrLauncherTask(topMain)) {
                Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
                int tid = taskInfoCls.getField("taskId").getInt(topMain);
                ComponentName top = (ComponentName) taskInfoCls.getField("topActivity").get(topMain);
                ComponentName base = (ComponentName) taskInfoCls.getField("baseActivity").get(topMain);
                ComponentName comp = top != null ? top : base;
                if (tid > 0 && comp != null && !isHomeOrLauncherPackage(comp.getPackageName())) {
                    prePromoteMainTaskId = tid;
                    prePromoteMainPkg = comp.getPackageName();
                    prePromoteMainComponent = comp.flattenToShortString();
                }
            }
        } catch (Throwable ignored) {}
    }

    void restorePrePromoteMainIfNeeded(String pulledPkg) {
        int tid = prePromoteMainTaskId;
        String pkg = prePromoteMainPkg;
        String comp = prePromoteMainComponent;
        prePromoteMainTaskId = -1;
        prePromoteMainPkg = "";
        prePromoteMainComponent = "";
        if (tid <= 0 || isHomeOrLauncherPackage(pkg)) return;
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            for (long w : new long[]{0L, 80L}) {
                if (w > 0) Thread.sleep(w);
                if (restoreMainDisplayForegroundIfNeeded(atm, tid, pkg, pulledPkg, comp)) {
                    break;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void containEscapedTasks(
        VirtualDisplay vd,
        Set<String> managedVirtualPackages,
        int displayId,
        long triggerUptime,
        long maxWindowMs,
        boolean restoreMainOnHome
    ) {
        if (containmentSuspended) return;
        if (vd == null || vd.getDisplay() == null || vd.getDisplay().getDisplayId() != displayId) return;
        if (SystemClock.uptimeMillis() - triggerUptime > maxWindowMs) return;
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field displayField = taskInfoCls.getField("displayId");
            Field taskIdField = taskInfoCls.getField("taskId");
            Field topField = taskInfoCls.getField("topActivity");
            Field baseField = taskInfoCls.getField("baseActivity");
            boolean movedAny = false;
            int inspected = 0;
            for (Object t : queryTasksOnDisplay(atm, Display.DEFAULT_DISPLAY)) {
                if (t == null || displayField.getInt(t) != Display.DEFAULT_DISPLAY) continue;
                int tid = taskIdField.getInt(t);
                int movableTid = extractMovableTaskId(t, taskIdField);
                if (isFloatingOrMultiWindowTask(t)) continue;
                if (tid == baselineMainTaskId || tid == lastPromotedTaskId) break;
                if (preActionMainTaskIds.contains(tid)) {
                    break;
                }
                ComponentName top = (ComponentName) topField.get(t);
                ComponentName base = (ComponentName) baseField.get(t);
                String topPkg = top != null ? top.getPackageName() : "";
                String basePkg = base != null ? base.getPackageName() : "";
                if ("dev.bubuki.proactive".equals(topPkg) || isHomeOrLauncherTask(t)) break;
                boolean isManagedEscape = !topPkg.isEmpty() && !topPkg.equals(baselineMainPkg)
                    && (managedVirtualPackages.contains(topPkg) || managedVirtualPackages.contains(basePkg));
                if (isManagedEscape) {
                    if (invokeMoveRootTaskToDisplay(atm, movableTid, displayId, true)) {
                        managedVirtualPackages.add(topPkg);
                        movedAny = true;
                    }
                }
                if (++inspected >= 3 || !isManagedEscape) break;
            }
            String nowVdTop = DisplayInputHelper.topPackageOnDisplay(displayId);
            boolean virtualAppSwitched = didVirtualAppSwitch(baselineVirtualTopPkg, nowVdTop);
            if ((movedAny || restoreMainOnHome || virtualAppSwitched) && baselineMainTaskId > 0) {
                restoreMainDisplayForegroundIfNeeded(atm, baselineMainTaskId, baselineMainPkg, "", baselineMainComponent);
            }
            evictAccidentalFreeformFromVirtualDisplay(displayId, managedVirtualPackages);
        } catch (Throwable ignored) {}
    }

    /** If Android/OEM freeform sidebar accidentally launches a floating mini-window onto VirtualDisplay, return it to Display 0 immediately. */
    static boolean evictAccidentalFreeformFromVirtualDisplay(int displayId, Set<String> managedVirtualPackages) {
        if (displayId <= 0) return false;
        boolean evicted = false;
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field displayField = taskInfoCls.getField("displayId");
            Field taskIdField = taskInfoCls.getField("taskId");
            Field topField = taskInfoCls.getField("topActivity");
            Field baseField = taskInfoCls.getField("baseActivity");
            for (Object t : queryTasksOnDisplay(atm, displayId)) {
                if (t == null || displayField.getInt(t) != displayId) continue;
                if (!isFloatingOrMultiWindowTask(t)) continue;
                int movableTid = extractMovableTaskId(t, taskIdField);
                ComponentName top = (ComponentName) topField.get(t);
                ComponentName base = (ComponentName) baseField.get(t);
                if (managedVirtualPackages != null) {
                    if (top != null) managedVirtualPackages.remove(top.getPackageName());
                    if (base != null) managedVirtualPackages.remove(base.getPackageName());
                }
                if (invokeMoveRootTaskToDisplay(atm, movableTid, Display.DEFAULT_DISPLAY, true)) {
                    evicted = true;
                }
            }
        } catch (Throwable ignored) {}
        return evicted;
    }

    static void releaseTasksAndDisplay(VirtualDisplay vd, Set<String> managedVirtualPackages) {
        if (vd == null) return;
        int dispId = -1;
        try { dispId = vd.getDisplay() != null ? vd.getDisplay().getDisplayId() : -1; } catch (Throwable ignored) {}
        Object atm = null;
        int mainTopTaskId = -1;
        String mainTopPkg = "";
        String mainTopCompStr = "";
        java.util.Set<String> vdPackages = new java.util.HashSet<>();

        if (dispId > 0) {
            setDisplayRemoveModeDestroy(dispId);
            try {
                atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
                Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
                Field displayField = taskInfoCls.getField("displayId");
                Field taskIdField = taskInfoCls.getField("taskId");
                Field topField = taskInfoCls.getField("topActivity");
                Field baseField = taskInfoCls.getField("baseActivity");
                Object topMain = findTopFullscreenTaskOnDisplay(atm, Display.DEFAULT_DISPLAY);
                if (topMain != null && !isHomeOrLauncherTask(topMain)) {
                    int mtid = taskIdField.getInt(topMain);
                    ComponentName mtop = (ComponentName) topField.get(topMain);
                    ComponentName mbase = (ComponentName) baseField.get(topMain);
                    ComponentName mcomp = mtop != null ? mtop : mbase;
                    if (mtid > 0 && mcomp != null && !isHomeOrLauncherPackage(mcomp.getPackageName())) {
                        mainTopTaskId = mtid;
                        mainTopPkg = mcomp.getPackageName();
                        mainTopCompStr = mcomp.flattenToShortString();
                    }
                }
                for (Object t : queryTasksOnDisplay(atm, dispId)) {
                    if (t == null || displayField.getInt(t) != dispId) continue;
                    ComponentName top = (ComponentName) topField.get(t);
                    if (top != null && top.getPackageName() != null) vdPackages.add(top.getPackageName());
                }
            } catch (Throwable ignored) {}
        }
        try { vd.release(); } catch (Throwable ignored) {}

        if (dispId > 0 && atm != null && mainTopTaskId > 0) {
            int[] checkWaits = new int[]{40, 90, 150};
            for (int w : checkWaits) {
                try {
                    Thread.sleep(w);
                    String afterTop = DisplayInputHelper.topPackageOnDisplay(Display.DEFAULT_DISPLAY);
                    boolean vdHijackedMain = !afterTop.isEmpty() && vdPackages.contains(afterTop) && !afterTop.equals(mainTopPkg);
                    boolean kickedToHome = isMainDisplayAtHome(atm);
                    if (vdHijackedMain || kickedToHome) {
                        invokeMoveTaskToFront(atm, mainTopTaskId, Display.DEFAULT_DISPLAY, mainTopCompStr);
                    } else if (!afterTop.isEmpty() && afterTop.equals(mainTopPkg)) {
                        break;
                    }
                } catch (Throwable ignored) {}
            }
        }
        managedVirtualPackages.clear();
    }

    private static List<?> unwrapTaskList(Object raw) {
        if (raw == null) return java.util.Collections.emptyList();
        if (raw instanceof List<?>) return (List<?>) raw;
        try {
            Object list = raw.getClass().getMethod("getList").invoke(raw);
            if (list instanceof List<?>) return (List<?>) list;
        } catch (Throwable ignored) {}
        return java.util.Collections.emptyList();
    }

    private static List<?> filterTasksByDisplay(List<?> rawList, int targetDisplayId) {
        if (rawList == null || rawList.isEmpty()) return java.util.Collections.emptyList();
        if (targetDisplayId < 0) return rawList;
        List<Object> filtered = new ArrayList<>(rawList.size());
        try {
            Field displayField = Class.forName("android.app.TaskInfo").getField("displayId");
            for (Object t : rawList) {
                if (t != null && displayField.getInt(t) == targetDisplayId) filtered.add(t);
            }
        } catch (Throwable ignored) {
            return rawList;
        }
        return filtered;
    }

    static List<?> queryTasksOnDisplay(Object atm, int targetDisplayId) {
        if (atm == null) return java.util.Collections.emptyList();
        Method getTasks4 = null, getTasks3 = null, getTasks1 = null;
        try {
            for (Method m : atm.getClass().getMethods()) {
                if (m.getName().equals("getTasks")) {
                    int n = m.getParameterTypes().length;
                    if (n == 4) getTasks4 = m;
                    else if (n == 3) getTasks3 = m;
                    else if (n == 1) getTasks1 = m;
                }
            }
        } catch (Throwable ignored) {}
        if (getTasks4 != null) {
            try {
                List<?> res = filterTasksByDisplay(unwrapTaskList(getTasks4.invoke(atm, 50, false, false, targetDisplayId)), targetDisplayId);
                if (!res.isEmpty() || (getTasks3 == null && getTasks1 == null)) return res;
            } catch (Throwable ignored) {}
        }
        if (getTasks3 != null) {
            try {
                List<?> res = filterTasksByDisplay(unwrapTaskList(getTasks3.invoke(atm, 50, false, false)), targetDisplayId);
                if (!res.isEmpty() || getTasks1 == null) return res;
            } catch (Throwable ignored) {}
        }
        if (getTasks1 != null) {
            try {
                return filterTasksByDisplay(unwrapTaskList(getTasks1.invoke(atm, 50)), targetDisplayId);
            } catch (Throwable ignored) {}
        }
        return java.util.Collections.emptyList();
    }

    static boolean isTaskOnDisplay(Object atm, int taskId, int targetDisplayId) {
        if (atm == null || taskId <= 0) return false;
        try {
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field displayField = taskInfoCls.getField("displayId");
            Field taskIdField = taskInfoCls.getField("taskId");
            for (Object t : queryTasksOnDisplay(atm, targetDisplayId)) {
                if (t != null && taskIdField.getInt(t) == taskId && displayField.getInt(t) == targetDisplayId) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Bundle buildDisplayActivityOptions(int targetDisplayId) {
        try {
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId);
            if (targetDisplayId > 0) {
                try { opts.getClass().getMethod("setLaunchWindowingMode", int.class).invoke(opts, 1); } catch (Throwable ignored) {}
            }
            return opts.toBundle();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isHomeOrLauncherPackage(String pkg) {
        if (pkg == null) return true;
        String low = pkg.trim().toLowerCase(java.util.Locale.ROOT);
        return low.isEmpty() || low.contains("launcher") || low.contains("home") || "com.android.systemui".equals(low) || "android".equals(low);
    }

    static int extractRootTaskId(Object taskInfo, Field taskIdField) {
        if (taskInfo == null) return -1;
        try {
            int rtid = taskInfo.getClass().getField("rootTaskId").getInt(taskInfo);
            if (rtid > 0) return rtid;
        } catch (Throwable ignored) {}
        try { return taskIdField.getInt(taskInfo); } catch (Throwable ignored) { return -1; }
    }

    /** Return specific leaf taskId so callers never move a shared parent rootTask container across displays. */
    static int extractMovableTaskId(Object taskInfo, Field taskIdField) {
        if (taskInfo == null) return -1;
        try {
            int tid = taskIdField.getInt(taskInfo);
            return tid > 0 ? tid : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    static void setDisplayRemoveModeDestroy(int displayId) {
        if (displayId <= 0) return;
        try {
            Object wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
            if (wm != null) {
                for (Method m : wm.getClass().getMethods()) {
                    if (m.getName().equals("setRemoveContentMode") && m.getParameterTypes().length == 2) {
                        m.invoke(wm, displayId, 2);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isProtectedOrSharedContainer(Object atm, int taskId) {
        if (atm == null || taskId <= 0) return true;
        try {
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field taskIdField = taskInfoCls.getField("taskId");
            Field topField = taskInfoCls.getField("topActivity");
            Field baseField = taskInfoCls.getField("baseActivity");
            List<?> allTasks = queryTasksOnDisplay(atm, -1);
            if (allTasks.isEmpty()) {
                allTasks = queryTasksOnDisplay(atm, Display.DEFAULT_DISPLAY);
            }
            int rootMatchCount = 0;
            for (Object t : allTasks) {
                if (t == null) continue;
                int tid = taskIdField.getInt(t);
                int rootTid = extractRootTaskId(t, taskIdField);
                if (rootTid == taskId) {
                    rootMatchCount++;
                }
                if (tid == taskId || rootTid == taskId) {
                    ComponentName top = (ComponentName) topField.get(t);
                    ComponentName base = (ComponentName) baseField.get(t);
                    String topPkg = top != null ? top.getPackageName() : "";
                    String basePkg = base != null ? base.getPackageName() : "";
                    if (isHomeOrLauncherTask(t) || isHomeOrLauncherPackage(topPkg) || isHomeOrLauncherPackage(basePkg)
                        || "dev.bubuki.proactive".equals(topPkg) || "dev.bubuki.proactive".equals(basePkg)) {
                        return true;
                    }
                }
            }
            if (rootMatchCount > 1) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    static boolean invokeMoveRootTaskToDisplay(Object atm, int taskId, int targetDisplayId, boolean onTop) {
        if (atm == null || taskId <= 0) return false;
        if (isProtectedOrSharedContainer(atm, taskId)) return false;
        Method moveRoot2 = null, moveRoot3 = null, moveStack2 = null, moveStack3 = null;
        try {
            for (Method m : atm.getClass().getMethods()) {
                String n = m.getName();
                int len = m.getParameterTypes().length;
                if (n.equals("moveRootTaskToDisplay")) {
                    if (len == 2) moveRoot2 = m; else if (len == 3) moveRoot3 = m;
                } else if (n.equals("moveStackToDisplay")) {
                    if (len == 2) moveStack2 = m; else if (len == 3) moveStack3 = m;
                }
            }
        } catch (Throwable ignored) {}
        if (moveRoot2 != null) { try { moveRoot2.invoke(atm, taskId, targetDisplayId); } catch (Throwable ignored) {} if (isTaskOnDisplay(atm, taskId, targetDisplayId)) return true; }
        if (moveRoot3 != null) { try { moveRoot3.invoke(atm, taskId, targetDisplayId, onTop); } catch (Throwable ignored) {} if (isTaskOnDisplay(atm, taskId, targetDisplayId)) return true; }
        if (moveStack2 != null) { try { moveStack2.invoke(atm, taskId, targetDisplayId); } catch (Throwable ignored) {} if (isTaskOnDisplay(atm, taskId, targetDisplayId)) return true; }
        if (moveStack3 != null) { try { moveStack3.invoke(atm, taskId, targetDisplayId, onTop); } catch (Throwable ignored) {} if (isTaskOnDisplay(atm, taskId, targetDisplayId)) return true; }
        return false;
    }

    static String[] callerPackageCandidatesForUid(int uid) {
        if (uid == 0) {
            return new String[]{"root", "android", DisplayInputHelper.SHELL_PACKAGE};
        }
        if (uid == DisplayInputHelper.SHELL_UID) {
            return new String[]{DisplayInputHelper.SHELL_PACKAGE};
        }
        String resolved = DisplayInputHelper.resolveCallerPackage(uid);
        return new String[]{resolved, DisplayInputHelper.SHELL_PACKAGE};
    }

    static boolean shouldRestoreMainDisplayAfterLaunch(
        int mainBeforeTaskId,
        String mainBeforePkg,
        String movedPkg,
        boolean mainIsCurrentlyHome
    ) {
        if (mainBeforeTaskId <= 0 || isHomeOrLauncherPackage(mainBeforePkg)) return false;
        if (movedPkg != null && !movedPkg.isEmpty() && movedPkg.equals(mainBeforePkg)) return false;
        return mainIsCurrentlyHome;
    }

    private static boolean tryInvokeMoveTaskToFrontVerified(Object atm, int taskId, int targetDisplayId, Bundle opts) {
        Method move5 = null;
        try {
            for (Method m : atm.getClass().getMethods()) {
                if (m.getName().equals("moveTaskToFront") && m.getParameterTypes().length == 5) {
                    move5 = m;
                    break;
                }
            }
        } catch (Throwable ignored) {}
        if (move5 == null) return false;
        int uid = 0;
        try { uid = android.os.Process.myUid(); } catch (Throwable ignored) {}
        for (String callerPkg : callerPackageCandidatesForUid(uid)) {
            try {
                move5.invoke(atm, null, callerPkg, taskId, 0, opts);
                if (isTaskTopFullscreenOnDisplay(atm, taskId, targetDisplayId)) return true;
                try { Thread.sleep(20L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                if (isTaskTopFullscreenOnDisplay(atm, taskId, targetDisplayId)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean tryInvokeFocusTaskVerified(Object atm, int taskId, int targetDisplayId) {
        for (String name : new String[]{"setFocusedRootTask", "setFocusedTask"}) {
            try {
                for (Method m : atm.getClass().getMethods()) {
                    if (m.getName().equals(name) && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == int.class) {
                        m.invoke(atm, taskId);
                        if (isTaskTopFullscreenOnDisplay(atm, taskId, targetDisplayId)) return true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean tryInvokeStartFromRecentsVerified(Object atm, int taskId, int targetDisplayId, Bundle opts) {
        try {
            for (Method m : atm.getClass().getMethods()) {
                if (m.getName().equals("startActivityFromRecents") && m.getParameterTypes().length == 2) {
                    m.invoke(atm, taskId, opts);
                    if (isTaskTopFullscreenOnDisplay(atm, taskId, targetDisplayId)) return true;
                    try { Thread.sleep(25L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    return isTaskTopFullscreenOnDisplay(atm, taskId, targetDisplayId);
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static boolean invokeMoveTaskToFront(Object atm, int taskId, int targetDisplayId) {
        return invokeMoveTaskToFront(atm, taskId, targetDisplayId, "");
    }

    static boolean invokeMoveTaskToFront(Object atm, int taskId, int targetDisplayId, String fallbackComponent) {
        if (atm == null || taskId <= 0) return false;
        if (targetDisplayId > 0 && !isTaskOnDisplay(atm, taskId, targetDisplayId)) return false;
        if (targetDisplayId == Display.DEFAULT_DISPLAY) {
            try {
                Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
                Field taskIdField = taskInfoCls.getField("taskId");
                for (Object t : queryTasksOnDisplay(atm, Display.DEFAULT_DISPLAY)) {
                    if (t != null && taskIdField.getInt(t) == taskId) {
                        if (isFloatingOrMultiWindowTask(t) || isHomeOrLauncherTask(t)) return false;
                        break;
                    }
                }
            } catch (Throwable ignored) {}
        }
        Bundle opts = buildDisplayActivityOptions(targetDisplayId);
        // Always prefer moveTaskToFront BEFORE startActivityFromRecents (even on VirtualDisplay):
        // startActivityFromRecents triggers SystemUI/Launcher Recents transitions on HyperOS/ColorOS
        // that frequently kick Display 0 back to the Home screen.
        if (tryInvokeMoveTaskToFrontVerified(atm, taskId, targetDisplayId, opts)) {
            return true;
        }
        if (targetDisplayId == Display.DEFAULT_DISPLAY && tryInvokeFocusTaskVerified(atm, taskId, targetDisplayId)) {
            return true;
        }
        if (tryInvokeStartFromRecentsVerified(atm, taskId, targetDisplayId, opts)) {
            return true;
        }
        if (targetDisplayId == Display.DEFAULT_DISPLAY && fallbackComponent != null && fallbackComponent.contains("/")) {
            String fbPkg = fallbackComponent.substring(0, fallbackComponent.indexOf('/'));
            if (!isHomeOrLauncherPackage(fbPkg)) {
                try {
                    DisplayInputHelper.shell(
                        "am", "start", "--display", "0", "--user", "0",
                        "-f", "0x30010000", // FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP | FLAG_ACTIVITY_NO_ANIMATION
                        "-n", fallbackComponent
                    );
                    return isTaskTopFullscreenOnDisplay(atm, taskId, Display.DEFAULT_DISPLAY);
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    static boolean restoreMainDisplayForegroundIfNeeded(
        Object atm,
        int mainBeforeTaskId,
        String mainBeforePkg,
        String movedPkg
    ) {
        return restoreMainDisplayForegroundIfNeeded(atm, mainBeforeTaskId, mainBeforePkg, movedPkg, "");
    }

    static boolean restoreMainDisplayForegroundIfNeeded(
        Object atm,
        int mainBeforeTaskId,
        String mainBeforePkg,
        String movedPkg,
        String mainBeforeComponent
    ) {
        if (atm == null) return false;
        boolean atHome = isMainDisplayAtHome(atm);
        if (!shouldRestoreMainDisplayAfterLaunch(mainBeforeTaskId, mainBeforePkg, movedPkg, atHome)) {
            return false;
        }
        return invokeMoveTaskToFront(atm, mainBeforeTaskId, Display.DEFAULT_DISPLAY, mainBeforeComponent);
    }

    static void guardAndContainLaunchOnDisplay(
        Object atm,
        int displayId,
        String targetPkg,
        int mainBeforeTaskId,
        String mainBeforePkg,
        Set<Integer> preLaunchMainTaskIds
    ) {
        guardAndContainLaunchOnDisplay(atm, displayId, targetPkg, mainBeforeTaskId, mainBeforePkg, "", preLaunchMainTaskIds);
    }

    static void guardAndContainLaunchOnDisplay(
        Object atm,
        int displayId,
        String targetPkg,
        int mainBeforeTaskId,
        String mainBeforePkg,
        String mainBeforeComponent,
        Set<Integer> preLaunchMainTaskIds
    ) {
        if (atm == null || displayId <= 0) return;
        boolean protectSelfFromMove = "dev.bubuki.proactive".equals(targetPkg);
        try {
            Class<?> taskInfoCls = Class.forName("android.app.TaskInfo");
            Field displayField = taskInfoCls.getField("displayId");
            Field taskIdField = taskInfoCls.getField("taskId");
            Field topField = taskInfoCls.getField("topActivity");
            Field baseField = taskInfoCls.getField("baseActivity");
            int[] waitsMs = new int[]{0, 60, 100, 150, 210};
            int consecutiveHealthy = 0;
            for (int w : waitsMs) {
                if (w > 0) Thread.sleep(w);
                boolean escapedTopOnMain = false;
                if (!protectSelfFromMove) {
                    int idx = 0;
                    for (Object t : queryTasksOnDisplay(atm, Display.DEFAULT_DISPLAY)) {
                        if (t == null || displayField.getInt(t) != Display.DEFAULT_DISPLAY) continue;
                        int tid = taskIdField.getInt(t);
                        int movableTid = extractMovableTaskId(t, taskIdField);
                        if (isFloatingOrMultiWindowTask(t)) {
                            idx++;
                            continue;
                        }
                        ComponentName top = (ComponentName) topField.get(t);
                        ComponentName base = (ComponentName) baseField.get(t);
                        String topPkg = top != null ? top.getPackageName() : "";
                        String basePkg = base != null ? base.getPackageName() : "";
                        if ("dev.bubuki.proactive".equals(topPkg) || isHomeOrLauncherTask(t)) {
                            idx++;
                            continue;
                        }
                        boolean matchesTarget = (targetPkg != null && !targetPkg.isEmpty())
                            ? (targetPkg.equals(topPkg) || targetPkg.equals(basePkg))
                            : (!topPkg.isEmpty() && tid != mainBeforeTaskId && !topPkg.equals(mainBeforePkg));
                        boolean isPreExisting = preLaunchMainTaskIds != null && preLaunchMainTaskIds.contains(tid);
                        if (!shouldRecapturePreExistingMainTask(tid, idx, mainBeforeTaskId, matchesTarget, isPreExisting)) {
                            idx++;
                            continue;
                        }
                        if (matchesTarget && (tid != mainBeforeTaskId || !topPkg.equals(mainBeforePkg))) {
                            if (idx == 0) escapedTopOnMain = true;
                            if (invokeMoveRootTaskToDisplay(atm, movableTid, displayId, true)) {
                                if (targetPkg == null || targetPkg.isEmpty()
                                    || !targetPkg.equals(DisplayInputHelper.topPackageOnDisplay(displayId))) {
                                    invokeMoveTaskToFront(atm, tid, displayId);
                                }
                            }
                        }
                        idx++;
                    }
                }
                // Always check & restore Display 0 when launch side-effects kick Display 0 to Home,
                // even if the target app launched directly on VirtualDisplay (movedAny == false).
                if (mainBeforeTaskId > 0) {
                    restoreMainDisplayForegroundIfNeeded(atm, mainBeforeTaskId, mainBeforePkg, targetPkg, mainBeforeComponent);
                }
                boolean mainHealthy = mainBeforeTaskId <= 0 || isHomeOrLauncherPackage(mainBeforePkg)
                    || !isMainDisplayAtHome(atm);
                boolean vdReady = targetPkg != null && !targetPkg.isEmpty()
                    && targetPkg.equals(DisplayInputHelper.topPackageOnDisplay(displayId));
                if (!escapedTopOnMain && mainHealthy && vdReady) {
                    if (++consecutiveHealthy >= 2) break;
                } else {
                    consecutiveHealthy = 0;
                }
            }
        } catch (Throwable ignored) {}
    }
}
