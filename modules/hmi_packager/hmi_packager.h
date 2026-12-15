#pragma once

#include "core/string/ustring.h"

enum class HmiPackageMode {
	RenderService,
	EngineAar,
	Normal,
};

struct HmiPackageOptions {
	String mode = "debug";
	String output_dir;
	HmiPackageMode package_mode = HmiPackageMode::RenderService;
};

class HmiPackager {
public:
	static int run(const HmiPackageOptions &p_options, String &r_log);
};
