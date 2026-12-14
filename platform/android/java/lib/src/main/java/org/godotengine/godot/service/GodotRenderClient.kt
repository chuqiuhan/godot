/**************************************************************************/
/*  GodotRenderClient.kt                                                  */
/**************************************************************************/
/*                         This file is part of:                          */
/*                             GODOT ENGINE                               */
/*                        https://godotengine.org                         */
/**************************************************************************/
/* Copyright (c) 2014-present Godot Engine contributors (see AUTHORS.md). */
/* Copyright (c) 2007-2014 Juan Linietsky, Ariel Manzur.                  */
/*                                                                        */
/* Permission is hereby granted, free of charge, to any person obtaining  */
/* a copy of this software and associated documentation files (the        */
/* "Software"), to deal in the Software without restriction, including    */
/* without limitation the rights to use, copy, modify, merge, publish,    */
/* distribute, sublicense, and/or sell copies of the Software, and to     */
/* permit persons to whom the Software is furnished to do so, subject to  */
/* the following conditions:                                              */
/*                                                                        */
/* The above copyright notice and this permission notice shall be         */
/* included in all copies or substantial portions of the Software.        */
/*                                                                        */
/* THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,        */
/* EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF     */
/* MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. */
/* IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY   */
/* CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT,   */
/* TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE      */
/* SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.                 */
/**************************************************************************/

package org.godotengine.godot.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import org.godotengine.godot.service.GodotService.EngineError
import org.godotengine.godot.service.GodotService.EngineStatus
import org.godotengine.godot.service.GodotService.ViewStatus

/**
 * Client side of the Android render service.
 *
 * Binds a [GodotService] running the engine without a surface, asks it to create a view for a
 * logical `clientId`, then attaches a `Surface` (from a `SurfaceView`) to that view. The Godot
 * project is expected to create a native `Window` and call `window.bind_to_client(clientId)`.
 *
 * The service resolves `clientId -> windowId` through `GodotLib.getBoundViewWindowId`, so the
 * client does not need to know the Godot window id.
 */
class GodotRenderClient(private val context: Context, private val serviceComponent: ComponentName) {

	companion object {
		private val TAG = GodotRenderClient::class.java.simpleName
	}

	interface Listener {
		fun onConnected() {}
		fun onDisconnected() {}
		fun onEngineStatus(status: EngineStatus, extras: Bundle?) {}
		fun onViewStatus(status: ViewStatus, clientId: Int, windowId: Int) {}
		fun onEngineError(error: EngineError) {}
		fun onProtobuf(key: String, data: ByteArray) {}
	}

	private var listener: Listener? = null
	private var serviceMessenger: Messenger? = null
	@Volatile
	private var bound = false

	private val replyMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
		override fun handleMessage(msg: Message) {
			when (msg.what) {
				GodotService.MSG_ENGINE_STATUS_UPDATE -> {
					val status = msg.data.getString(GodotService.KEY_ENGINE_STATUS) ?: return
					try {
						listener?.onEngineStatus(EngineStatus.valueOf(status), msg.data)
					} catch (e: IllegalArgumentException) {
						Log.w(TAG, "Unknown engine status $status")
					}
				}

				GodotService.MSG_ENGINE_ERROR -> {
					val error = msg.data.getString(GodotService.KEY_ENGINE_ERROR) ?: return
					try {
						listener?.onEngineError(EngineError.valueOf(error))
					} catch (e: IllegalArgumentException) {
						Log.w(TAG, "Unknown engine error $error")
					}
				}

				GodotService.MSG_VIEW_STATUS_UPDATE -> {
					val status = msg.data.getString(GodotService.KEY_VIEW_STATUS) ?: return
					try {
						listener?.onViewStatus(
							ViewStatus.valueOf(status),
							msg.data.getInt(GodotService.KEY_CLIENT_ID),
							msg.data.getInt(GodotService.KEY_WINDOW_ID),
						)
					} catch (e: IllegalArgumentException) {
						Log.w(TAG, "Unknown view status $status")
					}
				}

				GodotService.MSG_PROTOBUF_PUSH -> {
					val key = msg.data.getString(GodotService.KEY_PROTOBUF_KEY) ?: return
					val data = msg.data.getByteArray(GodotService.KEY_PROTOBUF_DATA) ?: ByteArray(0)
					listener?.onProtobuf(key, data)
				}

				else -> super.handleMessage(msg)
			}
		}
	})

	private val connection = object : ServiceConnection {
		override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
			serviceMessenger = service?.let { Messenger(it) }
			bound = true
			Log.i(TAG, "Connected to $serviceComponent")
			listener?.onConnected()
		}

		override fun onServiceDisconnected(name: ComponentName?) {
			serviceMessenger = null
			bound = false
			Log.w(TAG, "Disconnected from $serviceComponent")
			listener?.onDisconnected()
		}
	}

	fun bind(listener: Listener) {
		if (bound) {
			return
		}
		this.listener = listener
		val intent = Intent().setComponent(serviceComponent)
		context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
	}

	fun unbind() {
		if (bound) {
			context.unbindService(connection)
		}
		bound = false
		serviceMessenger = null
	}

	private fun send(what: Int, block: (Bundle) -> Unit = {}) {
		val messenger = serviceMessenger
		if (messenger == null) {
			Log.w(TAG, "Not connected to the render service (message $what dropped)")
			return
		}
		val msg = Message.obtain(null, what)
		msg.replyTo = replyMessenger
		block(msg.data)
		try {
			messenger.send(msg)
		} catch (e: RemoteException) {
			Log.e(TAG, "Unable to send message $what", e)
		}
	}

	fun initEngine(commandLine: Array<String> = emptyArray()) {
		send(GodotService.MSG_INIT_ENGINE) { data ->
			data.putStringArray(GodotService.KEY_COMMAND_LINE_PARAMETERS, commandLine)
		}
	}

	fun createView(clientId: Int, width: Int, height: Int) {
		send(GodotService.MSG_CREATE_VIEW) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putInt(GodotService.KEY_WIDTH, width)
			data.putInt(GodotService.KEY_HEIGHT, height)
		}
	}

	fun attachSurface(clientId: Int, surface: Surface, width: Int, height: Int) {
		send(GodotService.MSG_ATTACH_VIEW_SURFACE) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putInt(GodotService.KEY_WIDTH, width)
			data.putInt(GodotService.KEY_HEIGHT, height)
			data.putParcelable(GodotService.KEY_SURFACE, surface)
		}
	}

	fun resizeSurface(clientId: Int, width: Int, height: Int) {
		send(GodotService.MSG_RESIZE_VIEW_SURFACE) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putInt(GodotService.KEY_WIDTH, width)
			data.putInt(GodotService.KEY_HEIGHT, height)
		}
	}

	fun detachSurface(clientId: Int) {
		send(GodotService.MSG_DETACH_VIEW_SURFACE) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
		}
	}

	fun sendTouch(clientId: Int, event: MotionEvent) {
		send(GodotService.MSG_SEND_TOUCH) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putParcelable(GodotService.KEY_MOTION_EVENT, event)
		}
	}

	fun sendMouse(
		clientId: Int,
		action: Int,
		buttons: Int,
		x: Float,
		y: Float,
		deltaX: Float,
		deltaY: Float,
	) {
		send(GodotService.MSG_SEND_MOUSE) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putInt(GodotService.KEY_MOUSE_ACTION, action)
			data.putInt(GodotService.KEY_MOUSE_BUTTONS, buttons)
			data.putFloat(GodotService.KEY_MOUSE_X, x)
			data.putFloat(GodotService.KEY_MOUSE_Y, y)
			data.putFloat(GodotService.KEY_MOUSE_DX, deltaX)
			data.putFloat(GodotService.KEY_MOUSE_DY, deltaY)
		}
	}

	fun sendKey(
		clientId: Int,
		keycode: Int,
		unicode: Int,
		keyLabel: Int,
		pressed: Boolean,
		echo: Boolean,
	) {
		send(GodotService.MSG_SEND_KEY) { data ->
			data.putInt(GodotService.KEY_CLIENT_ID, clientId)
			data.putInt(GodotService.KEY_KEYCODE, keycode)
			data.putInt(GodotService.KEY_UNICODE, unicode)
			data.putInt(GodotService.KEY_KEY_LABEL, keyLabel)
			data.putBoolean(GodotService.KEY_KEY_PRESSED, pressed)
			data.putBoolean(GodotService.KEY_KEY_ECHO, echo)
		}
	}

	/**
	 * Sends an HMI protobuf payload to the render-service engine over Binder.
	 * [payload] is the serialized protobuf message bytes (for example ProtoCanSignalData).
	 */
	fun sendProtobuf(eventName: String, payload: ByteArray) {
		send(GodotService.MSG_SEND_PROTOBUF) { data ->
			data.putString(GodotService.KEY_PROTOBUF_KEY, eventName)
			data.putByteArray(GodotService.KEY_PROTOBUF_DATA, payload)
		}
	}
}
