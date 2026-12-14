package org.godotengine.godot.service

import android.util.Base64
import java.util.ArrayDeque

/**
 * Binder <-> Godot bridge for HMI protobuf data.
 *
 * - Godot calls [pull] each frame to receive binary frames forwarded by the service;
 * - Godot calls [send] to push a frame to all connected clients;
 * - the service registers [sender] and calls [push] for client -> engine frames.
 *
 * Payloads cross the JavaClassWrapper boundary as base64 strings (binary-safe).
 */
object HmiBinderBridge {
	private val queue = ArrayDeque<Pair<String, ByteArray>>()
	@Volatile
	private var sender: ((String, ByteArray) -> Unit)? = null

	@JvmStatic
	fun setSender(callback: (String, ByteArray) -> Unit) {
		sender = callback
	}

	@JvmStatic
	fun push(key: String, data: ByteArray) {
		synchronized(queue) {
			queue.addLast(key to data)
			// Bound the queue if the engine is not polling yet.
			while (queue.size > 256) {
				queue.removeFirst()
			}
		}
	}

	/** Returns "event\u0001base64" or "" when empty. */
	@JvmStatic
	fun pull(): String {
		val item = synchronized(queue) { queue.pollFirst() } ?: return ""
		return item.first + "\u0001" + Base64.encodeToString(item.second, Base64.NO_WRAP)
	}

	@JvmStatic
	fun send(key: String, dataBase64: String) {
		val bytes = try {
			Base64.decode(dataBase64, Base64.NO_WRAP)
		} catch (e: IllegalArgumentException) {
			return
		}
		sender?.invoke(key, bytes)
	}
}
