package dev.benm1.shadeswipe;

import android.content.Context;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XC_LoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.lang.reflect.Method;

public class MainHook implements IXposedHookLoadPackage {
    public static class ShadeReplacement extends XC_MethodReplacement {
        @Override
        protected Object replaceHookedMethod(XC_MethodHook.MethodHookParam param) throws Throwable {
            Context ctx = (Context) param.args[0];
            Object sbs = ctx.getSystemService("statusbar");
            Method m = Class.forName("android.app.StatusBarManager")
                             .getMethod("expandNotificationsPanel");
            m.invoke(sbs);
            XposedBridge.log("ShadeSwipe: expanded");
            return null;
        }
    }
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!"com.android.launcher".equals(lpp.packageName)) return;
        try {
            XposedHelpers.findAndHookMethod(
                "com.android.launcher3.allapps.branch.BranchSearchHelper",
                lpp.classLoader, "startGlobSearch",
                Context.class,
                new ShadeReplacement());
            XposedBridge.log("ShadeSwipe: hooked ok");
        } catch (Throwable t) {
            XposedBridge.log("ShadeSwipe: hook failed " + t);
        }
    }
}
