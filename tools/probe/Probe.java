import android.os.Process;

import java.lang.reflect.Array;
import java.lang.reflect.Method;

/**
 * 诊断探针：Android 17 上从 shell uid 触达 InputManager 的可行路径。
 * 只打印事实，不做注入。
 */
public class Probe {

    static void p(String s) {
        System.out.println(s);
        System.out.flush();
    }

    static void fail(String tag, Throwable t) {
        p(tag + " !! " + t.getClass().getSimpleName() + ": " + t.getMessage());
    }

    public static void main(String[] args) {
        p("=== uid=" + Process.myUid() + " sdk=" + android.os.Build.VERSION.SDK_INT);

        // 1) 先确认 hidden API 是否被拦：setButtonState 是 @hide 实例方法
        try {
            Method m = android.view.MotionEvent.class.getDeclaredMethod("setButtonState", int.class);
            p("[1] setButtonState 可反射: " + m);
        } catch (Throwable t) {
            fail("[1] setButtonState", t);
        }

        // 2) 试 VMRuntime 豁免
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Method getRuntime = vm.getDeclaredMethod("getRuntime");
            Object rt = getRuntime.invoke(null);
            Method setEx = vm.getDeclaredMethod("setHiddenApiExemptions", String[].class);
            setEx.invoke(rt, (Object) new String[]{"L"});
            p("[2] setHiddenApiExemptions(L) OK");
        } catch (Throwable t) {
            fail("[2] VMRuntime 豁免", t);
        }

        // 3) 豁免后再试 setButtonState
        try {
            Method m = android.view.MotionEvent.class.getDeclaredMethod("setButtonState", int.class);
            p("[3] 豁免后 setButtonState: " + m);
        } catch (Throwable t) {
            fail("[3] 豁免后 setButtonState", t);
        }

        // 4) InputManager 里到底还有哪些 inject 相关方法
        try {
            Class<?> im = Class.forName("android.hardware.input.InputManager");
            p("[4] InputManager 类加载 OK, 方法数=" + im.getDeclaredMethods().length);
            for (Method m : im.getDeclaredMethods()) {
                if (m.getName().toLowerCase().contains("inject")
                        || m.getName().equals("getInstance")
                        || m.getName().toLowerCase().contains("inputevent")) {
                    p("      " + m);
                }
            }
            p("[4] getInstance 是否存在: " + hasMethod(im, "getInstance"));
        } catch (Throwable t) {
            fail("[4] InputManager 枚举", t);
        }

        // 5) InputManagerGlobal（Android 13+ 的实际实现）
        try {
            Class<?> img = Class.forName("android.hardware.input.InputManagerGlobal");
            p("[5] InputManagerGlobal 加载 OK, getInstance=" + hasMethod(img, "getInstance"));
            for (Method m : img.getDeclaredMethods()) {
                if (m.getName().toLowerCase().contains("inject")) p("      " + m);
            }
        } catch (Throwable t) {
            fail("[5] InputManagerGlobal", t);
        }

        // 6) ServiceManager → IInputManager（绕开 InputManager 类）
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getDeclaredMethod("getService", String.class);
            Object binder = getService.invoke(null, "input");
            p("[6] ServiceManager.getService(input) = " + binder);
            Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
            Method asInterface = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"));
            Object svc = asInterface.invoke(null, binder);
            p("[6] IInputManager = " + svc);
            for (Method m : svc.getClass().getMethods()) {
                if (m.getName().contains("inject")) p("      " + m);
            }
        } catch (Throwable t) {
            fail("[6] ServiceManager/IInputManager", t);
        }

        p("=== END");
    }

    static boolean hasMethod(Class<?> c, String name) {
        for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name)) return true;
        return false;
    }

    static Object arr(Object a, int i) {
        return Array.get(a, i);
    }
}
