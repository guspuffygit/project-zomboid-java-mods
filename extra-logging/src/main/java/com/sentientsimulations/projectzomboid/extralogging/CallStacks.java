package com.sentientsimulations.projectzomboid.extralogging;

import java.util.ArrayList;
import java.util.List;
import se.krka.kahlua.vm.Coroutine;
import se.krka.kahlua.vm.LuaCallFrame;
import se.krka.kahlua.vm.Prototype;
import zombie.Lua.LuaManager;

/** Short Lua and Java call paths for audit lines that need to name the code that acted. */
public final class CallStacks {

    private static final int MAX_JAVA_FRAMES = 6;
    private static final int MAX_LUA_FRAMES = 8;

    private CallStacks() {}

    public static List<String> luaStack() {
        List<String> frames = new ArrayList<>();
        if (LuaManager.thread == null) {
            return frames;
        }
        Coroutine coroutine = LuaManager.thread.currentCoroutine;
        if (coroutine == null) {
            return frames;
        }
        for (int i = coroutine.getCallframeTop() - 1;
                i >= 0 && frames.size() < MAX_LUA_FRAMES;
                i--) {
            LuaCallFrame frame = coroutine.getCallFrame(i);
            if (frame == null || frame.closure == null || frame.closure.prototype == null) {
                continue;
            }
            frames.add(frameLabel(frame.closure.prototype));
        }
        return frames;
    }

    static String frameLabel(Prototype prototype) {
        String file = prototype.origin.filename();
        int slash = file != null ? file.lastIndexOf('/') : -1;
        return (slash >= 0 ? file.substring(slash + 1) : file) + ":" + prototype.name;
    }

    public static List<String> javaStack() {
        List<String> frames = new ArrayList<>();
        String last = null;
        for (StackTraceElement el : Thread.currentThread().getStackTrace()) {
            String cls = el.getClassName();
            if (!cls.startsWith("zombie.")) {
                continue;
            }
            String frame = cls.substring(cls.lastIndexOf('.') + 1) + "." + el.getMethodName();
            if (frame.equals(last)) {
                continue;
            }
            frames.add(frame);
            last = frame;
            if (frames.size() >= MAX_JAVA_FRAMES) {
                break;
            }
        }
        return frames;
    }
}
