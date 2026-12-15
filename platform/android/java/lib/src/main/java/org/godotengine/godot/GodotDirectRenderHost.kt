package org.godotengine.godot

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * In-process multi-surface host for native Android apps embedding the engine AAR.
 *
 * This is the no-service counterpart of [org.godotengine.godot.service.GodotRenderClient]:
 * it does not start GodotService, use Binder, or require the render-service APK. The native
 * app hosts a standard GodotActivity/GodotFragment (the primary view), then uses this class
 * to attach additional SurfaceViews to Godot windows bound with `Window.bind_to_client(id)`.
 *
 * The engine must be initialized by the standard GodotActivity/GodotFragment before surfaces
 * are attached. The project is responsible for creating the extra Window nodes and binding
 * them to the client ids.
 */
class GodotDirectRenderHost(context: Context) {
	companion object {
		private const val TAG = "GodotDirectRenderHost"
		private const val MAX_BIND_ATTEMPTS = 500
	}

	private class ViewState(val clientId: Int, var surface: Surface, var windowId: Int = -1)

	private val godot = Godot.getInstance(context.applicationContext)
	private val handler = Handler(Looper.getMainLooper())
	private val states = HashMap<Int, ViewState>()

	fun windowId(clientId: Int): Int = states[clientId]?.windowId ?: GodotLib.getBoundViewWindowId(clientId)

	fun isAttached(clientId: Int): Boolean = states[clientId]?.windowId?.let { it >= 0 } == true

	/**
	 * Attaches an extra surface to the Godot window bound to [clientId].
	 * Can be called from the main thread; the JNI attach runs on the render thread.
	 */
	fun attachSurface(clientId: Int, surface: Surface, width: Int, height: Int) {
		if (!surface.isValid) {
			Log.w(TAG, "attachSurface: invalid surface for client $clientId")
			return
		}
		states[clientId] = ViewState(clientId, surface)
		attachWhenBound(clientId, surface, width, height, 0)
	}

	private fun attachWhenBound(clientId: Int, surface: Surface, width: Int, height: Int, attempt: Int) {
		if (!surface.isValid) {
			Log.w(TAG, "surface became invalid for client $clientId")
			return
		}
		val windowId = GodotLib.getBoundViewWindowId(clientId)
		if (windowId >= 0) {
			states[clientId] = ViewState(clientId, surface, windowId)
			godot.runOnRenderThread {
				val ok = GodotLib.attachSurface(surface, windowId, width, height)
				Log.i(TAG, "attachSurface clientId=$clientId windowId=$windowId ok=$ok")
			}
			return
		}
		if (attempt >= MAX_BIND_ATTEMPTS) {
			Log.e(TAG, "window never bound for client $clientId; call Window.bind_to_client($clientId)")
			return
		}
		handler.postDelayed({
			// Only retry while the same surface is still the active one.
			if (states[clientId]?.surface === surface) {
				attachWhenBound(clientId, surface, width, height, attempt + 1)
			}
		}, 10)
	}

	fun resizeSurface(clientId: Int, width: Int, height: Int) {
		val state = states[clientId] ?: return
		if (state.windowId < 0) {
			return
		}
		godot.runOnRenderThread { GodotLib.resizeSurface(state.windowId, width, height) }
	}

	fun detachSurface(clientId: Int) {
		val state = states.remove(clientId) ?: return
		if (state.windowId >= 0) {
			godot.runOnRenderThread { GodotLib.detachSurface(state.windowId) }
		}
	}

	fun dispatchTouch(clientId: Int, event: MotionEvent) {
		val windowId = states[clientId]?.windowId ?: -1
		if (windowId < 0) {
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

	fun dispatchMouse(
		clientId: Int,
		action: Int,
		buttons: Int,
		x: Float,
		y: Float,
		deltaX: Float,
		deltaY: Float,
	) {
		val windowId = states[clientId]?.windowId ?: -1
		if (windowId < 0) {
			return
		}
		GodotLib.dispatchMouseEventForWindow(
			windowId,
			action,
			buttons,
			x,
			y,
			deltaX,
			deltaY,
			false,
			false,
			1.0f,
			0.0f,
			0.0f,
			false,
		)
	}

	fun dispatchKey(
		clientId: Int,
		keycode: Int,
		unicode: Int,
		keyLabel: Int,
		pressed: Boolean,
		echo: Boolean,
	) {
		val windowId = states[clientId]?.windowId ?: -1
		if (windowId < 0) {
			return
		}
		GodotLib.dispatchKeyEventForWindow(windowId, keycode, unicode, keyLabel, pressed, echo)
	}
}

/**
 * SurfaceView lifecycle helper for [GodotDirectRenderHost]. Attach one binder per extra view.
 */
class GodotDirectSurfaceViewBinder(
	private val host: GodotDirectRenderHost,
	val clientId: Int,
	private val surfaceView: SurfaceView,
) : SurfaceHolder.Callback {
	private var attached = false
	private var released = false

	init {
		surfaceView.holder.addCallback(this)
		surfaceView.post { attachIfReady() }
	}

	override fun surfaceCreated(holder: SurfaceHolder) {
		attachIfReady()
	}

	override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
		if (attached && width > 0 && height > 0) {
			host.resizeSurface(clientId, width, height)
		}
	}

	override fun surfaceDestroyed(holder: SurfaceHolder) {
		if (attached) {
			host.detachSurface(clientId)
			attached = false
		}
	}

	fun release() {
		if (released) {
			return
		}
		released = true
		surfaceView.holder.removeCallback(this)
		if (attached) {
			host.detachSurface(clientId)
			attached = false
		}
	}

	private fun attachIfReady() {
		if (released || attached) {
			return
		}
		val surface = surfaceView.holder.surface
		val width = surfaceView.width.takeIf { it > 0 } ?: surfaceView.holder.surfaceFrame.width()
		val height = surfaceView.height.takeIf { it > 0 } ?: surfaceView.holder.surfaceFrame.height()
		if (!surface.isValid || width <= 0 || height <= 0) {
			return
		}
		host.attachSurface(clientId, surface, width, height)
		attached = true
	}
}
