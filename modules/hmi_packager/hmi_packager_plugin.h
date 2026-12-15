#pragma once

#include "editor/plugins/editor_plugin.h"
#include "core/os/thread.h"

class HmiPackagerPlugin : public EditorPlugin {
	GDCLASS(HmiPackagerPlugin, EditorPlugin);

	Thread _build_thread;
	bool _running = false;
	String _last_result;
	String _last_log;
	String _last_mode;

	String _requested_mode;
	void _start_package(const String &p_mode);
	static void _thread_callback(void *p_user);
	void _run_package_thread();
	void _on_package_finished();

protected:
	static void _bind_methods() {}
	void _notification(int p_what);

public:
	virtual String get_plugin_name() const override { return "HmiPackager"; }
	virtual ~HmiPackagerPlugin();
};
