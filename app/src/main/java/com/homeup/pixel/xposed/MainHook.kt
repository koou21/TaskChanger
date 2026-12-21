package com.homeup.pixel.xposed

import com.homeup.pixel.model.PrefsConstants
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class MainHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == PrefsConstants.PACKAGE_NAME) {
            hookSelfStatus(lpparam)
            return
        }

        if (lpparam.packageName in SUPPORTED_LAUNCHERS || hasRecentsView(lpparam.classLoader)) {
            XposedBridge.log("HomeUpPixel: Hooking launcher package ${lpparam.packageName}")
            ConfigHolder.initFromXPrefs()
            TaskChangerHook.install(lpparam)
        }
    }

    private fun hookSelfStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.homeup.pixel.model.ModuleStatus",
                lpparam.classLoader,
                "isSelfHookActive",
                XC_MethodReplacement.returnConstant(true)
            )
        } catch (t: Throwable) {
            XposedBridge.log("HomeUpPixel: Self-hook failed: ${t.message}")
        }
    }

    private fun hasRecentsView(cl: ClassLoader): Boolean =
        XposedHelpers.findClassIfExists("com.android.quickstep.views.RecentsView", cl) != null

    companion object {
        private val SUPPORTED_LAUNCHERS = setOf(
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "org.lineageos.trebuchet",
            "app.lawnchair"
        )
    }
}
