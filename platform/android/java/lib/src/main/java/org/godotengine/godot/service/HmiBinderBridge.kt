package org.godotengine.godot.service

import java.util.ArrayDeque

/**
 * Binder <-> Godot bridge for HMI protobuf data.
 *
 * - Godot calls [pull] each frame to receive binary frames forwarded by the service;
 * - Godot calls [send] to push a frame to all connected clients;
 * - the service registers [sender] and calls [push] for client -> engine frames.
 *
 * The byte[] stays binary across the JavaClassWrapper boundary (PackedByteArray).
 * Frame layout returned by [pull]: UTF-8 event name, one 0x00 separator, protobuf payload.
 */
object HmiBinderBridge {
	private const val DEFAULT_QUEUE_LIMIT = 1000
	private val queue = ArrayDeque<Pair<String, ByteArray>>()
	@Volatile
	private var queueLimit = DEFAULT_QUEUE_LIMIT
	@Volatile
	private var sender: ((String, ByteArray) -> Unit)? = null

	@JvmStatic
	fun setQueueLimit(limit: Int) {
		if (limit <= 0) {
			return
		}
		synchronized(queue) {
			queueLimit = limit
			while (queue.size > queueLimit) {
				queue.removeFirst()
			}
		}
	}

	@JvmStatic
	fun setSender(callback: (String, ByteArray) -> Unit) {
		sender = callback
	}

	@JvmStatic
	fun push(key: String, data: ByteArray) {
		synchronized(queue) {
			queue.addLast(key to data)
			// Bound the queue if the engine is not polling yet.
			while (queue.size > queueLimit) {
				queue.removeFirst()
			}
		}
	}

	/** Returns [eventName UTF-8][0x00][protobuf bytes], or an empty array when empty. */
	@JvmStatic
	fun pull(): ByteArray {
		val item = synchronized(queue) { queue.pollFirst() } ?: return ByteArray(0)
		val keyBytes = item.first.toByteArray(Charsets.UTF_8)
		val data = item.second
		val out = ByteArray(keyBytes.size + 1 + data.size)
		System.arraycopy(keyBytes, 0, out, 0, keyBytes.size)
		out[keyBytes.size] = 0
		System.arraycopy(data, 0, out, keyBytes.size + 1, data.size)
		return out
	}

	@JvmStatic
	fun send(key: String, data: ByteArray) {
		sender?.invoke(key, data)
	}
}
