package com.ludosovereign.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * The phone's audio state for a call: focus, communication mode and speaker/earpiece routing.
 * [acquire] and [release] are symmetrical; after [release] nothing of the call is left behind.
 * Not thread-safe; [onFocus] and route changes arrive on the main thread.
 */
internal class CallAudio(context: Context, private val onFocus: (hasFocus: Boolean) -> Unit) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var held = false
    private var savedMode = AudioManager.MODE_NORMAL
    private var speaker = true

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> onFocus(true)
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onFocus(false)
                else -> Unit // ducking: the system lowers us by itself
            }
        }, main)
        .build()

    /** Plugging or unplugging a headset re-evaluates the route. */
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = route()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = route()
    }

    /** False when another app (a phone call, say) will not give up audio. */
    fun acquire(speakerOn: Boolean): Boolean {
        speaker = speakerOn
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { release(); return false }
        if (!held) {
            held = true
            savedMode = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            manager.registerAudioDeviceCallback(devices, main)
        }
        route()
        return true
    }

    fun setSpeaker(on: Boolean) { speaker = on; route() }

    fun release() {
        manager.abandonAudioFocusRequest(request)
        if (!held) return
        held = false
        manager.unregisterAudioDeviceCallback(devices)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.clearCommunicationDevice()
        else @Suppress("DEPRECATION") { manager.isSpeakerphoneOn = false }
        manager.mode = savedMode
    }

    private fun route() {
        if (!held) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val loud = manager.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            // Off = the system's own choice: a connected headset, else the earpiece.
            if (speaker && !headset() && loud != null) manager.setCommunicationDevice(loud) else manager.clearCommunicationDevice()
        } else @Suppress("DEPRECATION") {
            manager.isSpeakerphoneOn = speaker && !headset()
        }
    }

    private fun headset(): Boolean = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSETS }

    private companion object {
        val HEADSETS = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* TYPE_BLE_HEADSET, API 31 */)
    }
}
