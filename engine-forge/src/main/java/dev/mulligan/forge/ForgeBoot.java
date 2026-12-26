package dev.mulligan.forge;

import forge.gui.GuiBase;
import forge.gui.interfaces.IGuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Starts Forge's data model with no Forge GUI.
 *
 * <p>Forge reaches its GUI through one interface. We hand it a dynamic proxy: the few
 * methods the engine needs are answered here and the rest (dialogs, sounds, skins,
 * downloads) return harmless defaults. Forge also expects a GUI event thread; one dedicated
 * thread stands in for it.
 */
public final class ForgeBoot {
    private ForgeBoot() {}

    static final String UI_THREAD = "mulligan-forge-ui";
    private static ExecutorService ui;

    /** The stand-in for Forge's GUI event thread. */
    static synchronized ExecutorService ui() {
        if (ui == null) {
            ui = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, UI_THREAD);
                t.setDaemon(true);
                return t;
            });
        }
        return ui;
    }

    private static boolean booted;

    /** Forge reads its data locations from this file in its program directory. */
    private static void privateProfile(Path forgeDir, Path dataDir) {
        try {
            Path file = forgeDir.resolve("forge.profile.properties");
            String base = dataDir.toAbsolutePath().resolve("forge").toString().replace('\\', '/');
            String wanted = "# Written by Mulligan: keeps the engine's files inside the app's data folder.\n"
                    + "userDir=" + base + "/user/\n" + "cacheDir=" + base + "/cache/\n";
            if (!java.nio.file.Files.exists(file) || !java.nio.file.Files.readString(file).equals(wanted)) {
                java.nio.file.Files.writeString(file, wanted);
            }
        } catch (java.io.IOException | RuntimeException e) {
            System.out.println("Could not set a private engine profile; using Forge's default folders. " + e);
        }
    }

    /**
     * @param forgeDir an unpacked Forge release, the directory that contains {@code res/}
     * @param dataDir  where Forge keeps its own preferences, logs and caches for this app,
     *                 so it neither reads nor disturbs a normal Forge installation
     */
    /** Where this app keeps its own files; set by {@link #boot}. */
    static volatile Path dataDir;

    public static synchronized void boot(Path forgeDir, Path dataDir) {
        ForgeBoot.dataDir = dataDir;
        if (booted) return;
        privateProfile(forgeDir, dataDir);
        final ExecutorService uiThread = ui();
        final String assets = forgeDir.toAbsolutePath() + File.separator;
        InvocationHandler h = (proxy, method, args) -> {
            switch (method.getName()) {
                case "getAssetsDir": return assets;
                case "getCurrentVersion", "getUserAgent": return "mulligan";
                case "isRunningOnDesktop": return true;
                case "isGuiThread": return Thread.currentThread().getName().equals(UI_THREAD);
                case "invokeInEdtLater":
                    uiThread.execute((Runnable) args[0]);
                    return null;
                case "invokeInEdtNow", "invokeInEdtAndWait":
                    if (Thread.currentThread().getName().equals(UI_THREAD)) ((Runnable) args[0]).run();
                    else uiThread.submit((Runnable) args[0]).get();
                    return null;
                case "runBackgroundTask":
                    ((Runnable) args[1]).run();
                    return null;
                case "getScreenScale": return 1f;
                case "toString": return "MulliganHeadlessGui";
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
                ForgeBoot.class.getClassLoader(), new Class<?>[]{IGuiBase.class}, h));
        FModel.initialize(null, prefs -> {
            prefs.setPref(FPref.UI_ENABLE_SOUNDS, "false");
            prefs.setPref(FPref.UI_ENABLE_MUSIC, "false");
            // makes Forge tell us which cards can be played or activated right now
            prefs.setPref(FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS, "true");
            // Forge's AI can spend a long time on wide boards; cap each of its decisions (seconds).
            prefs.setPref(FPref.MATCH_AI_TIMEOUT, "3");
            // The engine's own replay recorder is not used here, and it trips over itself when two threads report at once.
            prefs.setPref(FPref.UI_RECORD_REPLAYS, "false");
            if (prefs.getPref(FPref.PLAYER_NAME).isBlank()) prefs.setPref(FPref.PLAYER_NAME, "You");
            return null;
        });
        booted = true;
    }
}
