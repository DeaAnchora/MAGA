#include "zn_abi.h"
#include "wms_client.h"
#include <cstring>
#include <link.h>
#include <sys/system_properties.h>
#include <sys/types.h>
#include <unistd.h>

namespace {
constexpr char spawner_path[] = "/system_ext/bin/hyos_spawner";
using SetContext = int (*)(uid_t, bool, const char*, const char*);
SetContext orig_setcontext;
ZygiskNextAPI saved_api{};

bool is_tablet() {
    char traits[PROP_VALUE_MAX]{};
    __system_property_get("ro.build.characteristics", traits);
    for (const char* token = traits; ; ) {
        const char* comma = std::strchr(token, ',');
        auto len = comma ? static_cast<size_t>(comma - token) : std::strlen(token);
        if (len == 6 && std::memcmp(token, "tablet", len) == 0) return true;
        if (!comma) return false;
        token = comma + 1;
    }
}

int hook_setcontext(uid_t uid, bool is_system_server, const char* seinfo, const char* pkgname) {
    int rc = orig_setcontext(uid, is_system_server, seinfo, pkgname);
    if (rc == 0 && !is_system_server && uid >= 10000 && pkgname &&
        std::strcmp(pkgname, "com.miui.home") == 0 && is_tablet()) {
        LOG("home specialized uid=%u pid=%d", static_cast<unsigned>(uid), getpid());
        start_client();
    }
    return rc;
}

int find_spawner(dl_phdr_info* info, size_t, void* data) {
    const char* name = info->dlpi_name;
    const char* slash = name ? std::strrchr(name, '/') : nullptr;
    if (info->dlpi_addr && (!name || !*name ||
        std::strcmp(slash ? slash + 1 : name, "hyos_spawner") == 0)) {
        *static_cast<void**>(data) = reinterpret_cast<void*>(info->dlpi_addr);
        return 1;
    }
    return 0;
}

void load(void*, const ZygiskNextAPI* api) {
    if (api) saved_api=*api;
    void* base = nullptr;
    if (api && api->newSymbolResolver && api->getBaseAddress && api->freeSymbolResolver) {
        if (void* r = api->newSymbolResolver(spawner_path, nullptr)) {
            base = api->getBaseAddress(r);
            api->freeSymbolResolver(r);
        }
    }
    if (!base) dl_iterate_phdr(find_spawner, &base);
    int rc = base && api && api->pltHook
        ? api->pltHook(base, "selinux_android_setcontext", reinterpret_cast<void*>(hook_setcontext),
                       reinterpret_cast<void**>(&orig_setcontext))
        : -1;
    LOG("api3 loaded base=%p pltHook=%d", base, rc);
}
}

int hook_engine_plt(void* base, void* handler, void** original) {
    return saved_api.pltHook ? saved_api.pltHook(base,"madvise",handler,original) : -1;
}

extern "C" {
__attribute__((visibility("default"), used)) ZygiskNextModule zn_module{3, load};
}
