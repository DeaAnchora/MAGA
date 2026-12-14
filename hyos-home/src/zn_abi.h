#pragma once
#include <cstddef>

extern "C" {
struct ZygiskNextAPI {
    int (*pltHook)(void *base_addr, const char *symbol, void *hook_handler, void **original);
    int (*inlineHook)(void *target, void *addr, void **original);
    int (*inlineUnhook)(void *target);
    void* (*newSymbolResolver)(const char *path, void *base_addr);
    void (*freeSymbolResolver)(void *resolver);
    void* (*getBaseAddress)(void *resolver);
    void* (*symbolLookup)(void *resolver, const char *name, bool prefix, size_t *size);
    void (*forEachSymbols)(void *resolver, bool (*cb)(const char*, void*, size_t, void*), void *data);
    int (*connectCompanion)(int handle);
};
struct ZygiskNextModule {
    int target_api_version;
    void (*onModuleLoaded)(void*, const ZygiskNextAPI*);
};
}

static_assert(sizeof(ZygiskNextAPI) == 9 * sizeof(void*) &&
              offsetof(ZygiskNextAPI, pltHook) == 0 &&
              offsetof(ZygiskNextAPI, newSymbolResolver) == 3 * sizeof(void*) &&
              offsetof(ZygiskNextAPI, freeSymbolResolver) == 4 * sizeof(void*) &&
              offsetof(ZygiskNextAPI, getBaseAddress) == 5 * sizeof(void*) &&
              offsetof(ZygiskNextAPI, connectCompanion) == 8 * sizeof(void*));
static_assert(offsetof(ZygiskNextModule, onModuleLoaded) == sizeof(void*));
