package org.godotengine.godot.service

import android.app.Service

/**
 * Public contract for project-supplied render-service hooks.
 *
 * The implementation class is selected with the application meta-data named by
 * [GodotService.META_DATA_EXTENSION_CLASS]. It must be public, have a public no-argument
 * constructor, and implement this interface. The engine loads it by class name, so the
 * implementation may be compiled into the service APK as project Java source.
 *
 * All callbacks are optional in the sense that a project may leave the default (empty)
 * implementation; the interface methods themselves are required to be implemented.
 */
interface GodotServiceExtension {
    /**
     * Called from [GodotService.onCreate] before the engine is initialized.
     */
    fun onServiceCreate(service: Service)

    /**
     * Called when the render service is torn down. This can also run just before the
     * service process exits, so do not rely on a later callback.
     */
    fun onServiceDestroy()

    /**
     * Called for every client protobuf event before it is queued for the engine.
     *
     * @return true to consume the event (it is not forwarded to the engine), false to
     *         forward it normally.
     */
    fun onPreEngineMessage(eventName: String, data: ByteArray): Boolean
}
