/**************************************************************************/
/*  hmi_protobuf.cpp                                                      */
/**************************************************************************/
/*                         This file is part of:                          */
/*                             GODOT ENGINE                               */
/*                        https://godotengine.org                         */
/**************************************************************************/

#include "hmi_protobuf.h"

#include "core/config/engine.h"
#include "core/object/class_db.h"

#include <cstring>

namespace {

class ProtoReader {
	const uint8_t *data = nullptr;
	int size = 0;
	int pos = 0;

public:
	ProtoReader(const uint8_t *p_data, int p_size) :
			data(p_data), size(p_size) {}

	bool ok() const { return pos <= size; }
	int remaining() const { return size - pos; }

	bool read_varint(uint64_t &r_value) {
		r_value = 0;
		int shift = 0;
		for (int i = 0; i < 10 && pos < size; i++) {
			const uint8_t b = data[pos++];
			r_value |= (uint64_t)(b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return true;
			}
			shift += 7;
		}
		return false;
	}

	bool read_tag(uint32_t &r_tag) {
		uint64_t v = 0;
		if (!read_varint(v)) {
			return false;
		}
		r_tag = (uint32_t)v;
		return true;
	}

	bool read_bytes(const uint8_t *&r_data, int &r_length) {
		uint64_t length = 0;
		if (!read_varint(length)) {
			return false;
		}
		if (length > (uint64_t)(size - pos)) {
			return false;
		}
		r_data = data + pos;
		r_length = (int)length;
		pos += r_length;
		return true;
	}

	bool read_float(float &r_value) {
		if (size - pos < 4) {
			return false;
		}
		uint32_t bits = (uint32_t)data[pos] | ((uint32_t)data[pos + 1] << 8) | ((uint32_t)data[pos + 2] << 16) | ((uint32_t)data[pos + 3] << 24);
		pos += 4;
		memcpy(&r_value, &bits, sizeof(float));
		return true;
	}

	bool skip(uint32_t p_wire) {
		switch (p_wire) {
			case 0: {
				uint64_t v = 0;
				return read_varint(v);
			}
			case 1: {
				if (size - pos < 8) {
					return false;
				}
				pos += 8;
				return true;
			}
			case 2: {
				const uint8_t *ignored = nullptr;
				int length = 0;
				return read_bytes(ignored, length);
			}
			case 5: {
				if (size - pos < 4) {
					return false;
				}
				pos += 4;
				return true;
			}
			default:
				return false;
		}
	}
};

struct CanSignalValue {
	int32_t id = 0;
	int32_t int_value = 0;
	float value = 0.0f;
};

static bool decode_can_value(const uint8_t *p_data, int p_size, CanSignalValue &r_value) {
	ProtoReader reader(p_data, p_size);
	while (reader.remaining() > 0) {
		uint32_t tag = 0;
		if (!reader.read_tag(tag)) {
			return false;
		}
		const uint32_t field = tag >> 3;
		const uint32_t wire = tag & 7;
		if (field == 1 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				return false;
			}
			r_value.id = (int32_t)v;
		} else if (field == 2 && wire == 5) {
			if (!reader.read_float(r_value.value)) {
				return false;
			}
		} else if (field == 3 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				return false;
			}
			r_value.int_value = (int32_t)v;
		} else if (!reader.skip(wire)) {
			return false;
		}
	}
	return true;
}

struct AdasObject {
	int32_t id = 0;
	int32_t type = 0;
	float x = 0.0f;
	float y = 0.0f;
	float vx = 0.0f;
	float vy = 0.0f;
};

static bool decode_adas_object(const uint8_t *p_data, int p_size, AdasObject &r_value) {
	ProtoReader reader(p_data, p_size);
	while (reader.remaining() > 0) {
		uint32_t tag = 0;
		if (!reader.read_tag(tag)) {
			return false;
		}
		const uint32_t field = tag >> 3;
		const uint32_t wire = tag & 7;
		if (field == 1 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				return false;
			}
			r_value.id = (int32_t)v;
		} else if (field == 2 && wire == 5) {
			if (!reader.read_float(r_value.x)) {
				return false;
			}
		} else if (field == 3 && wire == 5) {
			if (!reader.read_float(r_value.y)) {
				return false;
			}
		} else if (field == 4 && wire == 5) {
			if (!reader.read_float(r_value.vx)) {
				return false;
			}
		} else if (field == 5 && wire == 5) {
			if (!reader.read_float(r_value.vy)) {
				return false;
			}
		} else if (field == 6 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				return false;
			}
			r_value.type = (int32_t)v;
		} else if (!reader.skip(wire)) {
			return false;
		}
	}
	return true;
}

} // namespace

HmiProtobuf *HmiProtobuf::singleton = nullptr;

HmiProtobuf *HmiProtobuf::get_singleton() {
	return singleton;
}

void HmiProtobuf::_bind_methods() {
	ClassDB::bind_method(D_METHOD("decode_can_frame", "data"), &HmiProtobuf::decode_can_frame);
	ClassDB::bind_method(D_METHOD("decode_adas_frame", "data"), &HmiProtobuf::decode_adas_frame);
	ClassDB::bind_method(D_METHOD("decode_can_signal", "data"), &HmiProtobuf::decode_can_signal);
}

Dictionary HmiProtobuf::decode_can_frame(const PackedByteArray &p_data) const {
	PackedInt32Array ids;
	PackedFloat32Array values;
	PackedInt32Array int_values;
	uint64_t timestamp_us = 0;

	const uint8_t *data = p_data.size() > 0 ? p_data.ptr() : nullptr;
	ProtoReader reader(data, p_data.size());
	while (reader.remaining() > 0) {
		uint32_t tag = 0;
		if (!reader.read_tag(tag)) {
			break;
		}
		const uint32_t field = tag >> 3;
		const uint32_t wire = tag & 7;
		if (field == 1 && wire == 0) {
			if (!reader.read_varint(timestamp_us)) {
				break;
			}
		} else if (field == 2 && wire == 2) {
			const uint8_t *sub = nullptr;
			int sub_size = 0;
			if (!reader.read_bytes(sub, sub_size)) {
				break;
			}
			CanSignalValue value;
			if (!decode_can_value(sub, sub_size, value)) {
				break;
			}
			ids.push_back(value.id);
			values.push_back(value.value);
			int_values.push_back(value.int_value);
		} else if (!reader.skip(wire)) {
			break;
		}
	}

	Dictionary result;
	result["timestamp_us"] = (int64_t)timestamp_us;
	result["ids"] = ids;
	result["values"] = values;
	result["int_values"] = int_values;
	return result;
}

Dictionary HmiProtobuf::decode_adas_frame(const PackedByteArray &p_data) const {
	PackedInt32Array ids;
	PackedInt32Array types;
	PackedFloat32Array xs;
	PackedFloat32Array ys;
	PackedFloat32Array vxs;
	PackedFloat32Array vys;
	uint64_t timestamp_us = 0;

	const uint8_t *data = p_data.size() > 0 ? p_data.ptr() : nullptr;
	ProtoReader reader(data, p_data.size());
	while (reader.remaining() > 0) {
		uint32_t tag = 0;
		if (!reader.read_tag(tag)) {
			break;
		}
		const uint32_t field = tag >> 3;
		const uint32_t wire = tag & 7;
		if (field == 1 && wire == 0) {
			if (!reader.read_varint(timestamp_us)) {
				break;
			}
		} else if (field == 2 && wire == 2) {
			const uint8_t *sub = nullptr;
			int sub_size = 0;
			if (!reader.read_bytes(sub, sub_size)) {
				break;
			}
			AdasObject object;
			if (!decode_adas_object(sub, sub_size, object)) {
				break;
			}
			ids.push_back(object.id);
			types.push_back(object.type);
			xs.push_back(object.x);
			ys.push_back(object.y);
			vxs.push_back(object.vx);
			vys.push_back(object.vy);
		} else if (!reader.skip(wire)) {
			break;
		}
	}

	Dictionary result;
	result["timestamp_us"] = (int64_t)timestamp_us;
	result["ids"] = ids;
	result["types"] = types;
	result["x"] = xs;
	result["y"] = ys;
	result["vx"] = vxs;
	result["vy"] = vys;
	return result;
}

Dictionary HmiProtobuf::decode_can_signal(const PackedByteArray &p_data) const {
	Dictionary result;
	const uint8_t *data = p_data.size() > 0 ? p_data.ptr() : nullptr;
	ProtoReader reader(data, p_data.size());
	while (reader.remaining() > 0) {
		uint32_t tag = 0;
		if (!reader.read_tag(tag)) {
			break;
		}
		const uint32_t field = tag >> 3;
		const uint32_t wire = tag & 7;
		if (field == 1 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				break;
			}
			result["ID"] = (int32_t)v;
		} else if (field == 2 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				break;
			}
			result["ValueType"] = (int32_t)v;
		} else if (field == 3 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				break;
			}
			result["BoolValue"] = v != 0;
		} else if (field == 4 && wire == 5) {
			float f = 0.0f;
			if (!reader.read_float(f)) {
				break;
			}
			result["FloatValue"] = f;
		} else if (field == 5 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				break;
			}
			result["IntValue"] = (int32_t)v;
		} else if (field == 6 && wire == 0) {
			uint64_t v = 0;
			if (!reader.read_varint(v)) {
				break;
			}
			result["LongValue"] = (int64_t)v;
		} else if (field == 7 && wire == 2) {
			const uint8_t *sub = nullptr;
			int sub_size = 0;
			if (!reader.read_bytes(sub, sub_size)) {
				break;
			}
			result["StringValue"] = String::utf8((const char *)sub, sub_size);
		} else if (!reader.skip(wire)) {
			break;
		}
	}
	return result;
}

HmiProtobuf::HmiProtobuf() {
	singleton = this;
}
