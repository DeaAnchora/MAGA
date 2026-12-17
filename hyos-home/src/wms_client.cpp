#include "wms_client.h"
#include "image_guard.h"
#include <android/binder_ibinder.h>
#include <android/binder_parcel.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <pthread.h>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <algorithm>

namespace {
constexpr int magic=0x4d414741, version=2, query=0x4d4751, report=0x4d4752;
constexpr int module=10200;

int64_t now() {
    timespec ts{};
    clock_gettime(CLOCK_BOOTTIME,&ts);
    return ts.tv_sec*1000LL+ts.tv_nsec/1000000;
}
int64_t lease_now() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC,&ts);
    return ts.tv_sec*1000LL+ts.tv_nsec/1000000;
}
struct Snapshot { int64_t revision; int32_t lease,tablet,a,b,radius,glass; };
void apply(const Snapshot& s) {
    uint32_t bits=(s.a ? BIG_SINGLE_ICON : 0u) | (s.b ? FOLDER_RESIZE : 0u)
        | (s.a==2 ? HIDE_BIG_ICON_TITLE : 0u) | (s.radius ? UNIFIED_CORNER : 0u)
        | (s.glass ? ICON_GLASS_BORDER : 0u);
    state.corner_radius_q16.store(s.radius << 16);
    state.glass_style.store(s.glass);
    state.enabled.store(bits);
    if (!s.a) state.pair.store(0);
}
struct Transaction {
    AIBinder* binder{};
    AParcel *in{}, *out{};
    ~Transaction() {
        if (in) AParcel_delete(in);
        if (out) AParcel_delete(out);
        if (binder) AIBinder_decStrong(binder);
    }
    bool call(Snapshot& s,int code,int flags=0,int a=0,int b=0) {
        // ServiceManager API is exported on Android but not in NDK r27 link stubs.
        static auto check=reinterpret_cast<AIBinder*(*)(const char*)>(dlsym(RTLD_DEFAULT,"AServiceManager_checkService"));
        static auto cls=AIBinder_Class_define("android.view.IWindowManager",[](void* x){return x;},[](void*){},
            [](AIBinder*,transaction_code_t,const AParcel*,AParcel*)->binder_status_t{return STATUS_UNKNOWN_TRANSACTION;});
        if (!check || !cls || !(binder=check("window")) || !AIBinder_associateClass(binder,cls) ||
            AIBinder_prepareTransaction(binder,&in)!=STATUS_OK) return false;
        if (AParcel_writeInt32(in,magic) || AParcel_writeInt32(in,version)) return false;
        if (code==report) for (int v:{module,flags,a,b}) if (AParcel_writeInt32(in,v)) return false;
        if (AIBinder_transact(binder,code,&in,&out,0) || !out || AParcel_getDataSize(out)!=64) return false;
        int32_t m,v;
        return !AParcel_readInt32(out,&m) && m==magic && !AParcel_readInt32(out,&v) && v==version &&
            !AParcel_readInt64(out,&s.revision) && s.revision>0 && !AParcel_readInt32(out,&s.lease) && s.lease==5000 &&
            !AParcel_readInt32(out,&s.tablet) && s.tablet==1 && !AParcel_readInt32(out,&s.a) && !AParcel_readInt32(out,&s.b) &&
            (unsigned)s.a<=2 && (unsigned)s.b<=1 && !AParcel_readInt32(out,&s.radius) &&
            (!s.radius || (s.radius>=10 && s.radius<=36)) && !AParcel_readInt32(out,&s.glass) &&
            (unsigned)s.glass<=3 && (!s.glass || s.a);
    }
};

// A marker survives only the first 30 seconds after installation. A rapid
// ordinary process kill is conservatively counted like an abnormal exit.
struct Marker { int64_t time; uint64_t boot_hash; unsigned count; };
constexpr char deCache[]="/data/user_de/0/com.miui.home/cache";
constexpr char dePath[]="/data/user_de/0/com.miui.home/cache/.maga-home-start";
constexpr char cePath[]="/data/user/0/com.miui.home/cache/.maga-home-start";
int arm(int& err,const char*& activeMarkerPath) {
    if (getuid()>=100000) { err=EACCES; return 6; }
    int id=open("/proc/sys/kernel/random/boot_id",O_RDONLY|O_CLOEXEC);
    if (id<0) { err=errno; return 6; }
    unsigned char uuid[36];
    auto n=read(id,uuid,sizeof uuid);
    if (n!=sizeof uuid) err=n<0?errno:EIO;
    close(id);
    if (err) return 6;
    uint64_t hash=14695981039346656037ULL;
    for (auto byte:uuid) hash=(hash^byte)*1099511628211ULL;
    constexpr int flags=O_RDWR|O_CREAT|O_NOFOLLOW|O_CLOEXEC|O_NONBLOCK;
    activeMarkerPath=dePath;
    int fd=open(dePath,flags,0600);
    if (fd<0 && errno==ENOENT) {
        mkdir(deCache,0700);
        fd=open(dePath,flags,0600);
    }
    if (fd<0) {
        activeMarkerPath=cePath;
        fd=open(cePath,flags,0600);
    }
    if (fd<0) { err=errno; return 6; }
    struct stat st{};
    if (fstat(fd,&st)) { err=errno; close(fd); return 6; }
    if (!S_ISREG(st.st_mode) || st.st_uid!=getuid() || st.st_nlink!=1) {
        err=EPERM; close(fd); return 6;
    }
    Marker old{},next{now(),hash,1};
    if (pread(fd,&old,sizeof old,0)==sizeof old && old.boot_hash==hash &&
        old.time>0 && old.time<=next.time && next.time-old.time<8000) {
        if (old.count>=3) { close(fd); return 4; }
        next.count=old.count+1;
    }
    const auto written=pwrite(fd,&next,sizeof next,0);
    if (written<0) err=errno;
    else if (written!=sizeof next) err=EIO;
    else if (fsync(fd)) err=errno;
    close(fd);
    return err?6:0;
}
bool wait_for_home_main() {
    constexpr char home[] = "com.miui.home";
    const int64_t deadline = lease_now() + 2000;
    do {
        char cmdline[128]{};
        int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            ssize_t n = read(fd, cmdline, sizeof(cmdline) - 1);
            close(fd);
            // Require the real argv[0] delimiter, not just a matching prefix.
            if (n >= static_cast<ssize_t>(sizeof(home)) &&
                std::memcmp(cmdline, home, sizeof(home) - 1) == 0) {
                if (cmdline[sizeof(home) - 1] == '\0') return true;
                if (cmdline[sizeof(home) - 1] == ':') {
                    LOG("skip home subprocess cmdline=%s", cmdline);
                    return false;
                }
            }
        }
        const auto remaining = deadline - lease_now();
        if (remaining <= 0) break;
        usleep(static_cast<useconds_t>((remaining < 50 ? remaining : 50) * 1000));
    } while (lease_now() < deadline);
    LOG("skip worker: home main cmdline not confirmed within 2000 ms");
    return false;
}
void* worker(void*) {
    if (!wait_for_home_main()) return nullptr;
    int retry=200;
    int64_t inspectAt=0;
    int status=1;
    bool attempted=false,hit=false,armLogged=false;
    uintptr_t verifiedBias=0;
    struct LogSnapshot {
        bool ok,hit;
        int status;
        uint32_t enabled,samples,icons,handles,controllers,measures,commits,rejected,handle_pos;
        uint64_t pair;
        uint32_t corner_radius_q16,folder_radii,icon_radii;
        uint32_t glass_strokes,obs_folder_r_q16,obs_bloom_r_q16;
        uint32_t obs_painter_flags,paint_nonnull,obs_paint_w_q16;
        uint32_t obs_paint_h_q16,obs_paint_max_w_q16,obs_paint_max_h_q16;
        uint32_t obs_paint_plain,obs_paint_token,light_true;
        uint32_t light_false,glass_style,bg_shown,inset_hits,drop_kept,drop_styled,madvise_guarded;
        bool operator==(const LogSnapshot&) const = default;
    } logged{};
    const char* activeMarkerPath=nullptr;
    int64_t clearAt=0, nextLog=0;
    for (;;) {
        int64_t start=lease_now();
        if (!status && start>=inspectAt) {
            inspectAt=start+15000;
            if (!patches_intact()) {
                state.enabled.store(0);
                status=3;
                LOG("libapp mapping or branch lost; gates disabled until restart");
            }
        }
        if (clearAt && now()>=clearAt) { unlink(activeMarkerPath); clearAt=0; }
        Snapshot s{};
        bool ok=Transaction{}.call(s,query) && lease_now()-start<s.lease;
        if (ok && !attempted) {
            if (auto bias=find_image()) {
                hit=true;
                if (verifiedBias!=bias && !verify_image(bias)) { attempted=true; status=2; }
                else if (verifiedBias=bias; s.a || s.b || s.radius) {
                    if (int guard=prepare_guard()) {
                        attempted=guard!=EAGAIN;
                        status=attempted?3:1;
                    } else {
                        int err=0;
                        status=arm(err,activeMarkerPath);
                        if (status==6) {
                            // The launcher may already be running while its CE cache is locked.
                            if (!armLogged) { LOG("arm unavailable err=%d",err); armLogged=true; }
                        } else {
                            attempted=true;
                            if (!status) {
                                clearAt=now()+10000;
                                status=install_home(bias);
                                if (!status) inspectAt=start+15000;
                            }
                            LOG("801030343 install status=%d",status);
                        }
                    }
                } else status=7;
            }
        }
        if (ok && !status) apply(s);
        const auto enabled=state.enabled.load();
        int a=status, b=status;
        if (status==7) a=b=0;
        if ((enabled&1) && !state.pair.load()) a=5;
        if ((enabled&2) && state.rejected.load()) b=8;
        int flags=(hit?2:0)|((!status || status==7)?1:0)|((enabled&1)&&!a?4:0)|((enabled&2)&&!b?8:0);
        Snapshot ack{};
        const bool ackOk=ok && Transaction{}.call(ack,report,flags,a,b);
        if (ackOk && ack.revision!=s.revision && !status) apply(ack);
        ok=ackOk && ack.revision==s.revision;
        const LogSnapshot current{ok,hit,status,state.enabled.load(),state.samples.load(),state.icons.load(),
            state.handles.load(),state.controllers.load(),state.measures.load(),state.commits.load(),state.rejected.load(),
            state.handle_pos.load(),state.pair.load(),
            state.corner_radius_q16.load(),state.folder_radii.load(),state.icon_radii.load(),
            state.glass_strokes.load(),state.obs_folder_r_q16.load(),state.obs_bloom_r_q16.load(),
            state.obs_painter_flags.load(),state.paint_nonnull.load(),state.obs_paint_w_q16.load(),
            state.obs_paint_h_q16.load(),state.obs_paint_max_w_q16.load(),state.obs_paint_max_h_q16.load(),
            state.obs_paint_plain.load(),state.obs_paint_token.load(),state.light_true.load(),
            state.light_false.load(),state.glass_style.load(),state.bg_shown.load(),state.inset_hits.load(),state.drop_kept.load(),state.drop_styled.load(),state.madvise_guarded.load()};
        const auto stamp=now();
        if (current!=logged || stamp>=nextLog) {
            LOG("wms=%d image=%d status=%d gates=%u sample=%u pair=%.1fx%.1f icon=%u handle=%u handle_pos=%u ctl=%u measure=%u commit=%u rejected=%u",
                current.ok,current.hit,current.status,current.enabled,current.samples,
                static_cast<uint32_t>(current.pair)/65536.0, (current.pair >> 32)/65536.0,
                current.icons,current.handles,current.handle_pos,current.controllers,current.measures,
                current.commits,current.rejected);
            LOG("radius=%.2f folder_radii=%u icon_radii=%u glass_strokes=%u stock_folder=%.3f stock_bloom=%.4f painter_flags=%x",
                current.corner_radius_q16/65536.,current.folder_radii,current.icon_radii,current.glass_strokes,
                current.obs_folder_r_q16/65536.,current.obs_bloom_r_q16/65536.,current.obs_painter_flags);
            LOG("paint=%u max=%.1fx%.1f last=%.1fx%.1f plain=%u token=%u matched=%u light=%u/%u",
                current.paint_nonnull,current.obs_paint_max_w_q16/65536.,current.obs_paint_max_h_q16/65536.,
                current.obs_paint_w_q16/65536.,current.obs_paint_h_q16/65536.,current.obs_paint_plain,
                current.obs_paint_token,(current.obs_painter_flags>>3)&1u,current.light_true,current.light_false);
            LOG("glass_style=%u bg_shown=%u inset_hits=%u drop_kept=%u drop_styled=%u madvise_guarded=%u",
                current.glass_style,current.bg_shown,current.inset_hits,current.drop_kept,current.drop_styled,current.madvise_guarded);
            logged=current;
            nextLog=stamp+60000;
        }
        usleep(ok ? (attempted || status==7 ? 1500000 : 100000) : retry*1000);
        retry=ok ? 200 : std::min(1500,retry*2);
    }
}
}
void start_client() {
    static std::atomic_flag started;
    if (started.test_and_set()) return;
    pthread_t t;
    if (!pthread_create(&t,nullptr,worker,nullptr)) pthread_detach(t);
    else LOG("worker startup failed");
}
