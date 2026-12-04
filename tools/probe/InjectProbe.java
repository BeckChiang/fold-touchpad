import android.os.Process;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;

/**
 * P0 探针 v3：Android 17 上以 shell uid 注入 SOURCE_MOUSE 事件。
 * 取实例顺序：InputManagerGlobal.getInstance() → InputManager.getInstance() → ServiceManager/IInputManager。
 * 用法：app_process /system/bin InjectProbe <x> <y>
 */
public class InjectProbe {

    static void p(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static Object instance;
    static Method inject;

    public static void main(String[] args) throws Exception {
        float x = args.length > 0 ? Float.parseFloat(args[0]) : 500f;
        float y = args.length > 1 ? Float.parseFloat(args[1]) : 500f;
        p("uid=" + Process.myUid() + " sdk=" + android.os.Build.VERSION.SDK_INT);

        // A) InputManagerGlobal（Android 13+ 的真实实现）
        try {
            Class<?> img = Class.forName("android.hardware.input.InputManagerGlobal");
            instance = img.getDeclaredMethod("getInstance").invoke(null);
            inject = img.getDeclaredMethod("injectInputEvent", InputEvent.class, int.class);
            p("A) InputManagerGlobal OK: " + inject);
        } catch (Throwable t) {
            p("A) InputManagerGlobal 失败: " + t);
        }

        // B) InputManager.getInstance（<= Android 16）
        if (instance == null) {
            try {
                Class<?> im = Class.forName("android.hardware.input.InputManager");
                instance = im.getDeclaredMethod("getInstance").invoke(null);
                inject = im.getDeclaredMethod("injectInputEvent", InputEvent.class, int.class);
                p("B) InputManager.getInstance OK");
            } catch (Throwable t) {
                p("B) InputManager.getInstance 失败: " + t);
            }
        }

        // C) ServiceManager → IInputManager
        if (instance == null) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getDeclaredMethod("getService", String.class).invoke(null, "input");
                Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
                instance = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"))
                        .invoke(null, binder);
                inject = instance.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
                p("C) IInputManager OK");
            } catch (Throwable t) {
                p("C) IInputManager 失败: " + t);
            }
        }

        if (instance == null || inject == null) {
            p("FATAL: 没有可用注入入口");
            return;
        }
        inject.setAccessible(true);

        Method setButtonState = MotionEvent.class.getDeclaredMethod("setButtonState", int.class);
        setButtonState.setAccessible(true);
        Method setDisplayId = MotionEvent.class.getDeclaredMethod("setDisplayId", int.class);
        setDisplayId.setAccessible(true);

        long now = SystemClock.uptimeMillis();

        MotionEvent hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0);
        hover.setSource(InputDevice.SOURCE_MOUSE);
        p("hover -> " + inject.invoke(instance, hover, 0));
        hover.recycle();
        Thread.sleep(150);

        long t0 = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_MOUSE);
        setButtonState.invoke(down, MotionEvent.BUTTON_PRIMARY);
        p("down  -> " + inject.invoke(instance, down, 0));
        down.recycle();
        Thread.sleep(80);

        long t1 = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(t0, t1, MotionEvent.ACTION_UP, x, y, 0);
        up.setSource(InputDevice.SOURCE_MOUSE);
        setButtonState.invoke(up, 0);
        p("up    -> " + inject.invoke(instance, up, 0));
        up.recycle();

        p("done");
    }
}
