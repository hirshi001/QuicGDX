// The native half of the QuicGdx engine: one QUIC connection (ngtcp2 plus its
// OpenSSL session, send buffers and upcalls to Java) and the TLS contexts
// connections are made from. NativeConnection.java and NativeTls.java are thin
// JNI wrappers over these functions.
//
// Nothing here is thread safe. A connection, and the engine context it was
// made with, are used from one thread at a time.
#pragma once

#include <jni.h>
#include <cstddef>
#include <cstdint>

struct QgTls;
struct QgContext;
struct QgConn;

struct QgConfig {
    uint64_t idle_timeout_ns;
    uint64_t handshake_timeout_ns;
    uint64_t max_data;
    uint64_t max_stream_data;
    uint64_t max_streams_bidi;
    uint64_t max_streams_uni;
    // The largest UDP payload the peer is told it may send, or 0 for the most QUIC allows.
    uint64_t max_udp_payload_size;
};

// Looks up the Java callback methods. Returns false, with a Java exception
// pending, if they cannot be found.
bool qg_init(JNIEnv *env);

// --- TLS contexts ----------------------------------------------------------

QgTls *qg_tls_client_new();
// Adds a DER certificate to the authorities a client context trusts.
bool qg_tls_add_trusted(QgTls *tls, const uint8_t *der, size_t len);
// alpn is a list of protocol names, each preceded by its length in one byte,
// most preferred first. Returns null if the certificate or key is unusable.
QgTls *qg_tls_server_new(const char *cert_chain_pem, const char *private_key_pem, const uint8_t *alpn, size_t alpn_len);
void qg_tls_free(QgTls *tls);

// Writes a new self-signed certificate and its private key, both PEM, one
// after the other into a malloc'd string the caller frees. Null on failure.
char *qg_self_signed(const char *host, int days);

// --- Engine context --------------------------------------------------------

// State shared by an engine's connections: the buffer data is handed to Java
// in, and the secret behind stateless reset tokens.
QgContext *qg_context_new(JNIEnv *env);
void qg_context_free(JNIEnv *env, QgContext *context);

// --- Connections -----------------------------------------------------------

// Functions returning int or jlong return a negative ngtcp2 error code on
// failure unless stated otherwise. Those taking env may call back into Java.

QgConn *qg_conn_client_new(JNIEnv *env, QgContext *context, QgTls *tls, jobject callbacks, const char *host,
                           const char *alpn, const QgConfig &config, uint64_t ts, int *error);
// packet is the datagram that may start the connection. Fails unless it is a
// valid QUIC Initial packet.
QgConn *qg_conn_server_new(JNIEnv *env, QgContext *context, QgTls *tls, jobject callbacks, const uint8_t *packet,
                           size_t len, const QgConfig &config, uint64_t ts, int *error);
void qg_conn_free(JNIEnv *env, QgConn *conn);

// Makes a client accept only a certificate whose SHA-256 is one of count
// 32-byte hashes, in place of the usual checks.
void qg_conn_pin_certificates(QgConn *conn, const uint8_t *hashes, size_t count);
// Copies the connection's first Source Connection ID to dest (at least 20
// bytes) and returns its length. Later ones are reported by callback.
size_t qg_conn_initial_scid(QgConn *conn, uint8_t *dest);

int qg_conn_read(JNIEnv *env, QgConn *conn, const uint8_t *packet, size_t len, uint64_t ts);
// Writes the next datagram to send into dest. Returns its length, or 0 if
// there is nothing to send now.
int qg_conn_write(JNIEnv *env, QgConn *conn, uint8_t *dest, size_t cap, uint64_t ts);

// The most streams a plan can name.
#define QG_MAX_SEND_PLAN 8
// Says what the next packet qg_conn_write puts together should hold: data from
// these streams, in this order, ahead of datagrams, and no more than limits[i]
// bytes of each (0 for as much as fits). Room left over goes to other streams
// in turn, unless hold is set: then nothing else of the application's goes
// into the packet, and with no streams named, nothing of it at all. The plan
// is used once.
void qg_conn_set_send_plan(QgConn *conn, const int64_t *streams, const int32_t *limits, size_t count, bool hold);

// Set in the result of qg_conn_ready_streams when a datagram is waiting.
#define QG_READY_DATAGRAM 0x10000
// Writes the IDs of streams that have something to send and are free to send
// it, at most cap (which must be below QG_READY_DATAGRAM), with how many bytes
// each has waiting, and returns how many streams.
int qg_conn_ready_streams(QgConn *conn, int64_t *dest, int64_t *unsent, size_t cap);
// The time at which qg_conn_handle_expiry must be called; UINT64_MAX if never.
uint64_t qg_conn_expiry(QgConn *conn);
int qg_conn_handle_expiry(JNIEnv *env, QgConn *conn, uint64_t ts);
bool qg_conn_handshake_completed(QgConn *conn);
// Writes the negotiated application protocol to out (at least 256 bytes), or returns false if there is none yet.
bool qg_conn_alpn(QgConn *conn, char *out);

// Returns the new stream's ID.
int qg_conn_rotate_dcid(QgConn *conn, uint64_t ts);
jlong qg_conn_open_stream(QgConn *conn, bool bidirectional);
int qg_conn_stream_write(QgConn *conn, int64_t stream_id, const uint8_t *data, size_t len);
int qg_conn_stream_finish(QgConn *conn, int64_t stream_id);
int qg_conn_stream_reset(QgConn *conn, int64_t stream_id, uint64_t error_code);
int qg_conn_stream_stop_reading(QgConn *conn, int64_t stream_id, uint64_t error_code);
// Bytes written to the stream that have not yet been put in a packet.
jlong qg_conn_stream_buffered(QgConn *conn, int64_t stream_id);

// The longest datagram the peer and the path allow; 0 if none can be sent.
int qg_conn_max_datagram_size(QgConn *conn);
// Queues a datagram. Returns false if it is too long or the queue is full.
bool qg_conn_send_datagram(QgConn *conn, const uint8_t *data, size_t len);

// Writes the packet that tells the peer the application closed the
// connection. Returns its length, or 0 if none can be sent at this stage.
int qg_conn_write_app_close(QgConn *conn, uint8_t *dest, size_t cap, uint64_t error_code, const char *reason,
                            uint64_t ts);
// The same, for the failure that the last qg_conn_read, qg_conn_write or
// qg_conn_handle_expiry reported.
int qg_conn_write_error_close(QgConn *conn, uint8_t *dest, size_t cap, uint64_t ts);

// Describes the close the peer sent, once qg_conn_read has returned
// NGTCP2_ERR_DRAINING. application is whether the peer's application closed
// it, as opposed to its QUIC or TLS stack.
void qg_conn_peer_close(QgConn *conn, bool *application, uint64_t *error_code);
// The peer's reason, as printable ASCII, in a malloc'd string the caller frees.
char *qg_conn_peer_close_reason(QgConn *conn);
