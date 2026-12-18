/**************************************************************************/
/*  GodotService.kt                                                       */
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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.res.Resources
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.text.TextUtils
import android.util.Log
import android.view.Surface
import android.view.SurfaceControlViewHost
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.CallSuper
import androidx.annotation.RequiresApi
import androidx.core.os.bundleOf
import org.godotengine.godot.Godot
import org.godotengine.godot.GodotHost
import org.godotengine.godot.GodotLib
import org.godotengine.godot.R
import java.lang.ref.WeakReference

/**
 * Specialized [Service] implementation able to host a Godot engine instance.
 *
 * When used remotely (from another process), this component lacks access to an [android.app.Activity]
 * instance, and as such it does not have full access to the set of Godot UI capabilities.
 *
 * Limitations: As of version 4.5, use of vulkan + swappy causes [GodotService] to crash as swappy requires an Activity
 * context. So [GodotService] should be used with OpenGL or with Vulkan with swappy disabled.
 */
open class GodotService : Service() {

	companion object {
		private val TAG = GodotService::class.java.simpleName
		private const val NOTIFICATION_CHANNEL_ID = "godot_render_service"
		private const val NOTIFICATION_ID = 0x60D07
		private const val PENDING_VIEW_FLUSH_DELAY_MS = 50L
		private const val BINDER_QUEUE_LIMIT_RESOURCE = "hmi_binder_queue_limit"

		const val EXTRA_MSG_PAYLOAD = "extraMsgPayload"

		// Application meta-data naming an optional project class with render-service hooks.
		const val META_DATA_EXTENSION_CLASS = "org.godotengine.godot.service.EXTENSION_CLASS"

		// Keys to store / retrieve msg payloads
		const val KEY_COMMAND_LINE_PARAMETERS = "commandLineParameters"
		const val KEY_HOST_TOKEN = "hostToken"
		const val KEY_DISPLAY_ID = "displayId"
		const val KEY_WIDTH = "width"
		const val KEY_HEIGHT = "height"
		const val KEY_SURFACE_PACKAGE = "surfacePackage"
		const val KEY_ENGINE_STATUS = "engineStatus"
		const val KEY_ENGINE_ERROR = "engineError"
		const val KEY_CLIENT_ID = "clientId"
		const val KEY_WINDOW_ID = "windowId"
		const val KEY_SURFACE = "surface"
		const val KEY_VIEW_STATUS = "viewStatus"
		const val KEY_MOTION_EVENT = "motionEvent"
		const val KEY_MOUSE_ACTION = "mouseAction"
		const val KEY_MOUSE_BUTTONS = "mouseButtons"
		const val KEY_MOUSE_X = "mouseX"
		const val KEY_MOUSE_Y = "mouseY"
		const val KEY_MOUSE_DX = "mouseDX"
		const val KEY_MOUSE_DY = "mouseDY"
		const val KEY_KEYCODE = "keycode"
		const val KEY_UNICODE = "unicode"
		const val KEY_KEY_LABEL = "keyLabel"
		const val KEY_KEY_PRESSED = "keyPressed"
		const val KEY_KEY_ECHO = "keyEcho"
		const val KEY_PROTOBUF_KEY = "protobufKey"
		const val KEY_PROTOBUF_DATA = "protobufData"

		// Set of commands from the client to the service
		const val MSG_INIT_ENGINE = 0
		const val MSG_START_ENGINE = MSG_INIT_ENGINE + 1
		const val MSG_STOP_ENGINE = MSG_START_ENGINE + 1
		const val MSG_DESTROY_ENGINE = MSG_STOP_ENGINE + 1
		const val MSG_CREATE_VIEW = MSG_DESTROY_ENGINE + 1
		const val MSG_ATTACH_VIEW_SURFACE = MSG_CREATE_VIEW + 1
		const val MSG_RESIZE_VIEW_SURFACE = MSG_ATTACH_VIEW_SURFACE + 1
		const val MSG_DETACH_VIEW_SURFACE = MSG_RESIZE_VIEW_SURFACE + 1
		const val MSG_SEND_TOUCH = MSG_DETACH_VIEW_SURFACE + 1
		const val MSG_SEND_MOUSE = MSG_SEND_TOUCH + 1
		const val MSG_SEND_KEY = MSG_SEND_MOUSE + 1

		@RequiresApi(Build.VERSION_CODES.R)
		const val MSG_WRAP_ENGINE_WITH_SCVH = MSG_SEND_KEY + 1
		const val MSG_SEND_PROTOBUF = MSG_WRAP_ENGINE_WITH_SCVH + 1
		const val MSG_PROTOBUF_PUSH = MSG_SEND_PROTOBUF + 1

		// Set of commands from the service to the client
		const val MSG_ENGINE_ERROR = 100
		const val MSG_ENGINE_STATUS_UPDATE = 101
		const val MSG_ENGINE_RESTART_REQUESTED = 102
		const val MSG_VIEW_STATUS_UPDATE = 103
	}

	enum class ViewStatus {
		CREATED,
		ATTACHED,
		RESIZED,
		DETACHED,
		NOT_BOUND,
		ERROR,
	}


	enum class EngineStatus {
		INITIALIZED,
		SCVH_CREATED,
		STARTED,
		STOPPED,
		DESTROYED,
	}

	enum class EngineError {
		ALREADY_BOUND,
		INIT_FAILED,
		SCVH_CREATION_FAILED,
	}

	/**
	 * Used to subscribe to engine's updates.
	 */
	private class RemoteListener(val replyTo: Messenger) {
		/** SCVH host owned by this client connection (API 30+). */
		var viewHost: SurfaceControlViewHost? = null

		fun onEngineError(error: EngineError, extras: Bundle? = null) {
			try {
				replyTo.send(Message.obtain().apply {
					what = MSG_ENGINE_ERROR
					data.putString(KEY_ENGINE_ERROR, error.name)
					if (extras != null && !extras.isEmpty) {
						data.putAll(extras)
					}
				})
			} catch (e: RemoteException) {
				Log.e(TAG, "Unable to send engine error", e)
			}
		}

		fun onEngineStatusUpdate(status: EngineStatus, extras: Bundle? = null) {
			try {
				replyTo.send(Message.obtain().apply {
					what = MSG_ENGINE_STATUS_UPDATE
					data.putString(KEY_ENGINE_STATUS, status.name)
					if (extras != null && !extras.isEmpty) {
						data.putAll(extras)
					}
				})
			} catch (e: RemoteException) {
				Log.e(TAG, "Unable to send engine status update", e)
			}

			if (status == EngineStatus.DESTROYED) {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && viewHost != null) {
					Log.d(TAG, "Releasing SurfaceControlViewHost")
					viewHost?.release()
					viewHost = null
				}
			}
		}

		fun onEngineRestartRequested() {
			try {
				replyTo.send(Message.obtain(null, MSG_ENGINE_RESTART_REQUESTED))
			} catch (e: RemoteException) {
				Log.w(TAG, "Unable to send restart request", e)
			}
		}

		fun onViewStatus(status: ViewStatus, clientId: Int, windowId: Int) {
			try {
				replyTo.send(Message.obtain().apply {
					what = MSG_VIEW_STATUS_UPDATE
					data.putString(KEY_VIEW_STATUS, status.name)
					data.putInt(KEY_CLIENT_ID, clientId)
					data.putInt(KEY_WINDOW_ID, windowId)
				})
			} catch (e: RemoteException) {
				Log.e(TAG, "Unable to send view status", e)
			}
		}

		fun onProtobuf(key: String, payload: ByteArray) {
			try {
				replyTo.send(Message.obtain().apply {
					what = MSG_PROTOBUF_PUSH
					data.putString(KEY_PROTOBUF_KEY, key)
					data.putByteArray(KEY_PROTOBUF_DATA, payload)
				})
			} catch (e: RemoteException) {
				Log.e(TAG, "Unable to push protobuf data", e)
			}
		}
	}

	/**
	 * Handler of incoming messages from remote clients.
	 */
	private class IncomingHandler(private val serviceRef: WeakReference<GodotService>) : Handler() {

		override fun handleMessage(msg: Message) {
			val service = serviceRef.get() ?: return

			Log.d(TAG, "HandleMessage: $msg")

			if (msg.replyTo == null) {
				// Messages for this handler must have a valid 'replyTo' field
				super.handleMessage(msg)
				return
			}

			try {
				val connectionListener = service.getOrCreateListener(msg.replyTo)

				when (msg.what) {
					MSG_INIT_ENGINE -> service.initEngine(connectionListener, msg.data.getStringArray(KEY_COMMAND_LINE_PARAMETERS))

					MSG_START_ENGINE -> service.startEngine(connectionListener)

					MSG_STOP_ENGINE -> service.stopEngine()

					MSG_DESTROY_ENGINE -> service.destroyEngine()

					MSG_CREATE_VIEW -> service.createView(
						connectionListener,
						msg.data.getInt(KEY_CLIENT_ID),
						msg.data.getInt(KEY_WIDTH),
						msg.data.getInt(KEY_HEIGHT),
					)

					MSG_ATTACH_VIEW_SURFACE -> {
						val surface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
							msg.data.getParcelable(KEY_SURFACE, Surface::class.java)
						} else {
							@Suppress("DEPRECATION")
							msg.data.getParcelable(KEY_SURFACE)
						}
						service.attachViewSurface(
							connectionListener,
							msg.data.getInt(KEY_CLIENT_ID),
							surface,
							msg.data.getInt(KEY_WIDTH),
							msg.data.getInt(KEY_HEIGHT),
						)
					}

					MSG_RESIZE_VIEW_SURFACE -> service.resizeViewSurface(
						connectionListener,
						msg.data.getInt(KEY_CLIENT_ID),
						msg.data.getInt(KEY_WIDTH),
						msg.data.getInt(KEY_HEIGHT),
					)

					MSG_DETACH_VIEW_SURFACE -> service.detachViewSurface(
						connectionListener,
						msg.data.getInt(KEY_CLIENT_ID),
					)

					MSG_SEND_TOUCH -> {
						val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
							msg.data.getParcelable(KEY_MOTION_EVENT, MotionEvent::class.java)
						} else {
							@Suppress("DEPRECATION")
							msg.data.getParcelable(KEY_MOTION_EVENT)
						}
						service.sendTouch(
							connectionListener,
							msg.data.getInt(KEY_CLIENT_ID),
							event,
						)
					}

					MSG_SEND_MOUSE -> service.sendMouse(
						msg.data.getInt(KEY_CLIENT_ID),
						msg.data.getInt(KEY_MOUSE_ACTION),
						msg.data.getInt(KEY_MOUSE_BUTTONS),
						msg.data.getFloat(KEY_MOUSE_X),
						msg.data.getFloat(KEY_MOUSE_Y),
						msg.data.getFloat(KEY_MOUSE_DX),
						msg.data.getFloat(KEY_MOUSE_DY),
					)

					MSG_SEND_KEY -> service.sendKey(
						msg.data.getInt(KEY_CLIENT_ID),
						msg.data.getInt(KEY_KEYCODE),
						msg.data.getInt(KEY_UNICODE),
						msg.data.getInt(KEY_KEY_LABEL),
						msg.data.getBoolean(KEY_KEY_PRESSED),
						msg.data.getBoolean(KEY_KEY_ECHO),
					)

					MSG_SEND_PROTOBUF -> {
						val key = msg.data.getString(KEY_PROTOBUF_KEY) ?: ""
						val data = msg.data.getByteArray(KEY_PROTOBUF_DATA) ?: ByteArray(0)
						Log.d(TAG, "Protobuf from client key=$key bytes=${data.size}")
						if (service.serviceExtension?.onPreEngineMessage(key, data) == true) {
							Log.d(TAG, "Protobuf event intercepted by service extension key=$key")
						} else {
							HmiBinderBridge.push(key, data)
						}
					}

					MSG_WRAP_ENGINE_WITH_SCVH -> {
						if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
							Log.e(TAG, "SDK version is less than the minimum required (${Build.VERSION_CODES.R})")
							connectionListener.onEngineError(EngineError.SCVH_CREATION_FAILED)
							return
						}

						var currentViewHost = connectionListener.viewHost
						if (currentViewHost != null) {
							Log.i(TAG, "Attached Godot engine to SurfaceControlViewHost")
							connectionListener.onEngineStatusUpdate(
								EngineStatus.SCVH_CREATED,
								bundleOf(KEY_SURFACE_PACKAGE to currentViewHost.surfacePackage)
							)
							return
						}

						val msgData = msg.data
						if (msgData.isEmpty) {
							Log.e(TAG, "Invalid message data from binding client.. Aborting")
							connectionListener.onEngineError(EngineError.SCVH_CREATION_FAILED)
							return
						}

						val hostToken = msgData.getBinder(KEY_HOST_TOKEN)
						val width = msgData.getInt(KEY_WIDTH)
						val height = msgData.getInt(KEY_HEIGHT)
						val displayId = msgData.getInt(KEY_DISPLAY_ID)
						val display = service.getSystemService(DisplayManager::class.java)
							.getDisplay(displayId)

						// Headless services have no Godot container; host a plain SurfaceView and
						// attach its surface to the engine main window instead.
						val hostView = service.godot.containerLayout
							?: service.createScvhSurfaceView(width, height)

						Log.d(TAG, "Setting up SurfaceControlViewHost")
						currentViewHost = SurfaceControlViewHost(service, display, hostToken).apply {
							setView(hostView, width, height)

							Log.i(TAG, "Attached Godot engine to SurfaceControlViewHost")
							connectionListener.onEngineStatusUpdate(
								EngineStatus.SCVH_CREATED,
								bundleOf(KEY_SURFACE_PACKAGE to surfacePackage)
							)
						}
						connectionListener.viewHost = currentViewHost
					}

					else -> super.handleMessage(msg)
				}
			} catch (e: RemoteException) {
				Log.e(TAG, "Unable to handle message", e)
			}
		}
	}

	private inner class GodotServiceHost : GodotHost {
		override fun getActivity() = null
		override fun getGodot() = this@GodotService.godot
		override fun getCommandLine() = commandLineParams

		override fun runOnHostThread(action: Runnable) {
			if (Thread.currentThread() != handler.looper.thread) {
				handler.post(action)
			} else {
				action.run()
			}
		}

		override fun onGodotForceQuit(instance: Godot) {
			if (instance === godot) {
				Log.d(TAG, "Force quitting Godot service")
				forceQuitService()
			}
		}

		override fun onGodotRestartRequested(instance: Godot) {
			if (instance === godot) {
				Log.d(TAG, "Restarting Godot service")
				broadcastRestartRequested()
			}
		}
	}

	private val commandLineParams = ArrayList<String>()
	private val handler = IncomingHandler(WeakReference(this))
	private val messenger = Messenger(handler)
	private val godotHost = GodotServiceHost()

	private val godot: Godot by lazy { Godot.getInstance(applicationContext) }
	private val listeners = HashMap<IBinder, RemoteListener>()
	private var serviceExtension: GodotServiceExtensionHost? = null
	private var serviceExtensionDestroyed = false

	private fun getOrCreateListener(replyTo: Messenger): RemoteListener {
		val key = replyTo.binder
		val existing = listeners[key]
		if (existing != null) {
			return existing
		}
		val listener = RemoteListener(replyTo)
		listeners[key] = listener
		try {
			replyTo.binder.linkToDeath({
				handler.post { removeClient(key) }
			}, 0)
		} catch (e: RemoteException) {
			Log.w(TAG, "Unable to link client death", e)
		}
		return listener
	}

	private fun removeClient(key: IBinder) {
		val listener = listeners.remove(key) ?: return
		val owned = views.filterValues { it.owner === listener }
		for ((clientId, state) in owned) {
			val windowId = state.windowId
			state.pendingAttach = false
			state.attachGeneration += 1
			state.windowId = -1
			state.surface = null
			if (windowId >= 0) {
				godot.runOnRenderThread { GodotLib.detachSurface(windowId) }
			}
			views.remove(clientId)
			Log.i(TAG, "Client died; detached clientId=$clientId windowId=$windowId")
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			listener.viewHost?.release()
			listener.viewHost = null
		}
	}

	private fun broadcastEngineStatus(status: EngineStatus) {
		listeners.values.toList().forEach { it.onEngineStatusUpdate(status) }
	}

	private fun broadcastRestartRequested() {
		listeners.values.toList().forEach { it.onEngineRestartRequested() }
	}

	private fun broadcastProtobuf(key: String, data: ByteArray) {
		listeners.values.toList().forEach { it.onProtobuf(key, data) }
	}

	// Render-service view states, keyed by logical client id (multiple surfaces per client).
	private data class ViewState(
		val clientId: Int,
		var windowId: Int = -1,
		var surface: Surface? = null,
		var owner: RemoteListener? = null,
		var pendingAttach: Boolean = false,
		var pendingLogged: Boolean = false,
		var pendingWidth: Int = 0,
		var pendingHeight: Int = 0,
		var attachGeneration: Long = 0,
	)

	private val views = HashMap<Int, ViewState>()
	private var pendingViewFlushScheduled = false
	private val pendingViewFlushRunnable = Runnable { flushPendingViews() }

	override fun onCreate() {
		Log.d(TAG, "OnCreate")
		super.onCreate()
		serviceExtension = GodotServiceExtensionHost.load(this)
		serviceExtension?.onServiceCreate(this)
		startRenderServiceForeground()
		configureBinderQueueLimit()
		HmiBinderBridge.setSender { key, data ->
			handler.post { broadcastProtobuf(key, data) }
		}
	}

	private fun configureBinderQueueLimit() {
		val resources = applicationContext.resources
		val resourceId = resources.getIdentifier(
			BINDER_QUEUE_LIMIT_RESOURCE,
			"integer",
			applicationContext.packageName,
		)
		if (resourceId == 0) {
			return
		}
		try {
			val limit = resources.getInteger(resourceId)
			if (limit > 0) {
				HmiBinderBridge.setQueueLimit(limit)
				Log.i(TAG, "HmiBinderBridge queue limit=$limit")
			} else {
				Log.w(TAG, "Ignoring invalid $BINDER_QUEUE_LIMIT_RESOURCE=$limit")
			}
		} catch (e: Resources.NotFoundException) {
			Log.w(TAG, "Unable to read $BINDER_QUEUE_LIMIT_RESOURCE", e)
		}
	}

	private fun startRenderServiceForeground() {
		try {
			val notificationManager = getSystemService(NotificationManager::class.java)
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
				notificationManager?.createNotificationChannel(
					NotificationChannel(
						NOTIFICATION_CHANNEL_ID,
						"Godot render service",
						NotificationManager.IMPORTANCE_LOW,
					)
				)
			}
			val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
				Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
			} else {
				Notification.Builder(this)
			}
			val notification = builder
				.setContentTitle("Godot render service")
				.setContentText("Engine running without a surface")
				.setSmallIcon(android.R.drawable.ic_media_play)
				.setOngoing(true)
				.build()
			startForeground(NOTIFICATION_ID, notification)
		} catch (e: Exception) {
			// A bound service may be started from the background; keep running even if FGS is denied.
			Log.w(TAG, "Unable to enter foreground mode", e)
		}
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		// Dispatch the start payload to the incoming handler
		Log.d(TAG, "Processing start command $intent")
		val msg = intent?.getParcelableExtra<Message>(EXTRA_MSG_PAYLOAD)
		if (msg != null) {
			handler.sendMessage(msg)
		}
		return START_NOT_STICKY
	}

	@CallSuper
	protected open fun updateCommandLineParams(args: List<String>) {
		// Update the list of command line params with the new args
		commandLineParams.clear()
		if (args.isNotEmpty()) {
			commandLineParams.addAll(args)
		}
	}

	private fun performEngineInitialization(): Boolean {
		Log.d(TAG, "Performing engine initialization (surface-less)")
		try {
			// Initialize the Godot instance
			if (!godot.initEngine(godotHost, godotHost.commandLine, godotHost.getHostPlugins(godot))) {
				throw IllegalStateException("Unable to initialize Godot engine layer")
			}

			// Render service: run the engine without any Surface; clients attach surfaces later.
			if (!godot.startHeadlessRenderLoop(godotHost)) {
				throw IllegalStateException("Unable to start the engine render loop")
			}
			return true
		} catch (e: IllegalStateException) {
			Log.e(TAG, "Engine initialization failed", e)
			val errorMessage = if (TextUtils.isEmpty(e.message)
			) {
				getString(R.string.error_engine_setup_message)
			} else {
				e.message!!
			}
			godot.alert(errorMessage, getString(R.string.text_error_title)) { godot.destroyAndKillProcess() }
			return false
		}
	}

	override fun onDestroy() {
		Log.d(TAG, "OnDestroy")
		notifyServiceDestroy()
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			stopForeground(STOP_FOREGROUND_REMOVE)
		} else {
			@Suppress("DEPRECATION")
			stopForeground(true)
		}
		super.onDestroy()
		destroyEngine()
	}

	private fun forceQuitService() {
		Log.d(TAG, "Force quitting service")
		notifyServiceDestroy()
		stopSelf()
		Process.killProcess(Process.myPid())
		Runtime.getRuntime().exit(0)
	}

	private fun notifyServiceDestroy() {
		if (serviceExtensionDestroyed) {
			return
		}
		serviceExtensionDestroyed = true
		serviceExtension?.onServiceDestroy()
		serviceExtension = null
	}

	override fun onBind(intent: Intent?): IBinder? = messenger.binder

	override fun onUnbind(intent: Intent?): Boolean {
		if (listeners.isEmpty()) {
			stopEngine()
		}
		return false
	}

	private fun initEngine(listener: RemoteListener, args: Array<String>?): Boolean {
		if (!godot.isNativeInitialized()) {
			if (!args.isNullOrEmpty()) {
				updateCommandLineParams(args.asList())
			}

			if (!performEngineInitialization()) {
				Log.e(TAG, "Unable to initialize Godot engine")
				return false
			}
			Log.i(TAG, "Engine initialization complete!")
		}
		listener.onEngineStatusUpdate(EngineStatus.INITIALIZED)
		return true
	}

	private fun startEngine(listener: RemoteListener) {
		if (!godot.isNativeInitialized()) {
			Log.e(TAG, "Attempting to start uninitialized Godot engine instance")
			return
		}

		// The headless loop already started/resumed the engine during initialization.
		Log.d(TAG, "Starting Godot engine (surface-less loop already running)")
		listener.onEngineStatusUpdate(EngineStatus.STARTED)
	}

	private fun stopEngine() {
		if (!godot.isNativeInitialized()) {
			Log.e(TAG, "Attempting to stop uninitialized Godot engine instance")
			return
		}

		Log.d(TAG, "Stopping Godot engine")
		godot.onPause(godotHost)
		godot.onStop(godotHost)

		broadcastEngineStatus(EngineStatus.STOPPED)
	}

	private fun destroyEngine() {
		notifyServiceDestroy()
		if (!godot.isNativeInitialized()) {
			return
		}

		godot.onDestroy(godotHost)

		broadcastEngineStatus(EngineStatus.DESTROYED)
		handler.removeCallbacks(pendingViewFlushRunnable)
		pendingViewFlushScheduled = false
		views.clear()
		listeners.clear()
		forceQuitService()
	}

	// ---------------------------------------------------------------------------------------------
	// Render service view API (client surface mode)
	// ---------------------------------------------------------------------------------------------

	private fun createScvhSurfaceView(width: Int, height: Int): SurfaceView {
		val surfaceView = SurfaceView(this)
		surfaceView.layoutParams = FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.MATCH_PARENT,
		)
		surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
			override fun surfaceCreated(holder: SurfaceHolder) {
				godot.runOnRenderThread {
					val ok = GodotLib.attachSurface(holder.surface, 0, width, height)
					Log.i(TAG, "SCVH attachSurface(main) ok=$ok")
				}
			}

			override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
				godot.runOnRenderThread { GodotLib.resizeSurface(0, width, height) }
			}

			override fun surfaceDestroyed(holder: SurfaceHolder) {
				godot.runOnRenderThread { GodotLib.detachSurface(0) }
			}
		})
		return surfaceView
	}

	private fun createView(listener: RemoteListener, clientId: Int, width: Int, height: Int) {
		// Preserve an attach that arrived before createView; creating the logical view must
		// not discard the pending surface.
		val state = views.getOrPut(clientId) { ViewState(clientId) }
		state.owner = listener
		Log.i(TAG, "createView clientId=$clientId size=${width}x$height")
		listener.onViewStatus(ViewStatus.CREATED, clientId, -1)
		if (state.pendingAttach) {
			flushPendingViewAttach(clientId)
		}
	}

	private fun attachViewSurface(listener: RemoteListener, clientId: Int, surface: Surface?, width: Int, height: Int) {
		if (surface == null || !surface.isValid) {
			Log.e(TAG, "attachViewSurface: invalid surface for clientId=$clientId")
			listener.onViewStatus(ViewStatus.ERROR, clientId, -1)
			return
		}
		val state = views.getOrPut(clientId) { ViewState(clientId) }
		val oldWindowId = state.windowId
		state.owner = listener
		state.surface = surface
		state.windowId = -1
		state.pendingAttach = true
		state.pendingLogged = false
		state.pendingWidth = width
		state.pendingHeight = height
		state.attachGeneration += 1
		if (oldWindowId >= 0) {
			godot.runOnRenderThread { GodotLib.detachSurface(oldWindowId) }
		}
		Log.i(
			TAG,
			"attachViewSurface clientId=$clientId size=${width}x$height",
		)
		flushPendingViewAttach(clientId)
	}

	/**
	 * Tries to attach all pending surfaces. A client surface can arrive before the Godot
	 * project has created and bound the native Window for its client id, so pending surfaces
	 * are kept until [GodotLib.getBoundViewWindowId] resolves instead of timing out.
	 */
	private fun flushPendingViews() {
		pendingViewFlushScheduled = false
		val pendingClients = views.values.filter { it.pendingAttach }.map { it.clientId }
		for (clientId in pendingClients) {
			flushPendingViewAttach(clientId)
		}
		if (views.values.any { it.pendingAttach }) {
			schedulePendingViewFlush()
		}
	}

	private fun schedulePendingViewFlush() {
		if (pendingViewFlushScheduled || views.values.none { it.pendingAttach }) {
			return
		}
		pendingViewFlushScheduled = true
		handler.postDelayed(pendingViewFlushRunnable, PENDING_VIEW_FLUSH_DELAY_MS)
	}

	private fun flushPendingViewAttach(clientId: Int) {
		val state = views[clientId] ?: return
		if (!state.pendingAttach) {
			return
		}
		val surface = state.surface
		if (surface == null) {
			state.pendingAttach = false
			return
		}
		if (!surface.isValid) {
			Log.w(TAG, "Pending view surface became invalid while waiting for binding (clientId=$clientId)")
			state.pendingAttach = false
			state.pendingWidth = 0
			state.pendingHeight = 0
			state.owner?.onViewStatus(ViewStatus.ERROR, clientId, -1)
			return
		}
		// Safe to call from the service main thread: the mapping is mutex-protected.
		val windowId = GodotLib.getBoundViewWindowId(clientId)
		if (windowId < 0) {
			// The Godot project has not created/bound its Window for this client id yet.
			// Keep the surface pending and check again shortly.
			if (!state.pendingLogged) {
				state.pendingLogged = true
				Log.i(TAG, "View surface pending for clientId=$clientId; waiting for Window.bind_to_client")
			}
			schedulePendingViewFlush()
			return
		}
		val width = state.pendingWidth
		val height = state.pendingHeight
		val generation = state.attachGeneration
		state.pendingAttach = false
		state.windowId = windowId
		Log.i(TAG, "Flushing pending surface clientId=$clientId windowId=$windowId size=${width}x$height")
		godot.runOnRenderThread {
			val ok = GodotLib.attachSurface(surface, windowId, width, height)
			Log.i(TAG, "attachSurface clientId=$clientId windowId=$windowId ok=$ok")
			handler.post {
				if (views[clientId] !== state || state.attachGeneration != generation || state.windowId != windowId) {
					// A newer attach/detach or client death superseded this attach attempt.
					return@post
				}
				if (ok) {
					state.owner?.onViewStatus(ViewStatus.ATTACHED, clientId, windowId)
				} else {
					state.windowId = -1
					state.owner?.onViewStatus(ViewStatus.ERROR, clientId, windowId)
				}
			}
		}
	}

	private fun resizeViewSurface(listener: RemoteListener, clientId: Int, width: Int, height: Int) {
		val state = views[clientId]
		if (state == null) {
			Log.w(TAG, "resizeViewSurface: unknown clientId=$clientId")
			return
		}
		if (state.pendingAttach) {
			state.pendingWidth = width
			state.pendingHeight = height
			Log.i(TAG, "resizeViewSurface: updating pending size clientId=$clientId size=${width}x$height")
			flushPendingViewAttach(clientId)
			return
		}
		if (state.windowId < 0) {
			Log.w(TAG, "resizeViewSurface: view not attached yet (clientId=$clientId)")
			return
		}
		val windowId = state.windowId
		godot.runOnRenderThread { GodotLib.resizeSurface(windowId, width, height) }
		listener.onViewStatus(ViewStatus.RESIZED, clientId, windowId)
	}

	private fun detachViewSurface(listener: RemoteListener, clientId: Int) {
		val state = views[clientId]
		val windowId = state?.windowId ?: -1
		if (state != null) {
			state.pendingAttach = false
			state.pendingWidth = 0
			state.pendingHeight = 0
			state.attachGeneration += 1
			state.windowId = -1
			state.surface = null
		}
		if (windowId >= 0) {
			godot.runOnRenderThread { GodotLib.detachSurface(windowId) }
		}
		listener.onViewStatus(ViewStatus.DETACHED, clientId, windowId)
	}

	private fun sendTouch(listener: RemoteListener, clientId: Int, event: MotionEvent?) {
		val windowId = views[clientId]?.windowId ?: -1
		if (event == null || windowId < 0) {
			return
		}
		val pointerCount = event.pointerCount
		val positions = FloatArray(pointerCount * 6)
		for (i in 0 until pointerCount) {
			positions[i * 6] = event.getPointerId(i).toFloat()
			positions[i * 6 + 1] = event.getX(i)
			positions[i * 6 + 2] = event.getY(i)
			positions[i * 6 + 3] = event.getPressure(i)
			positions[i * 6 + 4] = event.getAxisValue(MotionEvent.AXIS_TILT, i)
			positions[i * 6 + 5] = 0f
		}
		val pointerId = event.getPointerId(event.actionIndex)
		GodotLib.dispatchTouchEventForWindow(
			windowId,
			event.actionMasked,
			pointerId,
			pointerCount,
			positions,
			false,
			false,
		)
	}

	private fun sendMouse(clientId: Int, action: Int, buttons: Int, x: Float, y: Float, dx: Float, dy: Float) {
		val windowId = views[clientId]?.windowId ?: -1
		if (windowId < 0) {
			return
		}
		GodotLib.dispatchMouseEventForWindow(
			windowId,
			action,
			buttons,
			x,
			y,
			dx,
			dy,
			false,
			false,
			1.0f,
			0.0f,
			0.0f,
			false,
		)
	}

	private fun sendKey(clientId: Int, keycode: Int, unicode: Int, keyLabel: Int, pressed: Boolean, echo: Boolean) {
		val windowId = views[clientId]?.windowId ?: -1
		if (windowId < 0) {
			return
		}
		GodotLib.dispatchKeyEventForWindow(windowId, keycode, unicode, keyLabel, pressed, echo)
	}

}
