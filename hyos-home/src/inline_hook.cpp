#include "inline_hook.h"
#include "image_guard.h"
#include "wms_client.h"
#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <unistd.h>
#include <sys/mman.h>
#include <vector>
#include <link.h>

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

namespace {
// Single installer, immutable after release publication. Only the first word
// of each site is replaced. No allocation or logging from the replacement.
uintptr_t protected_pages[128];
size_t granule;
std::atomic<unsigned> published{};
static_assert(std::atomic<unsigned>::is_always_lock_free);
using Advice=int(*)(void*,size_t,int);
std::atomic<Advice> original{::madvise};
static_assert(std::atomic<Advice>::is_always_lock_free);
int hook_madvise(void* addr,size_t len,int advice) {
    const auto call=original.load(std::memory_order_acquire);
    const unsigned n=published.load(std::memory_order_acquire);
    if (!n || !len || (advice!=MADV_DONTNEED && advice!=MADV_REMOVE))
        return call(addr,len,advice);
    uintptr_t cursor=reinterpret_cast<uintptr_t>(addr);
    const auto mask=granule-1;
    if ((cursor&mask) || len>UINTPTR_MAX-mask-cursor) return call(addr,len,advice);
    const auto end=(cursor+len+mask)&~mask;
    bool split=false;
    for (unsigned i=0;i<n;++i) {
        const auto p=protected_pages[i];
        if (p>=end) break;
        if (p<cursor) continue;
        if (!split && advice==MADV_DONTNEED)
            state.madvise_guarded.fetch_add(1,std::memory_order_relaxed);
        split=true;
        if (cursor<p && call(reinterpret_cast<void*>(cursor),p-cursor,advice)) return -1;
        cursor=p+granule;
    }
    if (!split) return call(addr,len,advice);
    return cursor==end ? 0 : call(reinterpret_cast<void*>(cursor),end-cursor,advice);
}
int find_engine(dl_phdr_info* info,size_t,void* out) {
    if (!info->dlpi_name) return 0;
    const char* slash=strrchr(info->dlpi_name,'/');
    if (strcmp(slash?slash+1:info->dlpi_name,"libhyper_os_flutter.so")) return 0;
    *static_cast<void**>(out)=reinterpret_cast<void*>(info->dlpi_addr);
    return 1;
}

uint32_t branch(uintptr_t from,uintptr_t to) {
    auto delta=static_cast<intptr_t>(to-from);
    if ((delta&3) || delta<-(1<<27) || delta>=(1<<27)) return 0;
    return 0x14000000u | ((delta>>2)&0x03ffffff);
}
void flush(uintptr_t p,size_t size) {
    __builtin___clear_cache(reinterpret_cast<char*>(p),reinterpret_cast<char*>(p+size));
}
struct Patch { uint32_t *target, original, jump; };
std::vector<Patch> installed;

void release(void* ptr,size_t bytes) {
    if (munmap(ptr,bytes)) LOG("pool munmap failed pool=%p err=%d",ptr,errno);
}

uintptr_t allocate_pool(uintptr_t bias,std::span<const Site> sites,size_t page,size_t bytes) {
    constexpr uintptr_t reach=0x7c00000;
    uintptr_t min_va=UINTPTR_MAX,max_va=0;
    for (const auto& s:sites) {
        min_va=std::min(min_va,uintptr_t(s.va));
        max_va=std::max(max_va,uintptr_t(s.va)+12);
    }
    const uintptr_t first=bias+min_va,last=bias+max_va,mask=page-1;
    const uintptr_t lo=(std::max(page,last>reach ? last-reach : page)+mask)&~mask;
    const uintptr_t hi=(first+reach)&~mask;
    std::vector<uintptr_t> candidates;
    int err=ENOMEM;
    auto gap=[&](uintptr_t start,uintptr_t end) {
        start=(std::max(start,lo)+mask)&~mask;
        end=std::min(end,hi)&~mask;
        if (end>start && end-start>=bytes)
            candidates.push_back(std::clamp(first&~mask,start,end-bytes));
    };
    // Snapshot gaps before mapping: never modify the VMA list while walking it.
    if (FILE* maps=fopen("/proc/self/maps","re")) {
        uintptr_t prev=lo;
        char* line=nullptr;
        size_t cap=0;
        while (prev<hi) {
            if (getline(&line,&cap,maps)<0) {
                if (feof(maps)) gap(prev,hi);
                else { err=errno; LOG("maps read failed err=%d",err); }
                break;
            }
            uintptr_t start,end;
            if (sscanf(line,"%lx-%lx",&start,&end)!=2 || end<=start) {
                err=EINVAL; LOG("maps parse failed err=%d",err); break;
            }
            if (start>prev) gap(prev,start);
            prev=std::max(prev,end);
        }
        free(line);
        fclose(maps);
    } else { err=errno; LOG("maps open failed err=%d",err); }
    auto distance=[first](uintptr_t p){ return p<first ? first-p : p-first; };
    std::sort(candidates.begin(),candidates.end(),[&](auto a,auto b){return distance(a)<distance(b);});
    constexpr int flags=MAP_PRIVATE|MAP_ANONYMOUS;
    for (auto cand:candidates) {
        void* hint=reinterpret_cast<void*>(cand);
        void* m=mmap(hint,bytes,PROT_READ|PROT_WRITE,flags|MAP_FIXED_NOREPLACE,-1,0);
        if (m==MAP_FAILED && (errno==EINVAL || errno==EOPNOTSUPP))
            m=mmap(hint,bytes,PROT_READ|PROT_WRITE,flags,-1,0);
        if (m==MAP_FAILED) { err=errno; continue; }
        // Old kernels may silently treat NOREPLACE as an advisory hint.
        auto p=reinterpret_cast<uintptr_t>(m);
        if (p>=lo && p<=hi-bytes && branch(first,p+bytes) && branch(p,last)) {
            LOG("pool=%lx bias=%lx bytes=%zu",p,bias,bytes);
            return p;
        }
        err=ERANGE;
        release(m,bytes);
    }
    LOG("pool alloc failed bias=%lx lo=%lx hi=%lx gaps=%zu err=%d",bias,lo,hi,candidates.size(),err);
    return 0;
}
}

int prepare_guard() {
    static bool attached=false;
    if (attached) return 0;
    void* base=nullptr;
    dl_iterate_phdr(find_engine,&base);
    if (!base) {
        static bool warned=false;
        if (!warned) LOG("waiting for libhyper_os_flutter.so before install");
        warned=true;
        return EAGAIN;
    }
    void* prev=nullptr;
    const int rc=hook_engine_plt(base,reinterpret_cast<void*>(hook_madvise),&prev);
    LOG("madvise pltHook base=%p rc=%d original=%p",base,rc,prev);
    if (rc || !prev || prev==reinterpret_cast<void*>(hook_madvise)) return EINVAL;
    original.store(reinterpret_cast<Advice>(prev),std::memory_order_release);
    attached=true;
    return 0;
}

bool patches_intact() {
    if (installed.empty()) { LOG("patches_intact failed: no_patches"); return false; }
    const auto bias=find_image();
    if (!bias) { LOG("patches_intact failed: image_missing"); return false; }
    if (bias!=state.bias) { LOG("patches_intact failed: bias_changed"); return false; }
    for (const auto& p:installed) {
        const auto obs=__atomic_load_n(p.target,__ATOMIC_ACQUIRE);
        if (obs!=p.jump) {
            LOG("patches_intact failed: branch_mismatch VA=%lx obs=%08x exp=%08x",reinterpret_cast<uintptr_t>(p.target)-state.bias,obs,p.jump);
            return false;
        }
    }
    return true;
}

bool install(uintptr_t bias,std::span<const Site> sites) {
    const long pageSize=sysconf(_SC_PAGESIZE);
    if (pageSize<=0 || sites.empty()) {
        LOG("invalid pool inputs page=%ld sites=%zu err=%d",pageSize,sites.size(),pageSize<=0 ? errno : EINVAL);
        return false;
    }
    const size_t page=pageSize;
    const size_t bytes=(sites.size()*1024+page-1)&~(page-1);
    const uintptr_t pool=allocate_pool(bias,sites,page,bytes);
    if (!pool) return false;
    auto fail=[&](){release(reinterpret_cast<void*>(pool),bytes); return false;};
    std::vector<Patch> patches;
    uintptr_t pc=pool;
    for (auto &s:sites) {
        auto target=bias+s.va;
        auto n=reinterpret_cast<uintptr_t>(s.end)-reinterpret_cast<uintptr_t>(s.begin);
        if (n>992 || (n&3) || memcmp(reinterpret_cast<void*>(target),s.words,16)) {
            LOG("site refused VA=%x observed=%08x n=%zu err=%d",s.va,*reinterpret_cast<uint32_t*>(target),n,EINVAL);
            return fail();
        }
        auto jump=branch(target,pc);
        if (!jump) {
            LOG("branch encode failed VA=%x pool=%lx n=%zu err=%d",s.va,pool,n,ERANGE);
            return fail();
        }
        patches.push_back({reinterpret_cast<uint32_t*>(target),s.words[0],jump});
        memcpy(reinterpret_cast<void*>(pc),s.begin,n);
        // Template ends with a branch slot, a second branch slot and an aligned State* literal.
        auto tail=reinterpret_cast<uint32_t*>(pc+n);
        tail[0]=branch(pc+n,target+4);
        tail[1]=branch(pc+n+4,s.alternate_va ? bias+s.alternate_va : target+12);
        if (!tail[0] || !tail[1] || ((pc+n)&7)) {
            LOG("tail encode failed VA=%x pool=%lx n=%zu err=%d",s.va,pool,n,((pc+n)&7) ? EINVAL : ERANGE);
            return fail();
        }
        *reinterpret_cast<State**>(pc+n+8)=&state;
        pc+=1024;
    }
    flush(pool,bytes);
    if (mprotect(reinterpret_cast<void*>(pool),bytes,PROT_READ|PROT_EXEC)) {
        LOG("pool RX failed pool=%lx err=%d",pool,errno);
        return fail();
    }
    errno=0;
    if (!verify_image(bias)) {
        LOG("verify_image recheck failed bias=%lx err=%d",bias,errno);
        return fail();
    }
    if (published.load() || patches.size()>std::size(protected_pages) || prepare_guard()) return fail();
    granule=page;
    unsigned n=0;
    for (const auto& p:patches)
        protected_pages[n++]=reinterpret_cast<uintptr_t>(p.target)&~(page-1);
    std::sort(protected_pages,protected_pages+n);
    n=std::unique(protected_pages,protected_pages+n)-protected_pages;
    published.store(n,std::memory_order_release);
    LOG("madvise protected pages=%u page_size=%zu",n,page);
    // A live Dart thread may already be executing on the target page. Never remove X.
    // Runtime gates stay zero until every patch is installed and RX restored.
    for (auto p:patches) {
        auto addr=reinterpret_cast<uintptr_t>(p.target);
        void *base=reinterpret_cast<void*>(addr&~(page-1));
        if (mprotect(base,page,PROT_READ|PROT_WRITE|PROT_EXEC)) { LOG("RWX failed VA=%lx err=%d",addr-bias,errno); return false; }
        bool ok=__atomic_compare_exchange_n(p.target,&p.original,p.jump,false,__ATOMIC_SEQ_CST,__ATOMIC_RELAXED);
        flush(addr,4);
        bool restored=mprotect(base,page,PROT_READ|PROT_EXEC)==0;
        if (!restored) {
            int err=errno;
            if (mprotect(base,page,PROT_READ|PROT_EXEC))
                LOG("RX restore retry failed VA=%lx err=%d",addr-bias,errno);
            LOG("RX restore failed VA=%lx err=%d",addr-bias,err);
        }
        if (!ok) LOG("CAS mismatch VA=%lx observed=%08x err=%d",addr-bias,p.original,EAGAIN);
        if (!ok || !restored) return false;
    }
    installed.swap(patches);
    // Never unmap executable slots after publication (other threads can be in flight).
    return true;
}
