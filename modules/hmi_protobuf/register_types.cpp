/**************************************************************************/
/*  register_types.cpp                                                    */
/**************************************************************************/
/*                         This file is part of:                          */
/*                             GODOT ENGINE                               */
/*                        https://godotengine.org                         */
/**************************************************************************/

#include "register_types.h"

#include "hmi_protobuf.h"

#include "core/config/engine.h"
#include "core/object/class_db.h"

static HmiProtobuf *hmi_protobuf_singleton = nullptr;

void initialize_hmi_protobuf_module(ModuleInitializationLevel p_level) {
	if (p_level != MODULE_INITIALIZATION_LEVEL_SCENE) {
		return;
	}

	GDREGISTER_CLASS(HmiProtobuf);
	hmi_protobuf_singleton = memnew(HmiProtobuf);
	Engine::get_singleton()->add_singleton(Engine::Singleton("HmiProtobuf", hmi_protobuf_singleton));
}

void uninitialize_hmi_protobuf_module(ModuleInitializationLevel p_level) {
	if (p_level != MODULE_INITIALIZATION_LEVEL_SCENE) {
		return;
	}

	Engine::get_singleton()->remove_singleton("HmiProtobuf");
	if (hmi_protobuf_singleton) {
		memdelete(hmi_protobuf_singleton);
		hmi_protobuf_singleton = nullptr;
	}
}
