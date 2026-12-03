package com.vani.app.assistant

import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.vani.app.VaniApp
import com.vani.app.ui.MainActivity

class VaniTileService : TileService() {
    override fun onClick() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("listen", "Quick Settings tile")
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 1, i, android.app.PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}

/** Handles macro execution requests triggered by external intents (Tasker/MacroDroid, widgets, or shortcuts). */
class TriggerReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
        val ctx = context ?: return
        val app = VaniApp.get(ctx)
        val actionName = intent?.getStringExtra("action_name") ?: return
        val rawInputs = intent.getStringExtra("inputs") ?: ""
        val parsedInputs = rawInputs.split(",").mapNotNull {
            val parts = it.split("=")
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }.toMap()
        app.controller.handle("run $actionName")
    }
}.toMap()
        app.controller.handle("run $actionName")
    }
}

/** Registers Vani as a selectable default digital assistant (Settings > Apps > Default apps > Digital assistant). */
class VaniVoiceInteractionService : VoiceInteractionService()

class VaniSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = object : VoiceInteractionSession(this) {
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            startAssistantActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("listen", "Assistant gesture"))
            hide()
        }
    }
}
