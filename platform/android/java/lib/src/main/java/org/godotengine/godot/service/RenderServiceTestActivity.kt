/**************************************************************************/
/*  RenderServiceTestActivity.kt                                          */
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

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Minimal M2 render-service client used by `C:\Work\Godot\multiview_test`.
 *
 * It binds [GodotService] (which runs the engine without a surface), asks for a view for
 * client id 1, and attaches its own `SurfaceView` to that view. The Godot project must create a
 * native `Window` and call `window.bind_to_client(1)`.
 *
 * This activity is not exported by default; the consuming app declares it in its manifest
 * (optionally with `android:process` for the service).
 */
class RenderServiceTestActivity : Activity(), GodotRenderClient.Listener {
	companion object {
		private val TAG = "RenderServiceTest"
		private const val CLIENT_ID = 1
	}

	private lateinit var client: GodotRenderClient
	private lateinit var surfaceView: SurfaceView
	private lateinit var statusView: TextView
	@Volatile
	private var attached = false
	@Volatile
	private var pendingAttach = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)

		val root = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			layoutParams = FrameLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT,
			)
		}
		statusView = TextView(this).apply {
			text = "M2 render service test\nclientId=$CLIENT_ID"
			setPadding(24, 24, 24, 12)
		}
		val attachButton = Button(this).apply {
			text = "Attach view surface"
			setOnClickListener { attachWhenReady() }
		}
		surfaceView = SurfaceView(this).apply {
			layoutParams = LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				0,
				1f,
			)
			holder.addCallback(object : SurfaceHolder.Callback {
				override fun surfaceCreated(holder: SurfaceHolder) {
					Log.i(TAG, "surfaceCreated ${surfaceView.width}x${surfaceView.height}")
					attachWhenReady()
				}

				override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
					if (attached) {
						client.resizeSurface(CLIENT_ID, width, height)
					}
				}

				override fun surfaceDestroyed(holder: SurfaceHolder) {
					Log.i(TAG, "surfaceDestroyed")
					if (attached) {
						client.detachSurface(CLIENT_ID)
						attached = false
					}
				}
			})
			setOnTouchListener { _, event ->
				if (attached) {
					client.sendTouch(CLIENT_ID, event)
					true
				} else {
					false
				}
			}
		}

		root.addView(statusView)
		root.addView(attachButton)
		root.addView(surfaceView)
		setContentView(root)

		client = GodotRenderClient(this, ComponentName(this, GodotService::class.java))
		client.bind(this)
	}

	override fun onDestroy() {
		if (attached) {
			client.detachSurface(CLIENT_ID)
		}
		client.unbind()
		super.onDestroy()
	}

	override fun onConnected() {
		runOnUiThread {
			statusView.text = "Service connected, initializing engine…"
			// When the APK does not embed the project (e.g. a loose test build), pass a pack
			// path via `adb ... --es main_pack /sdcard/.../game.pck`.
			val packPath = intent?.getStringExtra("main_pack")
			val args = if (packPath.isNullOrEmpty()) {
				arrayOf("--verbose")
			} else {
				arrayOf("--verbose", "--main-pack", packPath)
			}
			client.initEngine(args)
		}
	}

	override fun onDisconnected() {
		runOnUiThread { statusView.text = "Service disconnected" }
	}

	override fun onEngineStatus(status: GodotService.EngineStatus, extras: Bundle?) {
		Log.i(TAG, "Engine status: $status")
		if (status == GodotService.EngineStatus.INITIALIZED) {
			client.createView(CLIENT_ID, surfaceView.width.coerceAtLeast(1), surfaceView.height.coerceAtLeast(1))
			runOnUiThread { statusView.text = "Engine initialized, waiting for view surface" }
			// surfaceCreated may have fired before the service was connected.
			attachWhenReady()
		}
	}

	override fun onViewStatus(status: GodotService.ViewStatus, clientId: Int, windowId: Int) {
		Log.i(TAG, "View status: $status clientId=$clientId windowId=$windowId")
		if (clientId != CLIENT_ID) {
			return
		}
		if (status == GodotService.ViewStatus.ATTACHED) {
			attached = true
			runOnUiThread { statusView.text = "View attached (windowId=$windowId)" }
		} else if (status == GodotService.ViewStatus.NOT_BOUND) {
			runOnUiThread { statusView.text = "View not bound: project must call Window.bind_to_client($CLIENT_ID)" }
		}
	}

	override fun onEngineError(error: GodotService.EngineError) {
		Log.e(TAG, "Engine error: $error")
		runOnUiThread { statusView.text = "Engine error: $error" }
	}

	private fun attachWhenReady() {
		val surface = surfaceView.holder.surface
		if (!surface.isValid || surfaceView.width <= 0 || surfaceView.height <= 0) {
			pendingAttach = true
			statusView.text = "Surface not ready yet…"
			return
		}
		pendingAttach = false
		statusView.text = "Attaching surface (clientId=$CLIENT_ID)…"
		client.attachSurface(CLIENT_ID, surface, surfaceView.width, surfaceView.height)
	}
}
