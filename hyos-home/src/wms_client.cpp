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
#include <mutex>

namespace {
constexpr int magic=0x4d414741, version=1, query=0x4d4751, report=0x4d4752;
constexpr int module=10100;
std::mutex lock;
int64_t expires;
int64_t now() {
    timespec ts{};
    clock_gettime(CLOCK_BOOTTIME,&ts);
    return ts.tv_sec*1000LL+ts.tv_nsec/1000000;
}
void revoke() {
    state.enabled.store(0);
    expires=0;
}
void* watchdog(void*) {
    for (;;) {
        usleep(250000);
        std::lock_guard guard(lock);
        if (expires && now()>=expires) { revoke(); LOG("lease expired"); }
    }
}
struct Snapshot { int64_t revision; int32_t lease,tablet,a,b; };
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
        if (AIBinder_transact(binder,code,&in,&out,0) || !out || AParcel_getDataSize(out)!=56) return false;
        int32_t m,v;
        return !AParcel_readInt32(out,&m) && m==magic && !AParcel_readInt32(out,&v) && v==version &&
            !AParcel_readInt64(out,&s.revision) && s.revision>0 && !AParcel_readInt32(out,&s.lease) && s.lease==5000 &&
            !AParcel_readInt32(out,&s.tablet) && s.tablet==1 && !AParcel_readInt32(out,&s.a) && !AParcel_readInt32(out,&s.b) &&
            (unsigned)s.a<=2 && (unsigned)s.b<=1;
    }
};

// A marker survives only the first 30 seconds after installation. A rapid
// ordinary process kill is conservatively counted like an abnormal exit.
struct Marker { int64_t time; unsigned count; };
constexpr char path[]="/data/user/0/com.miui.home/cache/.maga-home-start";
int arm(int& err) {
    if (getuid()>=100000) { err=EACCES; return 6; }
    int fd=open(path,O_RDWR|O_CREAT|O_NOFOLLOW|O_CLOEXEC|O_NONBLOCK,0600);
    if (fd<0) { err=errno; return 6; }
    struct stat st{};
    if (fstat(fd,&st)) { err=errno; close(fd); return 6; }
    if (!S_ISREG(st.st_mode) || st.st_uid!=getuid() || st.st_nlink!=1) {
        err=EPERM; close(fd); return 6;
    }
    Marker old{},next{now(),1};
    if (pread(fd,&old,sizeof old,0)==sizeof old && old.time>0 && old.time<=next.time && next.time-old.time<30000) {
        if (old.count>=2) { close(fd); return 4; }
        ++next.count;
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
    const int64_t deadline = now() + 2000;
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
        const auto remaining = deadline - now();
        if (remaining <= 0) break;
        usleep(static_cast<useconds_t>((remaining < 50 ? remaining : 50) * 1000));
    } while (now() < deadline);
    LOG("skip worker: home main cmdline not confirmed within 2000 ms");
    return false;
}
void* worker(void*) {
    if (!wait_for_home_main()) return nullptr;
    pthread_t t;
    if (pthread_create(&t,nullptr,watchdog,nullptr)) {
        LOG("skip worker: lease watchdog startup failed");
        return nullptr;
    }
    pthread_detach(t);
    int status=1;
    bool attempted=false,hit=false,armLogged=false;
    uintptr_t verifiedBias=0;
    struct LogSnapshot {
        bool ok,hit;
        int status;
        uint32_t enabled,samples,icons,handles,controllers,measures,commits,rejected,handle_pos;
        uint64_t pair;
        bool operator==(const LogSnapshot&) const = default;
    } logged{};
    int64_t clearAt=0, nextLog=0;
    for (;;) {
        int64_t start=now();
        if (clearAt && start>=clearAt) { unlink(path); clearAt=0; }
        Snapshot s{};
        bool ok=Transaction{}.call(s,query);
        if (ok && !attempted) {
            if (auto bias=find_image()) {
                hit=true;
                if (verifiedBias!=bias && !verify_image(bias)) { attempted=true; status=2; }
                else if (verifiedBias=bias; s.a || s.b) {
                    int err=0;
                    status=arm(err);
                    if (status==6) {
                        // The launcher may already be running while its CE cache is locked.
                        if (!armLogged) { LOG("arm unavailable err=%d",err); armLogged=true; }
                    } else {
                        attempted=true;
                        if (!status) { clearAt=now()+30000; status=install_home(bias); }
                        LOG("801030343 install status=%d",status);
                    }
                } else status=7;
            }
        }
        uint32_t enabled=0;
        {
            std::lock_guard guard(lock);
            if (ok && !status && now()-start<s.lease) {
                enabled=(s.a ? BIG_SINGLE_ICON : 0u) | (s.b ? FOLDER_RESIZE : 0u)
                    | (s.a==2 ? HIDE_BIG_ICON_TITLE : 0u);
                expires=start+s.lease;
                state.enabled.store(enabled);
            } else revoke();
            if (ok && !s.a) state.pair.store(0);
        }
        int a=status, b=status;
        if (status==7) a=b=0;
        if ((enabled&1) && !state.pair.load()) a=5;
        if ((enabled&2) && state.rejected.load()) b=8;
        int flags=(hit?2:0)|((!status || status==7)?1:0)|((enabled&1)&&!a?4:0)|((enabled&2)&&!b?8:0);
        Snapshot ack{};
        const bool ackOk=ok && Transaction{}.call(ack,report,flags,a,b);
        if (!ackOk || ack.revision!=s.revision) {
            std::lock_guard guard(lock);
            // Gate off on a stale report; a newer title mode still uses the same cover.
            revoke();
            if (ackOk && !ack.a) state.pair.store(0);
            ok=false;
        }
        const LogSnapshot current{ok,hit,status,state.enabled.load(),state.samples.load(),state.icons.load(),
            state.handles.load(),state.controllers.load(),state.measures.load(),state.commits.load(),state.rejected.load(),
            state.handle_pos.load(),state.pair.load()};
        const auto stamp=now();
        if (current!=logged || stamp>=nextLog) {
            LOG("wms=%d image=%d status=%d gates=%u sample=%u pair=%.1fx%.1f icon=%u handle=%u handle_pos=%u ctl=%u measure=%u commit=%u rejected=%u",
                current.ok,current.hit,current.status,current.enabled,current.samples,
                static_cast<uint32_t>(current.pair)/65536.0, (current.pair >> 32)/65536.0,
                current.icons,current.handles,current.handle_pos,current.controllers,current.measures,
                current.commits,current.rejected);
            logged=current;
            nextLog=stamp+60000;
        }
        usleep(attempted || status==7 ? 1500000 : 100000);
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
