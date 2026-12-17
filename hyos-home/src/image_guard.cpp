#include "image_guard.h"
#include "wms_client.h"
#include <elf.h>
#include <cstdio>
#include <cstring>
#include <string_view>
#include <vector>

namespace {
struct Mapping { uintptr_t start,end,offset,inode; unsigned major,minor; bool rx; };
constexpr unsigned text=0x910000, size=0x156c480;
struct Function { unsigned va,length; uint64_t hash; };
constexpr Function functions[]={
#include "fingerprints.inc"
};
}

uintptr_t find_image() {
    FILE* f=fopen("/proc/self/maps","re");
    if (!f) return 0;
    std::vector<Mapping> maps;
    char line[4096];
    while (fgets(line,sizeof(line),f)) {
        Mapping m{}; char perm[5]; int idx=0;
        if (sscanf(line,"%lx-%lx %4s %lx %x:%x %lu %n",&m.start,&m.end,perm,&m.offset,&m.major,&m.minor,&m.inode,&idx)!=7 || !m.inode) continue;
        m.rx=!strcmp(perm,"r-xp");
        if (!m.rx && strcmp(perm,"r--p")) continue;
        std::string_view path(line+idx,strcspn(line+idx,"\r\n"));
        if (!path.ends_with("/libapp.so") && !path.ends_with(".apk")) continue;
        if (!m.rx && m.offset!=(path.ends_with(".apk")?0x1890000ul:0ul)) continue;
        maps.push_back(m);
    }
    fclose(f);
    for (auto h:maps) {
        if (h.rx || h.end<=h.start || h.end-h.start<4096) continue;
        auto e=reinterpret_cast<const Elf64_Ehdr*>(h.start);
        if (memcmp(e->e_ident,ELFMAG,4) || e->e_ident[EI_CLASS]!=ELFCLASS64 || e->e_ident[EI_DATA]!=ELFDATA2LSB ||
            e->e_machine!=EM_AARCH64 || e->e_type!=ET_DYN || e->e_phoff!=64 || e->e_phentsize!=56 || e->e_phnum!=7) continue;
        auto ph=reinterpret_cast<const Elf64_Phdr*>(h.start+e->e_phoff);
        if (ph[1].p_type!=PT_LOAD || ph[1].p_vaddr || ph[1].p_offset || ph[1].p_flags!=PF_R) continue;
        for (unsigned i=0;i<e->e_phnum;i++) {
            auto p=ph[i];
            if (p.p_type!=PT_LOAD || p.p_flags!=(PF_R|PF_X) || p.p_vaddr!=text || p.p_filesz!=size || p.p_memsz!=size || p.p_offset!=text) continue;
            // CoW can leave adjacent RX VMAs after patching. Check every byte range.
            uintptr_t first,last,fileFirst,fileEnd;
            if (__builtin_add_overflow(h.start,p.p_vaddr,&first) ||
                __builtin_add_overflow(first,p.p_filesz,&last) ||
                __builtin_add_overflow(h.offset,p.p_offset,&fileFirst) ||
                __builtin_add_overflow(fileFirst,p.p_filesz,&fileEnd)) continue;
            auto cursor=first;
            for (const auto& x:maps) {
                if (x.end<=cursor) continue;
                uintptr_t at;
                if (x.start>cursor || !x.rx || x.inode!=h.inode || x.major!=h.major || x.minor!=h.minor ||
                    __builtin_add_overflow(x.offset,cursor-x.start,&at) || at!=fileFirst+(cursor-first)) break;
                if (x.end>=last) return h.start;
                cursor=x.end;
            }
        }
    }
    return 0;
}

bool verify_image(uintptr_t bias) {
    constexpr uint8_t id[]={0x4f,0x1b,0xda,0xed,0xd0,0x2a,0xb1,0x1a,0xfb,0x2d,0xd5,0xed,0x3b,0x6d,0x51,0x39};
    if (!bias || memcmp(reinterpret_cast<void*>(bias+472),id,sizeof id)) return false;
    for (auto fn:functions) {
        if (fn.va<text || fn.va+fn.length>text+size) return false;
        auto bytes=reinterpret_cast<const uint8_t*>(bias+fn.va);
        uint64_t hash=0xcbf29ce484222325ULL;
        for (unsigned j=0;j<fn.length;j++) hash=(hash^bytes[j])*1099511628211ULL;
        if (hash!=fn.hash) { LOG("function mismatch VA=%x",fn.va); return false; }
    }
    return true;
}
