package dev.mulligan.spike;

import forge.gui.GuiBase;
import forge.gui.interfaces.IGuiBase;
import forge.model.FModel;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;

/**
 * Boots Forge's data model with no GUI at all.
 *
 * <p>Forge reaches its GUI through one interface, {@link IGuiBase}. We hand it a dynamic
 * proxy: the handful of methods the engine really needs are answered here, and everything
 * else (dialogs, sounds, skins, downloads) returns a harmless default.
 */
public final class Headless {
    private Headless() {}

    public static final String UI_THREAD = "mulligan-ui";

    public static java.util.concurrent.ExecutorService newUiThread() {
        return java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, UI_THREAD);
            t.setDaemon(true);
            return t;
        });
    }

    /** @param forgeDir directory of an unpacked Forge release, containing {@code res/} */
    public static void boot(Path forgeDir) { boot(forgeDir, null); }

    /**
     * @param ui single-thread executor standing in for the GUI event thread, or null to run
     *           "GUI" work inline on the caller (fine when no human seat exists)
     */
    public static void boot(Path forgeDir, java.util.concurrent.ExecutorService ui) {
        String assets = forgeDir.toAbsolutePath().toString() + java.io.File.separator;
        InvocationHandler h = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getAssetsDir": return assets;
                case "getCurrentVersion": return "mulligan-spike";
                case "getUserAgent": return "mulligan-spike";
                case "isRunningOnDesktop": return true;
                case "isGuiThread": return ui != null && Thread.currentThread().getName().equals(UI_THREAD);
                case "invokeInEdtLater":
                    if (ui == null) ((Runnable) args[0]).run(); else ui.execute((Runnable) args[0]);
                    return null;
                case "invokeInEdtNow", "invokeInEdtAndWait":
                    if (ui == null || Thread.currentThread().getName().equals(UI_THREAD)) ((Runnable) args[0]).run();
                    else ui.submit((Runnable) args[0]).get();
                    return null;
                case "runBackgroundTask":
                    ((Runnable) args[1]).run();
                    return null;
                case "getScreenScale": return 1f;
                case "toString": return "HeadlessGuiBase";
                case "hashCode": return 1;
                case "equals": return proxy == args[0];
                default: break;
            }
            if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
            Class<?> r = method.getReturnType();
            if (r == boolean.class) return false;
            if (r == int.class) return 0;
            if (r == float.class) return 0f;
            if (r == long.class) return 0L;
            return null;
        };
        GuiBase.setInterface((IGuiBase) Proxy.newProxyInstance(
                Headless.class.getClassLoader(), new Class<?>[]{IGuiBase.class}, h));
        FModel.initialize(null, prefs -> {
            prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.UI_ENABLE_SOUNDS, "false");
            prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.UI_ENABLE_MUSIC, "false");
            // makes Forge tell us which cards can be played or activated right now
            prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS, "true");
            if (prefs.getPref(forge.localinstance.properties.ForgePreferences.FPref.PLAYER_NAME).isBlank())
                prefs.setPref(forge.localinstance.properties.ForgePreferences.FPref.PLAYER_NAME, "You");
            return null;
        });
    }

    public static long usedMb() {
        Runtime rt = Runtime.getRuntime();
        System.gc();
        return (rt.totalMemory() - rt.freeMemory()) >> 20;
    }
}
