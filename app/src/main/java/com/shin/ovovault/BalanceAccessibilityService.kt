package com.shin.ovovault

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class BalanceAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != "ovo.id") return
        val rootNode = rootInActiveWindow ?: return
        extractOvoBalance(rootNode)
    }

    private fun extractOvoBalance(node: AccessibilityNodeInfo) {
        val text = node.text?.toString()?.trim() ?: ""
        if (text.startsWith("Rp") && text.length in 4..18 && text.any { it.isDigit() }) {
            val prefs = getSharedPreferences("shin_ovo_data", Context.MODE_PRIVATE)
            val activeAccount = prefs.getString("current_active_alias", "default") ?: "default"
            prefs.edit()
                .putString("saldo_$activeAccount", text)
                .putLong("last_update_$activeAccount", System.currentTimeMillis())
                .apply()
        }

        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { extractOvoBalance(it) }
        }
    }

    override fun onInterrupt() {}
}