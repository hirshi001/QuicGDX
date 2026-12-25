#include "quicgdx_udp.h"

#include <string.h>

#if defined(_WIN32)

// Windows has no call that receives several datagrams, and its sockets are not file descriptors. Java does the
// receiving there.
int qg_udp_support() { return 0; }
int qg_udp_fd(JNIEnv *, jobject) { return QG_UDP_ERR_UNSUPPORTED; }
int qg_udp_recv_batch(int, const QgUdpSlot *, int, uint8_t *) { return QG_UDP_ERR_UNSUPPORTED; }

#else

#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif

#if defined(__APPLE__)
#include <TargetConditionals.h>
#endif

#include <errno.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/uio.h>

int qg_udp_support() {
#if defined(__APPLE__) && TARGET_OS_IPHONE
    // The socket's descriptor is read out of the Java runtime's own classes, and iOS has another runtime than the
    // ones that has been tried with. Java does the receiving there.
    return 0;
#elif defined(__linux__)
    return 2;
#else
    return 1;
#endif
}

namespace {

// An int field of an object, or fallback if it has no such field.
bool int_field(JNIEnv *env, jobject object, const char *name, jint *value) {
    jclass cls = env->GetObjectClass(object);
    jfieldID field = env->GetFieldID(cls, name, "I");
    env->DeleteLocalRef(cls);
    if (field == nullptr) {
        env->ExceptionClear();
        return false;
    }
    *value = env->GetIntField(object, field);
    return true;
}

void write_meta(uint8_t *meta, int32_t length, const sockaddr_storage &from) {
    memset(meta, 0, QG_UDP_META_BYTES);
    memcpy(meta, &length, sizeof(length));
    if (from.ss_family == AF_INET) {
        const sockaddr_in *in = (const sockaddr_in *)&from;
        uint16_t port = ntohs(in->sin_port);
        meta[4] = 4;
        memcpy(meta + 6, &port, sizeof(port));
        memcpy(meta + 8, &in->sin_addr, 4);
    } else if (from.ss_family == AF_INET6) {
        const sockaddr_in6 *in6 = (const sockaddr_in6 *)&from;
        uint16_t port = ntohs(in6->sin6_port);
        uint32_t scope = in6->sin6_scope_id;
        meta[4] = 6;
        memcpy(meta + 6, &port, sizeof(port));
        memcpy(meta + 8, &in6->sin6_addr, 16);
        memcpy(meta + 24, &scope, sizeof(scope));
    }
}

bool nothing_waiting(int error) {
    return error == EAGAIN || error == EWOULDBLOCK || error == EINTR;
}

} // namespace

int qg_udp_fd(JNIEnv *env, jobject channel) {
#if defined(__APPLE__) && TARGET_OS_IPHONE
    return QG_UDP_ERR_UNSUPPORTED;
#endif
    if (channel == nullptr) return QG_UDP_ERR_ARGUMENT;
    jint fd = -1;
    // OpenJDK's channel keeps the number itself, as well as inside a FileDescriptor.
    if (int_field(env, channel, "fdVal", &fd) && fd >= 0) return fd;

    jclass cls = env->GetObjectClass(channel);
    jfieldID field = env->GetFieldID(cls, "fd", "Ljava/io/FileDescriptor;");
    env->DeleteLocalRef(cls);
    if (field == nullptr) {
        env->ExceptionClear();
        return QG_UDP_ERR_UNSUPPORTED;
    }
    jobject descriptor = env->GetObjectField(channel, field);
    if (descriptor == nullptr) return QG_UDP_ERR_UNSUPPORTED;
    // "fd" on OpenJDK, "descriptor" on Android.
    bool found = int_field(env, descriptor, "fd", &fd) || int_field(env, descriptor, "descriptor", &fd);
    env->DeleteLocalRef(descriptor);
    return found && fd >= 0 ? fd : QG_UDP_ERR_UNSUPPORTED;
}

int qg_udp_recv_batch(int fd, const QgUdpSlot *slots, int count, uint8_t *meta) {
    if (fd < 0 || slots == nullptr || meta == nullptr || count < 0) return QG_UDP_ERR_ARGUMENT;
    if (count > QG_UDP_MAX_BATCH) count = QG_UDP_MAX_BATCH;

    struct iovec iov[QG_UDP_MAX_BATCH];
    for (int i = 0; i < count; i++) {
        if (slots[i].address == 0 || slots[i].capacity == 0) return QG_UDP_ERR_ARGUMENT;
        iov[i].iov_base = (void *)(uintptr_t)slots[i].address;
        iov[i].iov_len = (size_t)slots[i].capacity;
    }

    static thread_local sockaddr_storage names[QG_UDP_MAX_BATCH];

#if defined(__linux__)
    struct mmsghdr messages[QG_UDP_MAX_BATCH];
    memset(messages, 0, sizeof(struct mmsghdr) * (size_t)count);
    for (int i = 0; i < count; i++) {
        names[i].ss_family = AF_UNSPEC;
        messages[i].msg_hdr.msg_name = &names[i];
        messages[i].msg_hdr.msg_namelen = sizeof(sockaddr_storage);
        messages[i].msg_hdr.msg_iov = &iov[i];
        messages[i].msg_hdr.msg_iovlen = 1;
    }
    // Everything that is waiting, up to count, in one trip to the kernel.
    int received = recvmmsg(fd, messages, (unsigned int)count, MSG_DONTWAIT, nullptr);
    if (received < 0) return nothing_waiting(errno) ? 0 : QG_UDP_ERR_SOCKET;
    for (int i = 0; i < received; i++)
        write_meta(meta + (size_t)i * QG_UDP_META_BYTES, (int32_t)messages[i].msg_len, names[i]);
    return received;
#else
    // No call for several here, so one for each: what is saved is the crossing from Java and back for every datagram.
    int received = 0;
    while (received < count) {
        names[received].ss_family = AF_UNSPEC;
        socklen_t length = sizeof(sockaddr_storage);
        ssize_t n = recvfrom(fd, iov[received].iov_base, iov[received].iov_len, MSG_DONTWAIT,
                             (sockaddr *)&names[received], &length);
        if (n < 0) {
            if (nothing_waiting(errno) || received > 0) break;
            return QG_UDP_ERR_SOCKET;
        }
        write_meta(meta + (size_t)received * QG_UDP_META_BYTES, (int32_t)n, names[received]);
        received++;
    }
    return received;
#endif
}

#endif
