/*
 * MAGA Native Region Patcher for HyperOS 4 / HyperOS 3 Interconnectivity (libmicontinuity.so)
 *
 * HyperOS 4 dynamic RTTI vtable discovery & libc++ SSO std::string spoofing technique
 * inspired by MIT-licensed KOWX712/interconnectivity-unlocker.
 *
 * Safety invariants:
 * - Patches ONLY GetBuildRegion() vtable slots (and optional ShadowHook inline reinforcement).
 * - DELIBERATELY NEVER hooks GetDeviceRegion() (patching RegionType enum causes
 *   NetWorker::UpdateDevice error_code -1 and ANRs).
 * - Uses runtime page size (sysconf(_SC_PAGESIZE)) for 4KB and 16KB page-size compatibility.
 */

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <pthread.h>
#include <sys/mman.h>
#include <unistd.h>

#include <stdint.h>
#include <stdio.h>
#include <string.h>

#define LOG_TAG "MAGA/InterconnectNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Little-endian 64-bit libc++ short-string layout (sizeof == 24, alignof == 8).
// Under AAPCS64, returning a 24-byte composite type uses indirect return register x8,
// matching C++ ABI return convention for non-trivial std::string by value.
struct alignas(8) LibCxxShortString {
    uint8_t data[24];
};
static_assert(sizeof(LibCxxShortString) == 24, "libc++ std::string must be 24 bytes on arm64");
static_assert(alignof(LibCxxShortString) == 8, "libc++ std::string must be 8-byte aligned");

LibCxxShortString makeShortString(const char* src) {
    LibCxxShortString out{};
    size_t len = src ? strlen(src) : 0;
    if (len > 22) {
        len = 22;
    }
    out.data[0] = static_cast<uint8_t>(len << 1);
    if (len > 0) {
        memcpy(out.data + 1, src, len);
    }
    out.data[1 + len] = '\0';
    return out;
}

// Lock-free double-buffered target region so runtime switches from "cn" <-> "global"
// are atomic and tear-free without needing locks in the hot hooked function.
constexpr int kMaxRegionBuffers = 4;
LibCxxShortString g_region_buffers[kMaxRegionBuffers] = {
    {{0x04, 'c', 'n', 0}},
    {{0x0C, 'g', 'l', 'o', 'b', 'a', 'l', 0}},
    {{0x04, 'c', 'n', 0}},
    {{0x04, 'c', 'n', 0}},
};
int g_active_region_idx = 0;
char g_current_region_label[24] = "cn";

extern "C" LibCxxShortString fakeBuildRegion(void* /*self*/) {
    int idx = __atomic_load_n(&g_active_region_idx, __ATOMIC_ACQUIRE);
    if (idx < 0 || idx >= kMaxRegionBuffers) {
        idx = 0;
    }
    return g_region_buffers[idx];
}

void updateTargetRegionString(const char* region) {
    const char* clean = (region && region[0] != '\0') ? region : "cn";
    if (strcmp(clean, "cn") == 0) {
        __atomic_store_n(&g_active_region_idx, 0, __ATOMIC_RELEASE);
        snprintf(g_current_region_label, sizeof(g_current_region_label), "cn");
        return;
    }
    if (strcmp(clean, "global") == 0) {
        __atomic_store_n(&g_active_region_idx, 1, __ATOMIC_RELEASE);
        snprintf(g_current_region_label, sizeof(g_current_region_label), "global");
        return;
    }
    int cur = __atomic_load_n(&g_active_region_idx, __ATOMIC_RELAXED);
    int next = (cur == 2) ? 3 : 2;
    g_region_buffers[next] = makeShortString(clean);
    __atomic_store_n(&g_active_region_idx, next, __ATOMIC_RELEASE);
    snprintf(g_current_region_label, sizeof(g_current_region_label), "%.22s", clean);
}

struct Segment {
    uintptr_t start;
    uintptr_t end;
    uint32_t flags;
};

constexpr size_t kMaxSegments = 32;
constexpr size_t kMaxVtables = 16;
constexpr size_t kMaxPatchedSlots = 32;
constexpr size_t kMaxAnchorHits = 8;
constexpr size_t kMaxDispatchSlots = 8;

struct ModuleLayout {
    bool found = false;
    uintptr_t loadBias = 0;
    char soname[256] = {0};

    Segment rxSegments[kMaxSegments]{};
    size_t rxCount = 0;

    Segment roSegments[kMaxSegments]{};
    size_t roCount = 0;

    Segment rwSegments[kMaxSegments]{};
    size_t rwCount = 0;

    bool hasRelro = false;
    uintptr_t relroStart = 0;
    uintptr_t relroEnd = 0;

    bool isInRx(uintptr_t addr) const {
        for (size_t i = 0; i < rxCount; ++i) {
            if (addr >= rxSegments[i].start && addr < rxSegments[i].end) {
                return true;
            }
        }
        return false;
    }

    bool isInReadable(uintptr_t addr, size_t size = 1) const {
        if (addr == 0 || addr + size < addr) return false;
        uintptr_t end = addr + size;
        for (size_t i = 0; i < roCount; ++i) {
            if (addr >= roSegments[i].start && end <= roSegments[i].end) return true;
        }
        for (size_t i = 0; i < rwCount; ++i) {
            if (addr >= rwSegments[i].start && end <= rwSegments[i].end) return true;
        }
        for (size_t i = 0; i < rxCount; ++i) {
            if (addr >= rxSegments[i].start && end <= rxSegments[i].end) return true;
        }
        return false;
    }

    bool isInRelro(uintptr_t addr) const {
        return hasRelro && addr >= relroStart && addr < relroEnd;
    }

    bool isWritableOutsideRelro(uintptr_t addr) const {
        if (isInRelro(addr)) return false;
        for (size_t i = 0; i < rwCount; ++i) {
            if (addr >= rwSegments[i].start && addr < rwSegments[i].end) {
                return true;
            }
        }
        return false;
    }
};

bool endsWithSoName(const char* path, const char* target) {
    if (!path || !target) return false;
    size_t pathLen = strlen(path);
    size_t targetLen = strlen(target);
    if (pathLen < targetLen) return false;
    if (strcmp(path + (pathLen - targetLen), target) != 0) return false;
    return (pathLen == targetLen) || (path[pathLen - targetLen - 1] == '/');
}

int phdrCallback(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    if (!info || !info->dlpi_name) return 0;
    if (!endsWithSoName(info->dlpi_name, "libmicontinuity.so")) {
        return 0;
    }

    auto* out = static_cast<ModuleLayout*>(data);
    out->found = true;
    out->loadBias = static_cast<uintptr_t>(info->dlpi_addr);
    snprintf(out->soname, sizeof(out->soname), "%s", info->dlpi_name);

    for (ElfW(Half) i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        uintptr_t segStart = static_cast<uintptr_t>(info->dlpi_addr + ph.p_vaddr);
        uintptr_t segEnd = segStart + static_cast<uintptr_t>(ph.p_memsz);
        if (segEnd <= segStart) continue;

        if (ph.p_type == PT_GNU_RELRO) {
            out->hasRelro = true;
            out->relroStart = segStart;
            out->relroEnd = segEnd;
        } else if (ph.p_type == PT_LOAD) {
            if ((ph.p_flags & PF_X) != 0 && out->rxCount < kMaxSegments) {
                out->rxSegments[out->rxCount++] = {segStart, segEnd, ph.p_flags};
            }
            if ((ph.p_flags & PF_R) != 0 && (ph.p_flags & PF_W) == 0 && out->roCount < kMaxSegments) {
                out->roSegments[out->roCount++] = {segStart, segEnd, ph.p_flags};
            }
            if ((ph.p_flags & PF_R) != 0 && (ph.p_flags & PF_W) != 0 && out->rwCount < kMaxSegments) {
                out->rwSegments[out->rwCount++] = {segStart, segEnd, ph.p_flags};
            }
        }
    }
    return 1;
}

bool findModuleLayout(ModuleLayout& out) {
    out = ModuleLayout{};
    dl_iterate_phdr(phdrCallback, &out);
    return out.found;
}

// Find an exact null-terminated C string inside segments (used for Itanium RTTI names).
uintptr_t findExactStringInSegments(const Segment* segs, size_t count, const char* needle) {
    if (!needle) return 0;
    size_t nlen = strlen(needle);
    if (nlen == 0) return 0;

    for (size_t i = 0; i < count; ++i) {
        const auto* base = reinterpret_cast<const uint8_t*>(segs[i].start);
        size_t len = static_cast<size_t>(segs[i].end - segs[i].start);
        if (len <= nlen) continue;

        const uint8_t* p = base;
        const uint8_t* limit = base + len - nlen;
        while (p < limit) {
            const void* match = memchr(p, static_cast<unsigned char>(needle[0]), static_cast<size_t>(limit - p));
            if (!match) break;
            const auto* candidate = static_cast<const uint8_t*>(match);
            if (memcmp(candidate, needle, nlen) == 0 && candidate[nlen] == '\0') {
                if (candidate == base || candidate[-1] == '\0') {
                    return reinterpret_cast<uintptr_t>(candidate);
                }
            }
            p = candidate + 1;
        }
    }
    return 0;
}

uintptr_t findExactString(const ModuleLayout& mod, const char* needle) {
    uintptr_t addr = findExactStringInSegments(mod.roSegments, mod.roCount, needle);
    if (addr != 0) return addr;
    addr = findExactStringInSegments(mod.rxSegments, mod.rxCount, needle);
    if (addr != 0) return addr;
    return findExactStringInSegments(mod.rwSegments, mod.rwCount, needle);
}

// Find enclosing C-string start addresses containing `needle` (handles e.g. optional "virtual "
// prefix on __PRETTY_FUNCTION__ anchors).
size_t findCStringsContainingInSegments(const Segment* segs, size_t segCount,
                                        const char* needle, uintptr_t* out, size_t maxOut,
                                        size_t curCount) {
    if (!needle) return curCount;
    size_t nlen = strlen(needle);
    if (nlen == 0) return curCount;

    for (size_t i = 0; i < segCount && curCount < maxOut; ++i) {
        const auto* base = reinterpret_cast<const uint8_t*>(segs[i].start);
        size_t len = static_cast<size_t>(segs[i].end - segs[i].start);
        if (len <= nlen) continue;

        const uint8_t* p = base;
        const uint8_t* limit = base + len - nlen;
        while (p < limit && curCount < maxOut) {
            const void* match = memchr(p, static_cast<unsigned char>(needle[0]), static_cast<size_t>(limit - p));
            if (!match) break;
            const auto* candidate = static_cast<const uint8_t*>(match);
            if (memcmp(candidate, needle, nlen) == 0) {
                // Walk backward up to 64 bytes to find the start of this C-string.
                const uint8_t* strStart = candidate;
                size_t back = 0;
                while (strStart > base && strStart[-1] != '\0' && back < 64) {
                    --strStart;
                    ++back;
                }
                uintptr_t startAddr = reinterpret_cast<uintptr_t>(strStart);
                bool dup = false;
                for (size_t k = 0; k < curCount; ++k) {
                    if (out[k] == startAddr) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    out[curCount++] = startAddr;
                }
                // Also record exact match address if different (e.g., tail-merged strings).
                uintptr_t matchAddr = reinterpret_cast<uintptr_t>(candidate);
                if (matchAddr != startAddr && curCount < maxOut) {
                    dup = false;
                    for (size_t k = 0; k < curCount; ++k) {
                        if (out[k] == matchAddr) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        out[curCount++] = matchAddr;
                    }
                }
            }
            p = candidate + 1;
        }
    }
    return curCount;
}

size_t findAnchorAddresses(const ModuleLayout& mod, const char* needle,
                           uintptr_t* out, size_t maxOut) {
    size_t count = 0;
    count = findCStringsContainingInSegments(mod.roSegments, mod.roCount, needle, out, maxOut, count);
    if (count == 0) {
        count = findCStringsContainingInSegments(mod.rxSegments, mod.rxCount, needle, out, maxOut, count);
    }
    if (count == 0) {
        count = findCStringsContainingInSegments(mod.rwSegments, mod.rwCount, needle, out, maxOut, count);
    }
    return count;
}

// Find all aligned occurrences of a pointer value within [start, end).
size_t findPointerInRange(uintptr_t start, uintptr_t end, uintptr_t target,
                          uintptr_t* outAddrs, size_t maxOut) {
    uintptr_t aligned = (start + 7u) & ~static_cast<uintptr_t>(7u);
    size_t found = 0;
    for (uintptr_t cur = aligned; cur + sizeof(uintptr_t) <= end; cur += sizeof(uintptr_t)) {
        if (*reinterpret_cast<const uintptr_t*>(cur) == target) {
            if (found < maxOut) {
                outAddrs[found++] = cur;
            }
        }
    }
    return found;
}

// Locate std::type_info (_ZTI...) object referencing the Itanium RTTI type name string.
uintptr_t findTypeInfo(const ModuleLayout& mod, uintptr_t typeNameAddr) {
    if (typeNameAddr == 0) return 0;
    uintptr_t hits[8]{};

    auto checkHits = [&](size_t count, uintptr_t rangeStart) -> uintptr_t {
        for (size_t i = 0; i < count; ++i) {
            uintptr_t nameFieldAddr = hits[i];
            if (nameFieldAddr < rangeStart + sizeof(uintptr_t)) continue;
            uintptr_t tiAddr = nameFieldAddr - sizeof(uintptr_t);
            uintptr_t tiVtable = *reinterpret_cast<const uintptr_t*>(tiAddr);
            if (tiVtable != 0 && (tiVtable & 0x7u) == 0) {
                return tiAddr;
            }
        }
        return 0;
    };

    if (mod.hasRelro) {
        size_t n = findPointerInRange(mod.relroStart, mod.relroEnd, typeNameAddr, hits, 8);
        uintptr_t ti = checkHits(n, mod.relroStart);
        if (ti != 0) return ti;
    }
    for (size_t i = 0; i < mod.rwCount; ++i) {
        size_t n = findPointerInRange(mod.rwSegments[i].start, mod.rwSegments[i].end, typeNameAddr, hits, 8);
        uintptr_t ti = checkHits(n, mod.rwSegments[i].start);
        if (ti != 0) return ti;
    }
    for (size_t i = 0; i < mod.roCount; ++i) {
        size_t n = findPointerInRange(mod.roSegments[i].start, mod.roSegments[i].end, typeNameAddr, hits, 8);
        uintptr_t ti = checkHits(n, mod.roSegments[i].start);
        if (ti != 0) return ti;
    }
    return 0;
}

struct VtableCandidate {
    uintptr_t slotsBase;  // Address of vtable slot 0 (right after type_info pointer)
    intptr_t offsetToTop;
    size_t slotCount;
};

size_t measureVtableSlots(const ModuleLayout& mod, uintptr_t slotsBase, uintptr_t rangeEnd) {
    constexpr size_t kMaxSlots = 96;
    size_t count = 0;
    for (size_t idx = 0; idx < kMaxSlots; ++idx) {
        uintptr_t entryAddr = slotsBase + idx * sizeof(uintptr_t);
        if (entryAddr + sizeof(uintptr_t) > rangeEnd) break;
        uintptr_t fnPtr = *reinterpret_cast<const uintptr_t*>(entryAddr);
        if (fnPtr == 0) break;
        if ((fnPtr & 0x3u) != 0) break;
        if (fnPtr < 0x10000u || static_cast<intptr_t>(fnPtr) < 0) break;
        if (!mod.isInRx(fnPtr)) {
            if (mod.isInRelro(fnPtr) || mod.isInReadable(fnPtr, 8)) break;
        }
        ++count;
    }
    return count;
}

size_t findVtablesForTypeInfo(const ModuleLayout& mod, uintptr_t typeInfoAddr,
                              VtableCandidate* out, size_t maxOut) {
    if (typeInfoAddr == 0) return 0;
    size_t total = 0;

    auto scanRange = [&](uintptr_t start, uintptr_t end) {
        uintptr_t hits[kMaxVtables]{};
        size_t n = findPointerInRange(start, end, typeInfoAddr, hits, kMaxVtables);
        for (size_t i = 0; i < n && total < maxOut; ++i) {
            uintptr_t tiFieldAddr = hits[i];
            if (tiFieldAddr < start + sizeof(uintptr_t)) continue;
            uintptr_t slotsBase = tiFieldAddr + sizeof(uintptr_t);
            if (slotsBase + sizeof(uintptr_t) > end) continue;
            intptr_t offsetToTop = *reinterpret_cast<const intptr_t*>(tiFieldAddr - sizeof(uintptr_t));
            if (offsetToTop > 0 || offsetToTop < -4096 || (offsetToTop & 7) != 0) continue;
            size_t slotCount = measureVtableSlots(mod, slotsBase, end);
            if (slotCount == 0) continue;
            bool dup = false;
            for (size_t k = 0; k < total; ++k) {
                if (out[k].slotsBase == slotsBase) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                out[total++] = {slotsBase, offsetToTop, slotCount};
            }
        }
    };

    if (mod.hasRelro) {
        scanRange(mod.relroStart, mod.relroEnd);
    }
    if (total == 0) {
        for (size_t i = 0; i < mod.rwCount; ++i) {
            scanRange(mod.rwSegments[i].start, mod.rwSegments[i].end);
        }
    }
    if (total == 0) {
        for (size_t i = 0; i < mod.roCount; ++i) {
            scanRange(mod.roSegments[i].start, mod.roSegments[i].end);
        }
    }

    // Prefer primary vtables (offsetToTop == 0) first.
    for (size_t i = 0; i < total; ++i) {
        for (size_t j = i + 1; j < total; ++j) {
            if (out[j].offsetToTop > out[i].offsetToTop) {
                VtableCandidate tmp = out[i];
                out[i] = out[j];
                out[j] = tmp;
            }
        }
    }
    return total;
}

#if defined(__aarch64__)

inline int64_t signExtend(uint64_t val, unsigned bits) {
    uint64_t shift = 64u - bits;
    return static_cast<int64_t>(val << shift) >> shift;
}

inline bool isAdrp(uint32_t insn, uint32_t& rd, int64_t& immPageDelta) {
    if ((insn & 0x9F000000u) != 0x90000000u) return false;
    rd = insn & 0x1Fu;
    uint64_t immlo = (insn >> 29) & 0x3u;
    uint64_t immhi = (insn >> 5) & 0x7FFFFu;
    immPageDelta = signExtend((immhi << 2) | immlo, 21) << 12;
    return true;
}

inline bool isAdr(uint32_t insn, uint32_t& rd, int64_t& immDelta) {
    if ((insn & 0x9F000000u) != 0x10000000u) return false;
    rd = insn & 0x1Fu;
    uint64_t immlo = (insn >> 29) & 0x3u;
    uint64_t immhi = (insn >> 5) & 0x7FFFFu;
    immDelta = signExtend((immhi << 2) | immlo, 21);
    return true;
}

inline bool isAddImm64(uint32_t insn, uint32_t& rd, uint32_t& rn, uint64_t& imm) {
    if ((insn & 0xFF800000u) != 0x91000000u) return false;
    rd = insn & 0x1Fu;
    rn = (insn >> 5) & 0x1Fu;
    uint64_t imm12 = (insn >> 10) & 0xFFFu;
    uint32_t sh = (insn >> 22) & 0x1u;
    imm = sh ? (imm12 << 12) : imm12;
    return true;
}

inline bool isLdrUOff64(uint32_t insn, uint32_t& rt, uint32_t& rn, uint64_t& byteOff) {
    if ((insn & 0xFFC00000u) != 0xF9400000u) return false;
    rt = insn & 0x1Fu;
    rn = (insn >> 5) & 0x1Fu;
    byteOff = static_cast<uint64_t>((insn >> 10) & 0xFFFu) * 8u;
    return true;
}

inline bool isBranchUncond(uint32_t insn, uintptr_t pc, uintptr_t& target) {
    if ((insn & 0xFC000000u) != 0x14000000u) return false;
    int64_t delta = signExtend(insn & 0x03FFFFFFu, 26) << 2;
    target = static_cast<uintptr_t>(static_cast<int64_t>(pc) + delta);
    return true;
}

inline bool isBl(uint32_t insn, uintptr_t pc, uintptr_t& target) {
    if ((insn & 0xFC000000u) != 0x94000000u) return false;
    int64_t delta = signExtend(insn & 0x03FFFFFFu, 26) << 2;
    target = static_cast<uintptr_t>(static_cast<int64_t>(pc) + delta);
    return true;
}

inline bool isBr(uint32_t insn, uint32_t& rn) {
    if ((insn & 0xFFFFFC1Fu) != 0xD61F0000u) return false;
    rn = (insn >> 5) & 0x1Fu;
    return true;
}

inline bool isBlr(uint32_t insn, uint32_t& rn) {
    if ((insn & 0xFFFFFC1Fu) != 0xD63F0000u) return false;
    rn = (insn >> 5) & 0x1Fu;
    return true;
}

inline bool isRet(uint32_t insn) {
    return (insn & 0xFFFFFC1Fu) == 0xD65F0000u;
}

bool containsAddr(const uintptr_t* addrs, size_t count, uintptr_t candidate) {
    for (size_t i = 0; i < count; ++i) {
        if (addrs[i] == candidate) return true;
    }
    return false;
}

// Check whether an AArch64 function body references any address in targetAddrs via ADRP+ADD, ADR, or ADRP+LDR.
bool functionReferencesAnyAddress(const ModuleLayout& mod, uintptr_t funcAddr,
                                  const uintptr_t* targetAddrs, size_t targetCount,
                                  int depth = 0) {
    if (targetCount == 0 || depth > 2 || !mod.isInRx(funcAddr)) return false;

    uint64_t adrpPage[32]{};
    bool adrpValid[32]{};
    constexpr size_t kMaxInsns = 512;

    for (size_t i = 0; i < kMaxInsns; ++i) {
        uintptr_t pc = funcAddr + i * 4u;
        if (!mod.isInRx(pc + 3u)) break;
        uint32_t insn = *reinterpret_cast<const uint32_t*>(pc);

        if (i == 0) {
            uintptr_t bTarget = 0;
            if (isBranchUncond(insn, pc, bTarget) && mod.isInRx(bTarget)) {
                return functionReferencesAnyAddress(mod, bTarget, targetAddrs, targetCount, depth + 1);
            }
        }

        uint32_t rd = 0, rn = 0;
        int64_t delta = 0;
        uint64_t imm = 0;

        if (isAdrp(insn, rd, delta)) {
            if (rd < 31) {
                adrpPage[rd] = static_cast<uint64_t>((pc & ~static_cast<uintptr_t>(0xFFFu)) + delta);
                adrpValid[rd] = true;
            }
            continue;
        }
        if (isAdr(insn, rd, delta)) {
            uintptr_t resolved = static_cast<uintptr_t>(static_cast<int64_t>(pc) + delta);
            if (containsAddr(targetAddrs, targetCount, resolved)) return true;
            if (rd < 31) adrpValid[rd] = false;
            continue;
        }
        if (isAddImm64(insn, rd, rn, imm)) {
            if (rn < 31 && adrpValid[rn]) {
                uintptr_t resolved = static_cast<uintptr_t>(adrpPage[rn] + imm);
                if (containsAddr(targetAddrs, targetCount, resolved)) return true;
            }
            if (rd < 31) adrpValid[rd] = false;
            continue;
        }
        if (isLdrUOff64(insn, rd, rn, imm)) {
            if (rn < 31 && adrpValid[rn]) {
                uintptr_t slotAddr = static_cast<uintptr_t>(adrpPage[rn] + imm);
                if (mod.isInReadable(slotAddr, sizeof(uintptr_t))) {
                    uintptr_t loaded = *reinterpret_cast<const uintptr_t*>(slotAddr);
                    if (containsAddr(targetAddrs, targetCount, loaded)) return true;
                }
            }
            if (rd < 31) adrpValid[rd] = false;
            continue;
        }

        if (isRet(insn) && i > 0) {
            break;
        }
    }
    return false;
}

bool instructionWritesReg8(uint32_t insn) {
    uint32_t rd = insn & 0x1Fu;
    if (rd != 8u) {
        bool isLdp = ((insn & 0x3A400000u) == 0x28400000u);
        if (isLdp && (((insn >> 10) & 0x1Fu) == 8u)) {
            return true;
        }
        return false;
    }
    // Stores read Rt (bits 4..0) rather than writing it.
    if ((insn & 0x3A400000u) == 0x28000000u) return false;
    if ((insn & 0x3B000000u) == 0x39000000u && ((insn & 0x00C00000u) == 0x00000000u)) return false;
    if ((insn & 0x3B200000u) == 0x38000000u && ((insn & 0x00C00000u) == 0x00000000u)) return false;
    if ((insn & 0x1C000000u) == 0x14000000u) return false;
    return true;
}

bool instructionReadsReg8(uint32_t insn) {
    // MOV Xd, X8  (ORR Xd, XZR, X8: bits 31..5 fixed = 0xAA0803E0, bits 4..0 = Rd)
    if ((insn & 0xFFFFFFE0u) == 0xAA0803E0u) return true;
    // ADD Xd, X8, #imm (64-bit)
    if ((insn & 0xFF8003E0u) == 0x91000100u) return true;
    // Store/Load with base Rn == 8 (integer & FP/SIMD pair, unsigned imm, unscaled, reg-offset)
    uint32_t rn = (insn >> 5) & 0x1Fu;
    if (rn == 8u) {
        if ((insn & 0x3A000000u) == 0x28000000u) return true;
        if ((insn & 0x3B000000u) == 0x39000000u) return true;
        if ((insn & 0x3B200000u) == 0x38000000u) return true;
        if ((insn & 0x3B200C00u) == 0x38200800u) return true;
    }
    // Logical / Add-Sub shifted register with Rm == 8
    if (((insn & 0x1F000000u) == 0x0A000000u || (insn & 0x1F200000u) == 0x0B000000u) &&
        (((insn >> 16) & 0x1Fu) == 8u)) {
        return true;
    }
    return false;
}

// Verify that candidate GetBuildRegion() uses AAPCS64 indirect return x8 (sret)
// or tail-calls into another function with x8 preserved (rejecting scalar enum getters).
bool verifyUsesSret(const ModuleLayout& mod, uintptr_t funcAddr, int depth = 0) {
    if (depth > 2 || !mod.isInRx(funcAddr)) return false;

    bool x8Clobbered = false;
    constexpr size_t kMaxInsns = 96;
    for (size_t i = 0; i < kMaxInsns; ++i) {
        uintptr_t pc = funcAddr + i * 4u;
        if (!mod.isInRx(pc + 3u)) break;
        uint32_t insn = *reinterpret_cast<const uint32_t*>(pc);

        if (!x8Clobbered && instructionReadsReg8(insn)) {
            return true;
        }

        uintptr_t bTarget = 0;
        if (isBranchUncond(insn, pc, bTarget)) {
            if (!x8Clobbered) {
                if (mod.isInRx(bTarget)) {
                    return verifyUsesSret(mod, bTarget, depth + 1);
                }
                return true;
            }
            break;
        }

        uint32_t brReg = 0;
        if (isBr(insn, brReg)) {
            return !x8Clobbered;
        }

        if (isRet(insn)) {
            return false;
        }

        if (instructionWritesReg8(insn)) {
            x8Clobbered = true;
        }
    }
    return false;
}

// Inspect DeviceModuleImpl::GetBuildRegion() for virtual dispatch `LDR Xr, [Xvt, #off]; BR/BLR Xr`
// (including Clang Machine Outliner `BL helper` wrappers such as `ldr x8,[x0]; ldr x9,[x8,#0x50]; ret`)
// to recover candidate vtable slot indices for DeviceInfoImpl / MiDeviceBase::GetBuildRegion().
size_t extractVtableDispatchSlots(const ModuleLayout& mod, uintptr_t funcAddr,
                                  int* outSlots, size_t maxSlots, int depth = 0) {
    if (depth > 1 || !mod.isInRx(funcAddr)) return 0;

    constexpr size_t kMaxInsns = 128;
    constexpr size_t kMaxHelperInsns = 16;
    uint32_t insns[kMaxInsns]{};
    size_t found = 0;

    auto addUniqueSlot = [&](int slot) {
        for (size_t k = 0; k < found; ++k) {
            if (outSlots[k] == slot) return;
        }
        if (found < maxSlots) {
            outSlots[found++] = slot;
        }
    };

    for (size_t count = 0; count < kMaxInsns; ++count) {
        uintptr_t pc = funcAddr + count * 4u;
        if (!mod.isInRx(pc + 3u)) break;
        uint32_t insn = *reinterpret_cast<const uint32_t*>(pc);
        insns[count] = insn;

        if (count == 0) {
            uintptr_t bTarget = 0;
            if (isBranchUncond(insn, pc, bTarget) && mod.isInRx(bTarget)) {
                return extractVtableDispatchSlots(mod, bTarget, outSlots, maxSlots, depth + 1);
            }
        }

        uint32_t targetReg = 0;
        if (isBr(insn, targetReg) || isBlr(insn, targetReg)) {
            size_t lookback = count < 6 ? count : 6;
            for (size_t back = 1; back <= lookback; ++back) {
                uint32_t prev = insns[count - back];
                uintptr_t prevPc = funcAddr + (count - back) * 4u;
                uint32_t rt = 0, rn = 0;
                uint64_t byteOff = 0;
                if (isLdrUOff64(prev, rt, rn, byteOff) && rt == targetReg) {
                    if ((byteOff & 7u) == 0 && byteOff < 96u * 8u) {
                        addUniqueSlot(static_cast<int>(byteOff / 8u));
                    }
                    break;
                }
                uintptr_t helperTarget = 0;
                if (isBl(prev, prevPc, helperTarget) && mod.isInRx(helperTarget)) {
                    bool matchedInHelper = false;
                    for (size_t h = 0; h < kMaxHelperInsns; ++h) {
                        uintptr_t hPc = helperTarget + h * 4u;
                        if (!mod.isInRx(hPc + 3u)) break;
                        uint32_t hInsn = *reinterpret_cast<const uint32_t*>(hPc);
                        uint32_t hRt = 0, hRn = 0;
                        uint64_t hOff = 0;
                        if (isLdrUOff64(hInsn, hRt, hRn, hOff) && hRt == targetReg) {
                            if ((hOff & 7u) == 0 && hOff < 96u * 8u) {
                                addUniqueSlot(static_cast<int>(hOff / 8u));
                                matchedInHelper = true;
                            }
                        }
                        if (isRet(hInsn)) break;
                    }
                    if (matchedInHelper) break;
                }
            }
        }
        if (isRet(insn) && count > 0) break;
    }
    return found;
}

bool isSafeForInlineHook(const ModuleLayout& mod, uintptr_t funcAddr) {
    if (!mod.isInRx(funcAddr) || !mod.isInRx(funcAddr + 15u)) return false;
    for (size_t i = 0; i < 4; ++i) {
        uintptr_t pc = funcAddr + i * 4u;
        uint32_t insn = *reinterpret_cast<const uint32_t*>(pc);
        uintptr_t dummyTarget = 0;
        uint32_t dummyReg = 0;
        if (isRet(insn)) return false;
        if (i == 0 && (isBranchUncond(insn, pc, dummyTarget) || isBr(insn, dummyReg))) {
            return false;
        }
    }
    return true;
}

#endif  // defined(__aarch64__)

// Patch a single vtable slot using mprotect(RW) + atomic store + restore.
bool patchVtableSlot(const ModuleLayout& mod, uintptr_t slotAddr, uintptr_t* outOrigFn) {
    if (slotAddr == 0 || (slotAddr & 7u) != 0) return false;

    auto* slotPtr = reinterpret_cast<uintptr_t*>(slotAddr);
    uintptr_t current = __atomic_load_n(slotPtr, __ATOMIC_ACQUIRE);
    uintptr_t fakeAddr = reinterpret_cast<uintptr_t>(&fakeBuildRegion);

    if (outOrigFn) {
        *outOrigFn = current;
    }
    if (current == fakeAddr) {
        return true;
    }

    long rawPageSize = sysconf(_SC_PAGESIZE);
    size_t pageSize = (rawPageSize > 0) ? static_cast<size_t>(rawPageSize) : 4096u;
    uintptr_t pageStart = slotAddr & ~(static_cast<uintptr_t>(pageSize) - 1u);
    bool keepWritable = mod.isWritableOutsideRelro(slotAddr);

    if (mprotect(reinterpret_cast<void*>(pageStart), pageSize, PROT_READ | PROT_WRITE) != 0) {
        LOGE("mprotect(RW) failed for slot=%p", reinterpret_cast<void*>(slotAddr));
        return false;
    }

    __atomic_store_n(slotPtr, fakeAddr, __ATOMIC_RELEASE);

    if (!keepWritable) {
        mprotect(reinterpret_cast<void*>(pageStart), pageSize, PROT_READ);
    }
    return true;
}

using ShadowHookFuncAddrFn = void* (*)(void* func_addr, void* new_addr, void** orig_addr);

pthread_mutex_t g_patch_mutex = PTHREAD_MUTEX_INITIALIZER;
uintptr_t g_patched_slots[kMaxPatchedSlots]{};
size_t g_patched_slot_count = 0;
uintptr_t g_inline_hooked_addrs[8]{};
size_t g_inline_hooked_count = 0;
int g_cached_dispatch_slots[kMaxDispatchSlots]{};
size_t g_cached_dispatch_count = 0;
char g_status_buf[192] = "unloaded";

bool isTrackedPatchedSlot(uintptr_t slotAddr) {
    for (size_t i = 0; i < g_patched_slot_count; ++i) {
        if (g_patched_slots[i] == slotAddr) return true;
    }
    return false;
}

void trackPatchedSlot(uintptr_t slotAddr) {
    if (isTrackedPatchedSlot(slotAddr)) return;
    if (g_patched_slot_count < kMaxPatchedSlots) {
        g_patched_slots[g_patched_slot_count++] = slotAddr;
    }
}

void recordCachedDispatchSlot(int slot) {
    if (slot < 0) return;
    for (size_t i = 0; i < g_cached_dispatch_count; ++i) {
        if (g_cached_dispatch_slots[i] == slot) return;
    }
    if (g_cached_dispatch_count < kMaxDispatchSlots) {
        g_cached_dispatch_slots[g_cached_dispatch_count++] = slot;
    }
}

bool isAlreadyInlineHooked(uintptr_t fnAddr) {
    for (size_t i = 0; i < g_inline_hooked_count; ++i) {
        if (g_inline_hooked_addrs[i] == fnAddr) return true;
    }
    return false;
}

void recordInlineHooked(uintptr_t fnAddr) {
    if (g_inline_hooked_count < 8 && !isAlreadyInlineHooked(fnAddr)) {
        g_inline_hooked_addrs[g_inline_hooked_count++] = fnAddr;
    }
}

bool tryShadowHookInline(ShadowHookFuncAddrFn shHook, uintptr_t fnAddr, const char* label) {
    if (!shHook || fnAddr == 0) return false;
    if (fnAddr == reinterpret_cast<uintptr_t>(&fakeBuildRegion)) return false;
    if (isAlreadyInlineHooked(fnAddr)) return true;

    void* origStub = nullptr;
    void* handle = shHook(reinterpret_cast<void*>(fnAddr),
                          reinterpret_cast<void*>(&fakeBuildRegion),
                          &origStub);
    if (handle != nullptr) {
        recordInlineHooked(fnAddr);
        LOGI("ShadowHook inline reinforced %s at %p", label, reinterpret_cast<void*>(fnAddr));
        return true;
    }
    LOGW("ShadowHook inline skipped/failed for %s at %p", label, reinterpret_cast<void*>(fnAddr));
    return false;
}

int findDirectBuildRegionSlotByAnchors(const ModuleLayout& mod, const VtableCandidate& vt,
                                       const uintptr_t* anchorAddrs, size_t anchorCount) {
#if defined(__aarch64__)
    if (anchorCount == 0) return -1;
    for (size_t i = 0; i < vt.slotCount; ++i) {
        uintptr_t fnAddr = *reinterpret_cast<const uintptr_t*>(vt.slotsBase + i * sizeof(uintptr_t));
        if (!mod.isInRx(fnAddr)) continue;
        if (functionReferencesAnyAddress(mod, fnAddr, anchorAddrs, anchorCount) &&
            verifyUsesSret(mod, fnAddr)) {
            return static_cast<int>(i);
        }
    }
#else
    (void)mod;
    (void)vt;
    (void)anchorAddrs;
    (void)anchorCount;
#endif
    return -1;
}

int findBuildRegionSlotByAnchors(const ModuleLayout& mod, const VtableCandidate& vt,
                                 const uintptr_t* anchorAddrs, size_t anchorCount) {
#if defined(__aarch64__)
    if (anchorCount == 0) return -1;
    for (size_t i = 0; i + 1 < vt.slotCount; ++i) {
        uintptr_t fnAddr = *reinterpret_cast<const uintptr_t*>(vt.slotsBase + i * sizeof(uintptr_t));
        if (!mod.isInRx(fnAddr)) continue;
        if (functionReferencesAnyAddress(mod, fnAddr, anchorAddrs, anchorCount)) {
            uintptr_t nextFnAddr = *reinterpret_cast<const uintptr_t*>(
                vt.slotsBase + (i + 1) * sizeof(uintptr_t));
            if (nextFnAddr == reinterpret_cast<uintptr_t>(&fakeBuildRegion) ||
                verifyUsesSret(mod, nextFnAddr)) {
                return static_cast<int>(i + 1);
            }
        }
    }
#else
    (void)mod;
    (void)vt;
    (void)anchorAddrs;
    (void)anchorCount;
#endif
    return -1;
}

int applyPatchLocked(const char* targetRegion) {
    updateTargetRegionString(targetRegion);

    ModuleLayout mod{};
    if (!findModuleLayout(mod)) {
        snprintf(g_status_buf, sizeof(g_status_buf),
                 "unloaded:target=%s", g_current_region_label);
        return 0;
    }

    auto shHook = reinterpret_cast<ShadowHookFuncAddrFn>(
        dlsym(RTLD_DEFAULT, "shadowhook_hook_func_addr"));

    int vtablePatched = 0;
    int inlinePatched = 0;
    int legacyPatched = 0;

#if defined(__aarch64__)
    constexpr const char* kRttiDeviceModuleImpl = "N4lyra8identity13device_module16DeviceModuleImplE";
    constexpr const char* kRttiDeviceInfoImpl   = "N4lyra8identity13device_module14DeviceInfoImplE";
    constexpr const char* kRttiMiDeviceBase     = "N4lyra8identity13device_module12MiDeviceBaseE";

    constexpr const char* kAnchorDevModGetRegion =
        "virtual RegionType lyra::identity::device_module::DeviceModuleImpl::GetDeviceRegion()";
    constexpr const char* kAnchorDevModGetRegionShort =
        "DeviceModuleImpl::GetDeviceRegion()";
    constexpr const char* kAnchorDevInfoGetBuildRegion =
        "DeviceInfoImpl::GetBuildRegion()";
    constexpr const char* kAnchorRoMiuiBuildRegion = "ro.miui.build.region";
    constexpr const char* kAnchorDevInfoGetGlobalRegion =
        "RegionType lyra::identity::device_module::DeviceInfoImpl::GetGlobalDeviceRegion()";
    constexpr const char* kAnchorRoMiuiRegion = "ro.miui.region";

    uintptr_t devModAnchors[kMaxAnchorHits]{};
    size_t devModAnchorCount = findAnchorAddresses(mod, kAnchorDevModGetRegion, devModAnchors, kMaxAnchorHits);
    if (devModAnchorCount == 0) {
        devModAnchorCount = findAnchorAddresses(mod, kAnchorDevModGetRegionShort, devModAnchors, kMaxAnchorHits);
    }

    uintptr_t devInfoBuildAnchors[kMaxAnchorHits]{};
    size_t devInfoBuildAnchorCount =
        findAnchorAddresses(mod, kAnchorDevInfoGetBuildRegion, devInfoBuildAnchors, kMaxAnchorHits);

    uintptr_t roMiuiBuildRegionAddr = findExactString(mod, kAnchorRoMiuiBuildRegion);
    uintptr_t roMiuiBuildRegionAnchors[1] = {roMiuiBuildRegionAddr};
    size_t roMiuiBuildRegionCount = (roMiuiBuildRegionAddr != 0) ? 1u : 0u;

    uintptr_t devInfoAnchors[kMaxAnchorHits]{};
    size_t devInfoAnchorCount = findAnchorAddresses(mod, kAnchorDevInfoGetGlobalRegion, devInfoAnchors, kMaxAnchorHits);

    uintptr_t roMiuiRegionAddr = findExactString(mod, kAnchorRoMiuiRegion);
    uintptr_t roMiuiRegionAnchors[1] = {roMiuiRegionAddr};
    size_t roMiuiRegionCount = (roMiuiRegionAddr != 0) ? 1u : 0u;

    uintptr_t devModBuildRegionOrigFn = 0;

    // 1. DeviceModuleImpl::GetBuildRegion() (slot + 1 after GetDeviceRegion(); NEVER patch GetDeviceRegion)
    {
        uintptr_t rttiName = findExactString(mod, kRttiDeviceModuleImpl);
        uintptr_t ti = findTypeInfo(mod, rttiName);
        VtableCandidate vts[kMaxVtables]{};
        size_t vtCount = findVtablesForTypeInfo(mod, ti, vts, kMaxVtables);
        for (size_t v = 0; v < vtCount; ++v) {
            int slot = findBuildRegionSlotByAnchors(mod, vts[v], devModAnchors, devModAnchorCount);
            if (slot < 0) continue;

            uintptr_t slotAddr = vts[v].slotsBase + static_cast<size_t>(slot) * sizeof(uintptr_t);
            uintptr_t origFn = 0;
            if (patchVtableSlot(mod, slotAddr, &origFn)) {
                trackPatchedSlot(slotAddr);
                ++vtablePatched;
                if (origFn != 0 && origFn != reinterpret_cast<uintptr_t>(&fakeBuildRegion)) {
                    devModBuildRegionOrigFn = origFn;
                    if (g_cached_dispatch_count == 0) {
                        g_cached_dispatch_count = extractVtableDispatchSlots(
                            mod, origFn, g_cached_dispatch_slots, kMaxDispatchSlots);
                    }
                    if (shHook && isSafeForInlineHook(mod, origFn)) {
                        if (tryShadowHookInline(shHook, origFn, "DeviceModuleImpl::GetBuildRegion")) {
                            ++inlinePatched;
                        }
                    }
                }
                LOGI("Patched DeviceModuleImpl::GetBuildRegion slot=%d addr=%p orig=%p dispatchSlots=%zu",
                     slot, reinterpret_cast<void*>(slotAddr),
                     reinterpret_cast<void*>(origFn), g_cached_dispatch_count);
            }
        }
    }

    // Helper for DeviceInfoImpl and MiDeviceBase vtable patching.
    auto patchDeviceInfoLike = [&](const char* rttiStr, const char* label) {
        uintptr_t rttiName = findExactString(mod, rttiStr);
        uintptr_t ti = findTypeInfo(mod, rttiName);
        VtableCandidate vts[kMaxVtables]{};
        size_t vtCount = findVtablesForTypeInfo(mod, ti, vts, kMaxVtables);
        for (size_t v = 0; v < vtCount; ++v) {
            int slot = -1;
            const char* strategy = "none";

            // Reuse previously patched slot on subsequent runtime region switches.
            for (size_t i = 0; i < vts[v].slotCount; ++i) {
                uintptr_t entryAddr = vts[v].slotsBase + i * sizeof(uintptr_t);
                uintptr_t fnPtr = *reinterpret_cast<const uintptr_t*>(entryAddr);
                if (fnPtr == reinterpret_cast<uintptr_t>(&fakeBuildRegion) &&
                    isTrackedPatchedSlot(entryAddr)) {
                    slot = static_cast<int>(i);
                    strategy = "cached";
                    break;
                }
            }

            // Strategy 1 (direct): slot itself references DeviceInfoImpl::GetBuildRegion() or ro.miui.build.region.
            if (slot < 0 && devInfoBuildAnchorCount > 0) {
                slot = findDirectBuildRegionSlotByAnchors(mod, vts[v], devInfoBuildAnchors, devInfoBuildAnchorCount);
                if (slot >= 0) {
                    strategy = "direct-pretty";
                    recordCachedDispatchSlot(slot);
                }
            }
            if (slot < 0 && roMiuiBuildRegionCount > 0) {
                slot = findDirectBuildRegionSlotByAnchors(mod, vts[v], roMiuiBuildRegionAnchors, roMiuiBuildRegionCount);
                if (slot >= 0) {
                    strategy = "direct-prop";
                    recordCachedDispatchSlot(slot);
                }
            }

            // Strategy 2 (dispatch): slot recovered from DeviceModuleImpl::GetBuildRegion() virtual dispatch (incl. outlined BL helper).
            if (slot < 0 && g_cached_dispatch_count > 0) {
                for (size_t k = 0; k < g_cached_dispatch_count; ++k) {
                    int cand = g_cached_dispatch_slots[k];
                    if (cand < 0 || static_cast<size_t>(cand) >= vts[v].slotCount) continue;
                    uintptr_t candFn = *reinterpret_cast<const uintptr_t*>(
                        vts[v].slotsBase + static_cast<size_t>(cand) * sizeof(uintptr_t));
                    if (candFn == reinterpret_cast<uintptr_t>(&fakeBuildRegion) ||
                        verifyUsesSret(mod, candFn)) {
                        slot = cand;
                        strategy = "dispatch";
                        break;
                    }
                }
            }

            // Strategy 3 (fallback): slot + 1 after GetGlobalDeviceRegion() or ro.miui.region.
            if (slot < 0 && devInfoAnchorCount > 0) {
                slot = findBuildRegionSlotByAnchors(mod, vts[v], devInfoAnchors, devInfoAnchorCount);
                if (slot >= 0) strategy = "fallback-global";
            }
            if (slot < 0 && roMiuiRegionCount > 0) {
                slot = findBuildRegionSlotByAnchors(mod, vts[v], roMiuiRegionAnchors, roMiuiRegionCount);
                if (slot >= 0) strategy = "fallback-ro";
            }

            if (slot < 0) continue;

            uintptr_t slotAddr = vts[v].slotsBase + static_cast<size_t>(slot) * sizeof(uintptr_t);
            uintptr_t origFn = 0;
            if (patchVtableSlot(mod, slotAddr, &origFn)) {
                trackPatchedSlot(slotAddr);
                ++vtablePatched;
                LOGI("Patched %s::GetBuildRegion slot=%d strategy=%s addr=%p orig=%p",
                     label, slot, strategy, reinterpret_cast<void*>(slotAddr),
                     reinterpret_cast<void*>(origFn));
            }
        }
    };

    // 2. DeviceInfoImpl::GetBuildRegion()
    patchDeviceInfoLike(kRttiDeviceInfoImpl, "DeviceInfoImpl");

    // 3. MiDeviceBase::GetBuildRegion()
    patchDeviceInfoLike(kRttiMiDeviceBase, "MiDeviceBase");

    // 4. HyperOS 3 legacy exported symbol fallback (when ShadowHook is available).
    if (shHook) {
        static const char* const kLegacySymbols[] = {
            "_ZN4lyra8identity13device_module16DeviceModuleImpl14GetBuildRegionEv",
            "_ZN4lyra8identity13device_module14DeviceInfoImpl14GetBuildRegionEv",
            "_ZN4lyra8identity13device_module12MiDeviceBase14GetBuildRegionEv",
        };
        for (const char* sym : kLegacySymbols) {
            void* symAddr = dlsym(RTLD_DEFAULT, sym);
            if (!symAddr) continue;
            auto fnAddr = reinterpret_cast<uintptr_t>(symAddr);
            if (fnAddr == devModBuildRegionOrigFn && isAlreadyInlineHooked(fnAddr)) {
                continue;
            }
            if (isSafeForInlineHook(mod, fnAddr) && tryShadowHookInline(shHook, fnAddr, sym)) {
                ++legacyPatched;
            }
        }
    }
#endif  // defined(__aarch64__)

    if (vtablePatched == 0 && g_patched_slot_count > 0) {
        vtablePatched = static_cast<int>(g_patched_slot_count);
    }
    if (inlinePatched == 0 && g_inline_hooked_count > 0) {
        inlinePatched = static_cast<int>(g_inline_hooked_count);
    }

    int total = vtablePatched + legacyPatched;
    if (total > 0) {
        snprintf(g_status_buf, sizeof(g_status_buf),
                 "patched:target=%s,vtable=%d,inline=%d,legacy=%d",
                 g_current_region_label, vtablePatched, inlinePatched, legacyPatched);
        return total;
    }

    snprintf(g_status_buf, sizeof(g_status_buf),
             "no_match:target=%s,sh=%d",
             g_current_region_label, shHook ? 1 : 0);
    return -1;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* /*vm*/, void* /*reserved*/) {
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_maga_hyperos_interconnect_NativeRegionBridge_nativeApplyRegionPatch(
    JNIEnv* env, jclass /*clazz*/, jstring targetRegion) {
    const char* utf = targetRegion ? env->GetStringUTFChars(targetRegion, nullptr) : nullptr;
    const char* region = (utf && utf[0] != '\0') ? utf : "cn";

    pthread_mutex_lock(&g_patch_mutex);
    int result = applyPatchLocked(region);
    pthread_mutex_unlock(&g_patch_mutex);

    if (utf) {
        env->ReleaseStringUTFChars(targetRegion, utf);
    }
    return static_cast<jint>(result);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_maga_hyperos_interconnect_NativeRegionBridge_nativeGetStatus(
    JNIEnv* env, jclass /*clazz*/) {
    pthread_mutex_lock(&g_patch_mutex);
    char copy[sizeof(g_status_buf)];
    snprintf(copy, sizeof(copy), "%s", g_status_buf);
    pthread_mutex_unlock(&g_patch_mutex);
    return env->NewStringUTF(copy);
}
