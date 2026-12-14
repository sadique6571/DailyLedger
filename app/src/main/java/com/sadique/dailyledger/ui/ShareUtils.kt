package com.sadique.dailyledger.ui

import android.content.Context
import android.content.Intent
import com.sadique.dailyledger.security.SystemFlowGuard

/** Opens the system share sheet with plain text (WhatsApp, SMS, email and more). */
fun shareText(context: Context, chooserTitle: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    SystemFlowGuard.runSystemFlow { context.startActivity(Intent.createChooser(send, chooserTitle)) }
}
