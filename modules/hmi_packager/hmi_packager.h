#pragma once

#include "core/string/ustring.h"

struct HmiPackageOptions {
	String mode = "debug";
	bool build_client = true;
	bool build_aar = true;
	bool build_engine_aar = false;
	bool build_service = true;
	bool build_csharp_content = false;
};

class HmiPackager {
public:
	static int run(const HmiPackageOptions &p_options, String &r_log);
};
