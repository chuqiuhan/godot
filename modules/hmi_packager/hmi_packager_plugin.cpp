#include "hmi_packager_plugin.h"
#include "hmi_packager.h"

#include "core/config/project_settings.h"
#include "core/object/callable_mp.h"
#include "core/object/message_queue.h"
#include "core/string/ustring.h"

void HmiPackagerPlugin::_notification(int p_what) {
	if (p_what == NOTIFICATION_ENTER_TREE) {
		print_line("[HMI] packager plugin ready");
		add_tool_menu_item("HMI Package (Debug)", callable_mp(this, &HmiPackagerPlugin::_start_package).bind("debug"));
		add_tool_menu_item("HMI Package (Release)", callable_mp(this, &HmiPackagerPlugin::_start_package).bind("release"));
	} else if (p_what == NOTIFICATION_EXIT_TREE) {
		remove_tool_menu_item("HMI Package (Debug)");
		remove_tool_menu_item("HMI Package (Release)");
		if (_build_thread.is_started()) {
			_build_thread.wait_to_finish();
		}
	}
}

HmiPackagerPlugin::~HmiPackagerPlugin() {
	if (_build_thread.is_started()) {
		_build_thread.wait_to_finish();
	}
}

void HmiPackagerPlugin::_start_package(const String &p_mode) {
	if (_running) {
		print_line("[HMI] a package build is already running");
		return;
	}
	_running = true;
	_requested_mode = p_mode;
	_last_result = "running";
	_last_log = String();
	print_line(vformat("[HMI] starting package (%s)...", p_mode));
	_build_thread.start(&HmiPackagerPlugin::_thread_callback, this);
}

void HmiPackagerPlugin::_thread_callback(void *p_user) {
	static_cast<HmiPackagerPlugin *>(p_user)->_run_package_thread();
}

void HmiPackagerPlugin::_run_package_thread() {
	HmiPackageOptions options;
	options.mode = _requested_mode;
	const bool engine_aar_mode = ProjectSettings::get_singleton()->get_setting("engine_aar/enabled", false);
	options.build_engine_aar = engine_aar_mode;
	options.build_client = !engine_aar_mode;
	options.build_aar = !engine_aar_mode;
	options.build_service = !engine_aar_mode;
	options.build_csharp_content = engine_aar_mode;

	String log;
	int result = HmiPackager::run(options, log);
	_last_result = result == 0 ? "succeeded" : vformat("failed (%d)", result);
	_last_log = log;
	MessageQueue::get_singleton()->push_callable(callable_mp(this, &HmiPackagerPlugin::_on_package_finished));
}

void HmiPackagerPlugin::_on_package_finished() {
	if (_build_thread.is_started()) {
		_build_thread.wait_to_finish();
	}
	_running = false;
	if (!_last_log.is_empty()) {
		print_line(_last_log);
	}
	if (_last_result == "succeeded") {
		print_line("[HMI] package completed");
	} else {
		ERR_PRINT(vformat("[HMI] package %s", _last_result));
	}
}
