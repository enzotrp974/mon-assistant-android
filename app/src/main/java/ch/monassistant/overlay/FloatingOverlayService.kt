package ch.monassistant.overlay

import android.app.Service
import android.content.Intent
import android.os.IBinder

class FloatingOverlayService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
