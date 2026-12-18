package org.godotengine.godot.service

import android.app.Service
import android.content.pm.PackageManager
import android.util.Log

/**
 * Loads and invokes the project-supplied [GodotServiceExtension].
 *
 * The class name comes from the application meta-data named by
 * [GodotService.META_DATA_EXTENSION_CLASS]. It is loaded by name so the engine Android
 * library does not have a compile-time dependency on the project implementation compiled
 * into the service APK.
 *
 * Constructor failures, missing classes, and exceptions from the extension are logged and
 * never propagate into the render service.
 */
internal class GodotServiceExtensionHost private constructor(
    private val extension: GodotServiceExtension,
) {
    fun onServiceCreate(service: Service) {
        try {
            extension.onServiceCreate(service)
        } catch (t: Throwable) {
            Log.e(TAG, "onServiceCreate failed", t)
        }
    }

    fun onServiceDestroy() {
        try {
            extension.onServiceDestroy()
        } catch (t: Throwable) {
            Log.e(TAG, "onServiceDestroy failed", t)
        }
    }

    /**
     * @return true when the extension consumed the event, in which case it must not be
     *         forwarded to the engine.
     */
    fun onPreEngineMessage(eventName: String, data: ByteArray): Boolean {
        return try {
            extension.onPreEngineMessage(eventName, data)
        } catch (t: Throwable) {
            Log.e(TAG, "onPreEngineMessage failed for event '$eventName'", t)
            false
        }
    }

    companion object {
        private const val TAG = "GodotServiceExtension"

        fun load(service: Service): GodotServiceExtensionHost? {
            val className = readClassName(service) ?: return null

            val clazz = try {
                Class.forName(className, true, service.classLoader)
            } catch (t: Throwable) {
                Log.e(TAG, "Unable to load service extension '$className'; hooks disabled", t)
                return null
            }

            val instance = try {
                clazz.getDeclaredConstructor().newInstance()
            } catch (t: Throwable) {
                Log.e(TAG, "Unable to construct service extension '$className' (public no-arg constructor required)", t)
                return null
            }

            if (instance !is GodotServiceExtension) {
                Log.e(TAG, "Service extension '$className' must implement ${GodotServiceExtension::class.java.name}")
                return null
            }

            return GodotServiceExtensionHost(instance)
        }

        private fun readClassName(service: Service): String? {
            return try {
                @Suppress("DEPRECATION")
                val info = service.packageManager.getApplicationInfo(service.packageName, PackageManager.GET_META_DATA)
                info.metaData?.getString(GodotService.META_DATA_EXTENSION_CLASS)?.trim()?.takeIf { it.isNotEmpty() }
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to read render-service extension metadata", t)
                null
            }
        }
    }
}
