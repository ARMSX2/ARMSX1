// Opens the Vulkan library the engine draws with and fills vk_dispatch.h's pointers from it.
#include "vk_dispatch.h"
#include <android/log.h>
#include <dlfcn.h>
#include <mutex>
#include <stdexcept>
#include <string>
#ifdef PSXLAB_HAVE_ADRENOTOOLS
#include <adrenotools/driver.h>
#include <adrenotools/priv.h>
#endif

#define PSXVK_DEFINE(name) PFN_##name name = nullptr;
PSXVK_FUNCTIONS(PSXVK_DEFINE)
#undef PSXVK_DEFINE

namespace {
struct Choice {
    std::string directory, library, redirect, hooks;
    bool operator==(const Choice& o) const { return directory == o.directory && library == o.library && redirect == o.redirect && hooks == o.hooks; }
    bool custom() const { return !directory.empty() && !library.empty(); }
};
std::mutex lock;
Choice wanted, opened;
void* handle = nullptr;
int users = 0;
std::string status = "System Vulkan driver";

bool fill(void* library, std::string* missing) {
#define PSXVK_FILL(name) name = reinterpret_cast<PFN_##name>(dlsym(library, #name)); if (!name && missing->empty()) *missing = #name;
    PSXVK_FUNCTIONS(PSXVK_FILL)
#undef PSXVK_FILL
    return missing->empty();
}

/** adrenotools joins a folder and a name with no separator of its own. */
std::string folder(const std::string& path) { return path.empty() || path.back() == '/' ? path : path + "/"; }

void* openCustom(const Choice& c, std::string* why) {
#ifdef PSXLAB_HAVE_ADRENOTOOLS
    // The system's Vulkan loader, opened in a linker namespace where the GPU driver it loads is
    // the pack's library instead of the vendor's.
    void* library = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM | ADRENOTOOLS_DRIVER_FILE_REDIRECT,
        nullptr, c.hooks.c_str(), folder(c.directory).c_str(), c.library.c_str(), folder(c.redirect).c_str(), nullptr);
    if (!library) *why = "the driver loader could not open it";
    return library;
#else
    (void)c;
    *why = "this build has no driver loader";
    return nullptr;
#endif
}
}

void psxvk_set_driver(const char* directory, const char* library, const char* redirect, const char* hooks) {
    std::lock_guard<std::mutex> guard(lock);
    wanted = Choice{directory ? directory : "", library ? library : "", redirect ? redirect : "", hooks ? hooks : ""};
}

void psxvk_acquire() {
    std::lock_guard<std::mutex> guard(lock);
    // Pointers are shared by everything drawing, so the library only changes while nothing is.
    if (handle && (users > 0 || wanted == opened)) { users++; return; }
    if (handle) { dlclose(handle); handle = nullptr; }
    std::string why, missing;
    if (wanted.custom()) {
        void* library = openCustom(wanted, &why);
        if (library && fill(library, &missing)) {
            handle = library; opened = wanted; status = "Custom Vulkan driver: " + wanted.library;
        } else {
            if (library) { why = "it has no " + missing; dlclose(library); }
            status = "System Vulkan driver (" + wanted.library + " not used: " + why + ")";
        }
        __android_log_print(handle ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, "PSX-Vulkan", "%s", status.c_str());
    }
    if (!handle) {
        void* library = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        missing.clear();
        if (!library || !fill(library, &missing)) {
            if (library) dlclose(library);
            throw std::runtime_error(library ? "System Vulkan has no " + missing : std::string("Vulkan is not available on this device"));
        }
        handle = library;
        // A chosen driver that failed stays the one "opened", so it is not retried on every start.
        opened = wanted;
        if (!wanted.custom()) status = "System Vulkan driver";
    }
    users++;
}

void psxvk_release() {
    std::lock_guard<std::mutex> guard(lock);
    if (users > 0) users--;
}

const char* psxvk_status() {
    static thread_local std::string copy;
    std::lock_guard<std::mutex> guard(lock);
    copy = status;
    return copy.c_str();
}
