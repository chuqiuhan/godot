#include "hmi_packager.h"

#include "core/config/project_settings.h"
#include "core/io/dir_access.h"
#include "core/io/file_access.h"
#include "core/os/os.h"
#include "core/os/time.h"

namespace {

bool is_windows() {
	return OS::get_singleton()->get_name() == "Windows";
}

String path_join(const String &a, const String &b) {
	return a.path_join(b);
}

void append_log(String &r_log, const String &p_text) {
	r_log += p_text;
	if (!r_log.ends_with("\n")) {
		r_log += "\n";
	}
}

bool run_process(const String &p_program, const List<String> &p_args, const String &p_cwd, String &r_log, const String &p_label, int *r_exit = nullptr) {
	const String old_cwd = OS::get_singleton()->get_cwd();
	if (!p_cwd.is_empty() && OS::get_singleton()->set_cwd(p_cwd) != OK) {
		append_log(r_log, vformat("[ERROR] cannot change directory: %s", p_cwd));
		return false;
	}
	String output;
	int exit_code = -1;
	Error err = OS::get_singleton()->execute(p_program, p_args, &output, &exit_code, true);
	OS::get_singleton()->set_cwd(old_cwd);
	if (!output.is_empty()) {
		append_log(r_log, output);
	}
	if (r_exit) {
		*r_exit = exit_code;
	}
	if (err != OK || exit_code != 0) {
		append_log(r_log, vformat("[ERROR] %s failed (error=%d exit=%d)", p_label, (int)err, exit_code));
		return false;
	}
	return true;
}

List<String> make_args(const std::initializer_list<String> &p_args) {
	List<String> list;
	for (const String &arg : p_args) {
		list.push_back(arg);
	}
	return list;
}

bool run_gradle(const String &p_wrapper, const List<String> &p_args, const String &p_cwd, String &r_log, const String &p_label) {
	if (!FileAccess::exists(p_wrapper)) {
		append_log(r_log, vformat("[ERROR] Gradle wrapper not found: %s", p_wrapper));
		return false;
	}
	List<String> args;
	if (is_windows()) {
		args.push_back("/c");
		args.push_back(p_wrapper);
		for (const String &arg : p_args) {
			args.push_back(arg);
		}
		return run_process("cmd.exe", args, p_cwd, r_log, p_label);
	}
	args.push_back(p_wrapper);
	for (const String &arg : p_args) {
		args.push_back(arg);
	}
	return run_process("/bin/sh", args, p_cwd, r_log, p_label);
}

bool copy_dir_recursive(const String &p_from, const String &p_to, String &r_log) {
	Ref<DirAccess> src = DirAccess::open(p_from);
	if (src.is_null()) {
		append_log(r_log, vformat("[ERROR] cannot open directory: %s", p_from));
		return false;
	}
	if (DirAccess::make_dir_recursive_absolute(p_to) != OK) {
		append_log(r_log, vformat("[ERROR] cannot create directory: %s", p_to));
		return false;
	}
	for (const String &dir_name : src->get_directories()) {
		if (!copy_dir_recursive(p_from.path_join(dir_name), p_to.path_join(dir_name), r_log)) {
			return false;
		}
	}
	for (const String &file_name : src->get_files()) {
		if (DirAccess::copy_absolute(p_from.path_join(file_name), p_to.path_join(file_name)) != OK) {
			append_log(r_log, vformat("[ERROR] cannot copy file: %s", file_name));
			return false;
		}
	}
	return true;
}

bool copy_source_files_recursive(const String &p_from, const String &p_to, String &r_log) {
	Ref<DirAccess> src = DirAccess::open(p_from);
	if (src.is_null()) {
		append_log(r_log, vformat("[ERROR] cannot open directory: %s", p_from));
		return false;
	}
	if (DirAccess::make_dir_recursive_absolute(p_to) != OK) {
		append_log(r_log, vformat("[ERROR] cannot create directory: %s", p_to));
		return false;
	}
	for (const String &dir_name : src->get_directories()) {
		if (!copy_source_files_recursive(p_from.path_join(dir_name), p_to.path_join(dir_name), r_log)) {
			return false;
		}
	}
	for (const String &file_name : src->get_files()) {
		const String ext = file_name.get_extension().to_lower();
		if (ext != "kt" && ext != "java") {
			continue;
		}
		if (DirAccess::copy_absolute(p_from.path_join(file_name), p_to.path_join(file_name)) != OK) {
			append_log(r_log, vformat("[ERROR] cannot copy source file: %s", p_from.path_join(file_name)));
			return false;
		}
	}
	return true;
}

bool copy_file_checked(const String &p_from, const String &p_to, String &r_log) {
	if (!FileAccess::exists(p_from)) {
		append_log(r_log, vformat("[ERROR] source file not found: %s", p_from));
		return false;
	}
	DirAccess::make_dir_recursive_absolute(p_to.get_base_dir());
	if (DirAccess::copy_absolute(p_from, p_to) != OK) {
		append_log(r_log, vformat("[ERROR] cannot copy %s -> %s", p_from, p_to));
		return false;
	}
	return true;
}

String first_csproj(const String &p_dir) {
	Ref<DirAccess> dir = DirAccess::open(p_dir);
	if (dir.is_null()) {
		return String();
	}
	for (const String &file : dir->get_files()) {
		if (file.ends_with(".csproj")) {
			return p_dir.path_join(file);
		}
	}
	return String();
}

bool scan_protos(const String &p_dir, const String &p_relative, Vector<String> &r_files) {
	Ref<DirAccess> dir = DirAccess::open(p_dir);
	if (dir.is_null()) {
		return false;
	}
	for (const String &sub : dir->get_directories()) {
		scan_protos(p_dir.path_join(sub), p_relative.is_empty() ? sub : p_relative.path_join(sub), r_files);
	}
	for (const String &file : dir->get_files()) {
		if (file.ends_with(".proto")) {
			r_files.push_back(p_relative.is_empty() ? file : p_relative.path_join(file));
		}
	}
	return true;
}

String make_stamp() {
	Dictionary dt = Time::get_singleton()->get_datetime_dict_from_system();
	return vformat("%04d_%02d_%02d_%02d_%02d_%02d",
			(int)dt["year"], (int)dt["month"], (int)dt["day"], (int)dt["hour"], (int)dt["minute"], (int)dt["second"]);
}

} // namespace

int HmiPackager::run(const HmiPackageOptions &p_options, String &r_log) {
	const String project_dir = ProjectSettings::get_singleton()->globalize_path("res://").simplify_path();
	const String editor_exe = OS::get_singleton()->get_executable_path();
	auto has_engine_gradle = [](const String &p_dir) {
		return FileAccess::exists(path_join(p_dir, "platform/android/java/gradlew")) ||
				FileAccess::exists(path_join(p_dir, "platform/android/java/gradlew.bat"));
	};
	String engine_dir = OS::get_singleton()->get_environment("GODOT_ENGINE_DIR").strip_edges();
	if (engine_dir.is_empty()) {
		// Editor is usually <engine>/bin/godot.*; derive the engine root from it.
		String from_editor = editor_exe.get_base_dir().get_base_dir().simplify_path();
		if (has_engine_gradle(from_editor)) {
			engine_dir = from_editor;
		}
	}
	if (engine_dir.is_empty()) {
		String sibling = path_join(project_dir.get_base_dir(), "godot-4.8");
		if (has_engine_gradle(sibling)) {
			engine_dir = sibling;
		}
	}
	if (engine_dir.is_empty()) {
		append_log(r_log, "[ERROR] cannot locate engine source; set GODOT_ENGINE_DIR");
		return 1;
	}
	engine_dir = engine_dir.simplify_path();
	const String mode = p_options.mode == "release" ? "release" : "debug";
	const bool render_service_mode = p_options.package_mode == HmiPackageMode::RenderService;
	const bool engine_aar_mode = p_options.package_mode == HmiPackageMode::EngineAar;
	const bool normal_mode = p_options.package_mode == HmiPackageMode::Normal;
	const bool build_engine_aar = engine_aar_mode;
	const bool build_service = render_service_mode;
	const bool build_csharp_content = engine_aar_mode;
	const bool build_normal = normal_mode;
	const String export_flag = mode == "release" ? "--export-release" : "--export-debug";
	const String android_dir = path_join(project_dir, "client/android");
	const String engine_java_dir = path_join(engine_dir, "platform/android/java");
	const String client_wrapper = path_join(android_dir, is_windows() ? "gradlew.bat" : "gradlew");
	const bool has_client_wrapper = FileAccess::exists(client_wrapper);
	const bool has_client_sdk = DirAccess::dir_exists_absolute(path_join(android_dir, "hmi-client-sdk"));
	const bool has_client_app = DirAccess::dir_exists_absolute(path_join(android_dir, "app"));
	const bool has_client_projects = has_client_wrapper && has_client_sdk && has_client_app;
	const bool build_client_sdk_option = GLOBAL_GET("hmi_packager/build_client_sdk");
	const bool build_client_option = GLOBAL_GET("hmi_packager/build_client");
	const bool build_aar = render_service_mode && build_client_sdk_option && has_client_projects;
	const bool build_client = render_service_mode && build_client_option && has_client_wrapper && has_client_app;
	const String engine_wrapper = path_join(engine_java_dir, is_windows() ? "gradlew.bat" : "gradlew");
	const String engine_gradle_args_prefix = "--no-daemon --console=plain";

	String proto_dir = path_join(project_dir, "proto");
	String java_out = path_join(project_dir, "client/android/hmi-client-sdk/src/main/java");
	String protoc = is_windows() ? path_join(project_dir, "addons/protobuf_gen/protoc.exe") : path_join(project_dir, "addons/protobuf_gen/protoc");
	const String csproj = first_csproj(project_dir);
	const bool has_csharp = !csproj.is_empty();
	const String stamp = make_stamp();
	const String output_root = p_options.output_dir.is_empty() ? path_join(project_dir, "outputs") : p_options.output_dir;
	const String bundle = path_join(path_join(output_root, mode), stamp);
	const String service_dir = path_join(bundle, "service");
	const String client_dir = path_join(bundle, "client");
	const String aar_dir = path_join(bundle, "aar");
	const String engine_aar_dir = path_join(bundle, "engine");
	const String normal_dir = path_join(bundle, "normal");

	append_log(r_log, "[HMI] package start");
	append_log(r_log, vformat("[HMI] project=%s", project_dir));
	append_log(r_log, vformat("[HMI] engine=%s", engine_dir));
	append_log(r_log, vformat("[HMI] mode=%s bundle=%s", mode, bundle));
	append_log(r_log, vformat("[HMI] client=%s sdk_aar=%s engine_aar=%s service=%s normal=%s csharp=%s",
			build_client ? "yes" : "no", build_aar ? "yes" : "no",
			build_engine_aar ? "yes" : "no", build_service ? "yes" : "no",
			build_normal ? "yes" : "no", build_csharp_content ? "yes" : "no"));

	if (!FileAccess::exists(editor_exe)) {
		append_log(r_log, vformat("[ERROR] editor executable not found: %s", editor_exe));
		return 1;
	}
	DirAccess::make_dir_recursive_absolute(engine_aar_dir);
	DirAccess::make_dir_recursive_absolute(service_dir);
	DirAccess::make_dir_recursive_absolute(normal_dir);

	// Optional client/SDK: each build can be disabled independently.
	if (render_service_mode) {
		if (!build_client_sdk_option) {
			append_log(r_log, "[HMI] client SDK AAR disabled by hmi_packager/build_client_sdk");
		} else if (!has_client_wrapper) {
			append_log(r_log, "[HMI] client/android Gradle wrapper not found; skipping client SDK AAR");
		} else if (!has_client_sdk) {
			append_log(r_log, "[HMI] client/android/hmi-client-sdk not found; skipping client SDK AAR");
		} else if (!has_client_app) {
			append_log(r_log, "[HMI] client/android/app not found; skipping client SDK AAR");
		}
		if (!build_client_option) {
			append_log(r_log, "[HMI] client A/B APKs disabled by hmi_packager/build_client");
		} else if (!has_client_wrapper) {
			append_log(r_log, "[HMI] client/android Gradle wrapper not found; skipping client A/B APKs");
		} else if (!has_client_app) {
			append_log(r_log, "[HMI] client/android/app not found; skipping client A/B APKs");
		}
	}

	// 1. Protobuf generation (optional if protoc is unavailable).
	if (!proto_dir.is_empty() && DirAccess::dir_exists_absolute(proto_dir)) {
		Vector<String> protos;
		scan_protos(proto_dir, "", protos);
		if (!protos.is_empty() && FileAccess::exists(protoc)) {
			const bool generate_java = build_aar && DirAccess::dir_exists_absolute(java_out);
			List<String> args = make_args({ "--proto_path=" + proto_dir, "--csharp_out=" + proto_dir });
			if (generate_java) {
				args.push_back("--java_out=" + java_out);
			} else if (build_aar) {
				append_log(r_log, "[HMI] client/android/hmi-client-sdk Java output not found; skipping Java protobuf generation");
			}
			for (const String &proto : protos) {
				args.push_back(proto);
			}
			if (!run_process(protoc, args, project_dir, r_log, "protoc")) {
				return 1;
			}
			append_log(r_log, vformat("[HMI] generated %d proto file(s)", protos.size()));
		} else if (!protos.is_empty()) {
			append_log(r_log, vformat("[HMI] protoc not found (%s); skipping protobuf generation", protoc));
		}
	}

	// 2. C# compile check.
	if (has_csharp) {
		List<String> args = make_args({ "build", csproj, "-c", "Debug" });
		if (!run_process("dotnet", args, project_dir, r_log, "dotnet build")) {
			return 1;
		}
	}

	// 3. Client SDK AAR.
	if (build_aar) {
		List<String> args = make_args({ "syncClientAar", "--no-daemon", "--console=plain" });
		if (!run_gradle(client_wrapper, args, android_dir, r_log, "client SDK AAR")) {
			return 1;
		}
		String aar = path_join(android_dir, "app/libs/hmi-client-sdk-release.aar");
		if (!copy_file_checked(aar, path_join(aar_dir, "hmi-client-sdk-release.aar"), r_log)) {
			return 1;
		}
	}

	// 3b. Client A/B APKs.
	if (build_client) {
		List<String> args;
		args.push_back(mode == "release" ? ":app:assembleARelease" : ":app:assembleADebug");
		args.push_back(mode == "release" ? ":app:assembleBRelease" : ":app:assembleBDebug");
		args.push_back("--no-daemon");
		args.push_back("--console=plain");
		if (!run_gradle(client_wrapper, args, android_dir, r_log, "client APKs")) {
			return 1;
		}
		String suffix = mode == "release" ? "release" : "debug";
		String root = path_join(android_dir, "app/build/outputs/apk");
		copy_file_checked(path_join(root, "a").path_join(suffix).path_join("app-a-" + suffix + ".apk"),
				path_join(client_dir, "app-a-" + suffix + ".apk"), r_log);
		copy_file_checked(path_join(root, "b").path_join(suffix).path_join("app-b-" + suffix + ".apk"),
				path_join(client_dir, "app-b-" + suffix + ".apk"), r_log);
	}

	// 3c. Engine AARs.
	if (build_engine_aar) {
		List<String> args = make_args({ ":lib:assembleEngineAar", "--no-daemon", "--console=plain" });
		if (!run_gradle(engine_wrapper, args, engine_java_dir, r_log, "engine AAR")) {
			return 1;
		}
		String variants[2] = { "debug", "release" };
		for (const String &variant : variants) {
			String src = path_join(engine_java_dir, "lib/build/outputs/engine-aar/godot-lib.template_" + variant + ".aar");
			if (!copy_file_checked(src, path_join(engine_aar_dir, "godot-lib.template_" + variant + ".aar"), r_log)) {
				return 1;
			}
		}
	}

	// 3d. C# content AAR.
	if (build_csharp_content && has_csharp) {
		String temp_apk = path_join(engine_aar_dir, "_csharp_export.apk");
		List<String> export_args = make_args({ "--headless", "--path", project_dir, export_flag, "Android", temp_apk });
		if (!run_process(editor_exe, export_args, project_dir, r_log, "C# Android export")) {
			return 1;
		}
		String assets_dir = path_join(project_dir, "android/build/dataLib/src/main/assets");
		String libs_dir = path_join(project_dir, "android/build/libs").path_join(mode).path_join("arm64-v8a");
		String output_dir = engine_aar_dir;
		String archive_name = "hmi-godot-content-" + mode + ".aar";
		List<String> args = make_args({
				":lib:assembleCSharpContentAar",
				"--no-daemon",
				"--console=plain",
				"-PgodotContentAssetsDir=" + assets_dir,
				"-PgodotContentLibsDir=" + libs_dir,
				"-PgodotContentOutputDir=" + output_dir,
				"-PgodotContentArchiveName=" + archive_name,
		});
		if (!run_gradle(engine_wrapper, args, engine_java_dir, r_log, "C# content AAR")) {
			return 1;
		}
		String produced = path_join(engine_aar_dir, archive_name);
		if (!FileAccess::exists(produced)) {
			append_log(r_log, vformat("[ERROR] C# content AAR not produced: %s", produced));
			return 1;
		}
		if (FileAccess::exists(temp_apk)) {
			DirAccess::remove_absolute(temp_apk);
		}
	}

	// 4. Service APK.
	if (build_service) {
		const int binder_queue_limit = GLOBAL_GET("hmi_packager/binder_queue_limit");
		if (binder_queue_limit < 1 || binder_queue_limit > 100000) {
			append_log(r_log, vformat("[ERROR] hmi_packager/binder_queue_limit must be in [1, 100000], got %d", binder_queue_limit));
			return 1;
		}
		// Pass the configured queue limit to the engine service as an app integer
		// resource, so GodotService can configure HmiBinderBridge before any client
		// message reaches the service.
		const String binder_config_dir = path_join(project_dir, "android/build/src/main/res/values");
		const String binder_config_path = path_join(binder_config_dir, "hmi_packager_config.xml");
		if (DirAccess::make_dir_recursive_absolute(binder_config_dir) != OK) {
			append_log(r_log, vformat("[ERROR] cannot create binder config directory: %s", binder_config_dir));
			return 1;
		}
		{
			Ref<FileAccess> binder_config = FileAccess::open(binder_config_path, FileAccess::WRITE);
			if (binder_config.is_null()) {
				append_log(r_log, vformat("[ERROR] cannot write binder config: %s", binder_config_path));
				return 1;
			}
			binder_config->store_string(vformat(
					"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
					"<resources>\n"
					"\t<integer name=\"hmi_binder_queue_limit\">%d</integer>\n"
					"</resources>\n",
					binder_queue_limit));
		}
		append_log(r_log, vformat("[HMI] binder queue limit=%d", binder_queue_limit));

		// Render-service only: inject the project's GodotServiceExtension implementation
		// (one .kt/.java file or a directory of Kotlin/Java sources) into the generated
		// Android app source set. The destination is rebuilt on every service package.
		const String extension_source_setting = GLOBAL_GET("hmi_packager/android_service_extension");
		if (extension_source_setting.is_empty()) {
			append_log(r_log, "[ERROR] hmi_packager/android_service_extension is empty; set it to the Kotlin/Java source file or directory");
			return 1;
		}
		const String extension_source = ProjectSettings::get_singleton()->globalize_path(extension_source_setting).simplify_path();
		const String extension_target_dir = path_join(project_dir, "android/build/src/main/java/com/godot/hmi/extensions");
		const String extension_source_norm = extension_source.replace("\\", "/");
		const String extension_target_norm = extension_target_dir.replace("\\", "/");
		if (extension_source_norm == extension_target_norm ||
				extension_source_norm.begins_with(extension_target_norm + "/") ||
				extension_target_norm.begins_with(extension_source_norm + "/")) {
			append_log(r_log, vformat("[ERROR] service extension source and generated target overlap: %s", extension_source));
			return 1;
		}
		const bool extension_source_is_dir = DirAccess::dir_exists_absolute(extension_source);
		String extension_target = extension_target_dir;
		if (extension_source_is_dir) {
			const bool has_kt = FileAccess::exists(path_join(extension_source, "AndroidServiceExtensions.kt"));
			const bool has_java = FileAccess::exists(path_join(extension_source, "AndroidServiceExtensions.java"));
			if (has_kt == has_java) {
				append_log(r_log, vformat("[ERROR] service extension directory must contain exactly one AndroidServiceExtensions.kt or .java at its root: %s", extension_source));
				return 1;
			}
		} else {
			const String extension_ext = extension_source.get_extension().to_lower();
			if (extension_ext != "kt" && extension_ext != "java") {
				append_log(r_log, vformat("[ERROR] service extension must be a .kt/.java file or a directory: %s", extension_source));
				return 1;
			}
			if (!FileAccess::exists(extension_source)) {
				append_log(r_log, vformat("[ERROR] service extension source not found: %s", extension_source));
				return 1;
			}
			extension_target = path_join(extension_target_dir, "AndroidServiceExtensions." + extension_ext);
		}
		if (DirAccess::dir_exists_absolute(extension_target_dir)) {
			Ref<DirAccess> target_dir = DirAccess::open(extension_target_dir);
			if (target_dir.is_null() || target_dir->erase_contents_recursive() != OK) {
				append_log(r_log, vformat("[ERROR] cannot clear generated service extension directory: %s", extension_target_dir));
				return 1;
			}
		}
		if (extension_source_is_dir) {
			if (!copy_source_files_recursive(extension_source, extension_target_dir, r_log)) {
				return 1;
			}
		} else if (!copy_file_checked(extension_source, extension_target, r_log)) {
			return 1;
		}
		append_log(r_log, vformat("[HMI] service extension: %s -> %s", extension_source, extension_target));

		String apk = path_join(service_dir, "HmiGodotTemplate-" + mode + ".apk");
		List<String> args = make_args({ "--headless", "--path", project_dir, export_flag, "Android", apk });
		if (!run_process(editor_exe, args, project_dir, r_log, "Service Android export")) {
			return 1;
		}
		if (!FileAccess::exists(apk)) {
			append_log(r_log, vformat("[ERROR] Service APK not produced: %s", apk));
			return 1;
		}
		String native_lib = path_join(engine_java_dir, "lib/libs").path_join(mode).path_join("arm64-v8a/libgodot_android.so");
		if (FileAccess::exists(native_lib)) {
			copy_file_checked(native_lib, path_join(service_dir, "libgodot_android.so"), r_log);
		}
	}

	// 4b. Normal standalone APK (no render service, no engine AAR).
	if (build_normal) {
		String apk = path_join(normal_dir, "HmiGodotTemplate-normal.apk");
		List<String> args = make_args({ "--headless", "--path", project_dir, export_flag, "Android", apk });
		if (!run_process(editor_exe, args, project_dir, r_log, "Normal Android export")) {
			return 1;
		}
		if (!FileAccess::exists(apk)) {
			append_log(r_log, vformat("[ERROR] Normal APK not produced: %s", apk));
			return 1;
		}
	}

	// 5. Bundle manifest.
	String manifest = "{\n";
	manifest += vformat("  \"project\": \"%s\",\n", project_dir.replace("\\", "\\\\").replace("\"", "\\\""));
	manifest += vformat("  \"build_mode\": \"%s\",\n", mode);
	manifest += vformat("  \"package_mode\": \"%s\",\n", engine_aar_mode ? "engine_aar" : (normal_mode ? "normal" : "render_service"));
	manifest += vformat("  \"client_built\": %s,\n", build_client ? "true" : "false");
	manifest += vformat("  \"aar_built\": %s,\n", build_aar ? "true" : "false");
	manifest += vformat("  \"engine_aar_built\": %s,\n", build_engine_aar ? "true" : "false");
	manifest += vformat("  \"service_built\": %s,\n", build_service ? "true" : "false");
	manifest += vformat("  \"normal_built\": %s,\n", build_normal ? "true" : "false");
	manifest += vformat("  \"csharp_content_built\": %s,\n", (build_csharp_content && has_csharp) ? "true" : "false");
	manifest += vformat("  \"timestamp\": \"%s\",\n", stamp);
	manifest += vformat("  \"engine_aar_debug\": \"%s\",\n", path_join(engine_aar_dir, "godot-lib.template_debug.aar").replace("\\", "\\\\").replace("\"", "\\\""));
	manifest += vformat("  \"engine_aar_release\": \"%s\",\n", path_join(engine_aar_dir, "godot-lib.template_release.aar").replace("\\", "\\\\").replace("\"", "\\\""));
	manifest += vformat("  \"csharp_content_aar\": \"%s\",\n", path_join(engine_aar_dir, "hmi-godot-content-" + mode + ".aar").replace("\\", "\\\\").replace("\"", "\\\""));
	manifest += vformat("  \"normal_apk\": \"%s\"\n", path_join(normal_dir, "HmiGodotTemplate-normal.apk").replace("\\", "\\\\").replace("\"", "\\\""));
	manifest += "}\n";
	Ref<FileAccess> f = FileAccess::open(path_join(bundle, "build-info.json"), FileAccess::WRITE);
	if (f.is_valid()) {
		f->store_string(manifest);
	}
	append_log(r_log, "[HMI] package finished: " + bundle);
	return 0;
}
