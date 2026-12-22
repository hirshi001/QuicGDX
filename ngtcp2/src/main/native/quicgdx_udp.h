#ifndef QUICGDX_UDP_H
#define QUICGDX_UDP_H

#include <jni.h>
#include <stdint.h>

// Receiving several UDP datagrams with one call into native code, and where the system has the means (Linux's
// recvmmsg) with one call into the kernel. The socket is the JDK's: Java opens, binds, selects on and closes it, and
// only the receiving is done here.

// What is written for each datagram received, in the machine's byte order:
//   0  int32   the datagram's length, cut to its buffer's if it was longer
//   4  uint8   4 or 6 for the kind of the sender's address, 0 if it had none
//   6  uint16  the sender's port
//   8  16 bytes the sender's address, of which IPv4 uses the first four
//   24 uint32  the scope of a link-local IPv6 address, or 0
#define QG_UDP_META_BYTES 28

// The most datagrams one call takes.
#define QG_UDP_MAX_BATCH 64

#define QG_UDP_ERR_UNSUPPORTED (-1)
#define QG_UDP_ERR_ARGUMENT (-2)
#define QG_UDP_ERR_SOCKET (-3)

// 2 if a batch is received with one system call, 1 if native code receives but with a system call for each datagram,
// 0 if not at all on this system.
int qg_udp_support();

// The file descriptor behind a java.nio.channels.DatagramChannel, or a negative error code. No exception is left
// pending.
int qg_udp_fd(JNIEnv *env, jobject channel);

// Where one datagram is to be written.
struct QgUdpSlot {
    uint64_t address;
    uint64_t capacity;
};

// Receives up to count datagrams, without waiting, each into one slot. Returns how many were received, which is 0 when
// none is waiting, or a negative error code.
int qg_udp_recv_batch(int fd, const QgUdpSlot *slots, int count, uint8_t *meta);

#endif
