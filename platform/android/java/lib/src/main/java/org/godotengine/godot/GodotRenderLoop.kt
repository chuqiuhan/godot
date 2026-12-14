/**************************************************************************/
/*  GodotRenderLoop.kt                                                    */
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

package org.godotengine.godot

import android.util.Log
import java.util.concurrent.LinkedBlockingQueue

/**
 * Render thread used when the engine must run without any Android surface (render service /
 * early boot).
 *
 * Unlike [org.godotengine.godot.vulkan.VkThread], it does not depend on a `SurfaceView` or on a
 * surface being available: it drives `GodotLib.step()` unconditionally. Surfaces are attached
 * later through `GodotLib.attachSurface` (posted here via [post]).
 *
 * The first `step()` triggers `Main::setup2`, which creates the `DisplayServerAndroid` without a
 * native window; the engine then runs scripts/audio and renders nothing until a surface is
 * attached.
 */
internal class GodotRenderLoop(private val godot: Godot) : Thread("GodotRenderLoop") {
	companion object {
		private val TAG = GodotRenderLoop::class.java.simpleName
	}

	@Volatile
	private var running = true

	private val queue = LinkedBlockingQueue<Runnable>()

	/** Queues a runnable to run on the engine main thread (before the next `step()`). */
	fun post(block: Runnable) {
		queue.add(block)
	}

	fun shutdown() {
		running = false
		interrupt()
	}

	override fun run() {
		Log.v(TAG, "Headless render loop started")
		// `GodotLib.step()` returns the "should swap buffers" hint (and always true during
		// STEP_SETUP), so it must not be used as the exit condition.
		while (running && godot.runStatus != Godot.RunStatus.TERMINATING) {
			val event = queue.poll()
			if (event != null) {
				try {
					event.run()
				} catch (e: Throwable) {
					Log.e(TAG, "Render loop event failed", e)
				}
			}
			GodotLib.step()
		}
		GodotLib.ondestroy()
		Log.v(TAG, "Headless render loop exited")
	}
}
