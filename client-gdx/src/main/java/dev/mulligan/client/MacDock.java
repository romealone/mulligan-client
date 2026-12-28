package dev.mulligan.client;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.macosx.ObjCRuntime;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Gives the running game Mulligan's icon in the macOS Dock.
 *
 * <p>The game runs in a Java process started by the app, and macOS shows such a process with a
 * plain icon, whatever the app that started it looks like. The window library has no way to
 * set it on a Mac, so this asks macOS directly, the same way a native app would:
 * {@code [NSApp setApplicationIconImage:[[NSImage alloc] initWithContentsOfFile:path]]}.
 *
 * <p>Does nothing on other systems, and never lets a problem here stop the game.
 */
final class MacDock {
    private MacDock() { }

    /** Call once the window exists, on the thread that made it. */
    static void useAppIcon(Path dataDir) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) return;
        try {
            Path file = dataDir.resolve("Mulligan.icns");
            try (InputStream in = MacDock.class.getResourceAsStream("/icons/Mulligan.icns")) {
                if (in == null) return;
                Files.createDirectories(dataDir);
                Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            }
            long send = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
            long app = JNI.invokePPP(ObjCRuntime.objc_getClass("NSApplication"), ObjCRuntime.sel_getUid("sharedApplication"), send);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long text = org.lwjgl.system.MemoryUtil.memAddress(stack.UTF8(file.toAbsolutePath().toString()));
                long path = JNI.invokePPPP(ObjCRuntime.objc_getClass("NSString"), ObjCRuntime.sel_getUid("stringWithUTF8String:"), text, send);
                long image = JNI.invokePPP(ObjCRuntime.objc_getClass("NSImage"), ObjCRuntime.sel_getUid("alloc"), send);
                image = JNI.invokePPPP(image, ObjCRuntime.sel_getUid("initWithContentsOfFile:"), path, send);
                if (app != 0 && image != 0) JNI.invokePPPV(app, ObjCRuntime.sel_getUid("setApplicationIconImage:"), image, send);
            }
        } catch (Throwable problem) {
            System.out.println("Could not set the Dock icon: " + problem);
        }
    }
}
