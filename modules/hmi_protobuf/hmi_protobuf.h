/**************************************************************************/
/*  hmi_protobuf.h                                                        */
/**************************************************************************/
/*                         This file is part of:                          */
/*                             GODOT ENGINE                               */
/*                        https://godotengine.org                         */
/**************************************************************************/

#pragma once

#include "core/object/object.h"
#include "core/variant/dictionary.h"
#include "core/variant/variant.h"

/**
 * Native C++ protobuf decoder for the batched HMI messages.
 *
 * GDScript should call these methods instead of decoding frame payloads field-by-field
 * in GDScript; results are flat Packed*Array values (no per-signal Dictionary allocations).
 *
 * Schema (proto/AllMessage.proto):
 *   CanSignalValue { uint32 id=1; float value=2; int32 int_value=3; }
 *   CanSignalFrame { uint64 timestamp_us=1; repeated CanSignalValue signals=2; }
 *   AdasObject { uint32 id=1; float x=2; float y=3; float vx=4; float vy=5; uint32 type=6; }
 *   AdasFrame { uint64 timestamp_us=1; repeated AdasObject objects=2; }
 */
class HmiProtobuf : public Object {
	GDCLASS(HmiProtobuf, Object);

	static HmiProtobuf *singleton;

protected:
	static void _bind_methods();

public:
	static HmiProtobuf *get_singleton();

	Dictionary decode_can_frame(const PackedByteArray &p_data) const;
	Dictionary decode_adas_frame(const PackedByteArray &p_data) const;
	Dictionary decode_can_signal(const PackedByteArray &p_data) const;

	HmiProtobuf();
};
