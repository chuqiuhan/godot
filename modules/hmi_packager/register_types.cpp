#include "register_types.h"

#include "hmi_packager_plugin.h"

#ifdef TOOLS_ENABLED
#include "editor/plugins/editor_plugin.h"
#endif

void initialize_hmi_packager_module(ModuleInitializationLevel p_level) {

#ifdef TOOLS_ENABLED
	if (p_level == MODULE_INITIALIZATION_LEVEL_EDITOR) {
		EditorPlugins::add_by_type<HmiPackagerPlugin>();
	}
#endif
}

void uninitialize_hmi_packager_module(ModuleInitializationLevel p_level) {
}
