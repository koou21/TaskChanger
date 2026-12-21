package com.homeup.pixel.model

object ModuleStatus {
    /**
     * Hooked by MainHook when loaded inside com.homeup.pixel to return true.
     * Note: We also do a live broadcast PING/PONG with Pixel Launcher to verify
     * that the launcher process itself is hooked!
     */
    fun isSelfHookActive(): Boolean = false
}
