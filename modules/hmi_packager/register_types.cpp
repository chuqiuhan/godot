#include "register_types.h"

#include "hmi_packager_plugin.h"

#include "core/config/project_settings.h"

#ifdef TOOLS_ENABLED
#include "editor/plugins/editor_plugin.h"
#endif

void initialize_hmi_packager_module(ModuleInitializationLevel p_level) {
	if (p_level == MODULE_INITIALIZATION_LEVEL_SCENE) {
		// Runtime render-service switches and packaging switches all live under HMI Packager.
		GLOBAL_DEF_BASIC("hmi_packager/render_service_enabled", false);
		GLOBAL_DEF_BASIC(PropertyInfo(Variant::INT, "hmi_packager/render_service_idle_fps", PROPERTY_HINT_RANGE, "1,60,1"), 15);
		GLOBAL_DEF_BASIC(PropertyInfo(Variant::INT, "hmi_packager/mode", PROPERTY_HINT_ENUM, "Render Service,Engine AAR"), 0);
		GLOBAL_DEF_BASIC("hmi_packager/engine_dir", "");
	}
#ifdef TOOLS_ENABLED
	if (p_level == MODULE_INITIALIZATION_LEVEL_EDITOR) {
		EditorPlugins::add_by_type<HmiPackagerPlugin>();
	}
#endif
}

void uninitialize_hmi_packager_module(ModuleInitializationLevel p_level) {
}
