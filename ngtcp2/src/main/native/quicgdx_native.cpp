#include "quicgdx_native.h"

#include <ngtcp2/ngtcp2.h>
#include <ngtcp2/ngtcp2_crypto.h>
#include <ngtcp2/ngtcp2_crypto_ossl.h>

#include <openssl/err.h>
#include <openssl/evp.h>
#include <openssl/pem.h>
#include <openssl/rand.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <openssl/x509v3.h>

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <memory>
#include <string>
#include <vector>

namespace {

// Every Connection ID this library issues has this length, so that the
// Destination Connection ID of a short header packet can be located.
const size_t SCID_LEN = 16;
const size_t SHA256_LEN = 32;
const size_t SCRATCH_SIZE = 65536;
const size_t MAX_QUEUED_DATAGRAMS = 1024;

jmethodID m_handshake_completed;
jmethodID m_stream_opened;
jmethodID m_stream_data;
jmethodID m_stream_reset;
jmethodID m_stream_stop_sending;
jmethodID m_stream_closed;
jmethodID m_datagram;
jmethodID m_new_connection_id;
jmethodID m_connection_id_issued;
jmethodID m_connection_id_retired;

// Stream data handed to ngtcp2 must stay where it is until the peer
// acknowledges it, so it is kept in fixed blocks that are appended to and
// never moved. Every block but the last is full.
struct Chunk {
    static const size_t CAPACITY = 16384;
    size_t len = 0;
    uint8_t data[CAPACITY];
};

struct Stream {
    std::deque<std::unique_ptr<Chunk>> chunks;
    uint64_t base = 0;    // stream offset of the first byte of chunks.front()
    uint64_t written = 0; // stream offset one past the last byte the application wrote
    uint64_t sent = 0;    // stream offset of the next byte to hand to ngtcp2
    bool fin = false;     // the application has finished writing
    bool fin_sent = false;
    bool blocked = false; // flow control stopped the last attempt to send
    bool shut = false;    // sending has been reset or stopped

    bool wants_write() const { return !blocked && !shut && (sent < written || (fin && !fin_sent)); }
};

} // namespace

struct QgTls {
    SSL_CTX *ctx = nullptr;
    std::vector<uint8_t> alpn; // server only
};

struct QgContext {
    jbyteArray scratch = nullptr; // global reference
    uint8_t reset_secret[32];
};

struct QgConn {
    QgContext *context = nullptr;
    ngtcp2_conn *conn = nullptr;
    ngtcp2_crypto_ossl_ctx *ossl = nullptr;
    SSL *ssl = nullptr;
    ngtcp2_crypto_conn_ref ref;
    bool server = false;

    // Valid only while a function taking env is running.
    JNIEnv *env = nullptr;
    jobject callbacks = nullptr; // global reference

    std::map<int64_t, Stream> streams;
    int64_t last_served = -1;
    // Set by qg_conn_set_send_plan, and used up by the next qg_conn_write.
    int64_t plan_streams[QG_MAX_SEND_PLAN];
    size_t plan_limits[QG_MAX_SEND_PLAN];
    size_t plan_count = 0;
    bool plan_hold = false;
    std::deque<std::vector<uint8_t>> datagrams;
    std::vector<uint8_t> pinned;
    ngtcp2_cid initial_scid;

    // ngtcp2 tells paths apart by address. Which real peer a connection talks
    // to is the Java side's business, so every connection gets the same pair
    // of made-up addresses and never appears to change path.
    ngtcp2_sockaddr_in local_addr;
    ngtcp2_sockaddr_in remote_addr;
    ngtcp2_path path;

    ngtcp2_ccerr last_error;
};

namespace {

// --- Upcalls ---------------------------------------------------------------

// A Java exception leaves the connection unusable: ngtcp2 is told the callback
// failed, and the exception surfaces when the native method returns.
int after_upcall(QgConn *c) { return c->env->ExceptionCheck() ? NGTCP2_ERR_CALLBACK_FAILURE : 0; }

int upcall_bytes(QgConn *c, jmethodID method, const uint8_t *data, size_t len) {
    JNIEnv *env = c->env;
    jbyteArray array = env->NewByteArray((jsize)len);
    if (array == nullptr) return NGTCP2_ERR_CALLBACK_FAILURE;
    env->SetByteArrayRegion(array, 0, (jsize)len, (const jbyte *)data);
    env->CallVoidMethod(c->callbacks, method, array);
    env->DeleteLocalRef(array);
    return after_upcall(c);
}

// --- ngtcp2 callbacks ------------------------------------------------------

ngtcp2_conn *get_conn(ngtcp2_crypto_conn_ref *ref) { return ((QgConn *)ref->user_data)->conn; }

void rand_cb(uint8_t *dest, size_t destlen, const ngtcp2_rand_ctx *) { RAND_bytes(dest, (int)destlen); }

// Makes a Connection ID of this endpoint's own: random bytes, which the Java
// side is then shown and may change.
bool new_cid(QgConn *c, uint8_t *data, size_t len) {
    if (RAND_bytes(data, (int)len) != 1) return false;
    JNIEnv *env = c->env;
    jbyteArray array = env->NewByteArray((jsize)len);
    if (array == nullptr) return false;
    env->SetByteArrayRegion(array, 0, (jsize)len, (const jbyte *)data);
    env->CallVoidMethod(c->callbacks, m_new_connection_id, array);
    bool ok = !env->ExceptionCheck();
    if (ok) env->GetByteArrayRegion(array, 0, (jsize)len, (jbyte *)data);
    env->DeleteLocalRef(array);
    return ok;
}

int get_new_connection_id_cb(ngtcp2_conn *, ngtcp2_cid *cid, ngtcp2_stateless_reset_token *token, size_t cidlen,
                             void *user_data) {
    QgConn *c = (QgConn *)user_data;
    if (!new_cid(c, cid->data, cidlen)) return NGTCP2_ERR_CALLBACK_FAILURE;
    cid->datalen = cidlen;
    if (ngtcp2_crypto_generate_stateless_reset_token(token->data, c->context->reset_secret,
                                                     sizeof(c->context->reset_secret), cid) != 0) {
        return NGTCP2_ERR_CALLBACK_FAILURE;
    }
    return upcall_bytes(c, m_connection_id_issued, cid->data, cid->datalen);
}

int remove_connection_id_cb(ngtcp2_conn *, const ngtcp2_cid *cid, void *user_data) {
    return upcall_bytes((QgConn *)user_data, m_connection_id_retired, cid->data, cid->datalen);
}

int handshake_completed_cb(ngtcp2_conn *, void *user_data) {
    QgConn *c = (QgConn *)user_data;
    c->env->CallVoidMethod(c->callbacks, m_handshake_completed);
    return after_upcall(c);
}

int stream_open_cb(ngtcp2_conn *, int64_t stream_id, void *user_data) {
    QgConn *c = (QgConn *)user_data;
    c->streams[stream_id];
    c->env->CallVoidMethod(c->callbacks, m_stream_opened, (jlong)stream_id);
    return after_upcall(c);
}

int recv_stream_data_cb(ngtcp2_conn *conn, uint32_t flags, int64_t stream_id, uint64_t, const uint8_t *data,
                        size_t datalen, void *user_data, void *) {
    QgConn *c = (QgConn *)user_data;
    JNIEnv *env = c->env;
    bool fin = (flags & NGTCP2_STREAM_DATA_FLAG_FIN) != 0;
    size_t offset = 0;
    do {
        size_t n = datalen - offset;
        if (n > SCRATCH_SIZE) n = SCRATCH_SIZE;
        env->SetByteArrayRegion(c->context->scratch, 0, (jsize)n, (const jbyte *)(data + offset));
        offset += n;
        env->CallVoidMethod(c->callbacks, m_stream_data, (jlong)stream_id, c->context->scratch, (jint)n,
                            (jboolean)(fin && offset == datalen));
        if (after_upcall(c) != 0) return NGTCP2_ERR_CALLBACK_FAILURE;
    } while (offset < datalen);

    // The data has been consumed, so the peer may send that much more.
    ngtcp2_conn_extend_max_stream_offset(conn, stream_id, datalen);
    ngtcp2_conn_extend_max_offset(conn, datalen);
    return 0;
}

int acked_stream_data_offset_cb(ngtcp2_conn *, int64_t stream_id, uint64_t offset, uint64_t datalen, void *user_data,
                                void *) {
    QgConn *c = (QgConn *)user_data;
    auto it = c->streams.find(stream_id);
    if (it == c->streams.end()) return 0;
    Stream &s = it->second;
    // Acknowledged data is no longer needed for retransmission.
    uint64_t acked = offset + datalen;
    while (!s.chunks.empty() && s.base + Chunk::CAPACITY <= acked) {
        s.chunks.pop_front();
        s.base += Chunk::CAPACITY;
    }
    return 0;
}

int stream_close_cb(ngtcp2_conn *conn, uint32_t, int64_t stream_id, uint64_t, void *user_data, void *) {
    QgConn *c = (QgConn *)user_data;
    c->streams.erase(stream_id);
    // A stream the peer opened has gone, so it may open another in its place.
    bool local = ((stream_id & 1) != 0) == c->server;
    if (!local) {
        if (ngtcp2_is_bidi_stream(stream_id)) {
            ngtcp2_conn_extend_max_streams_bidi(conn, 1);
        } else {
            ngtcp2_conn_extend_max_streams_uni(conn, 1);
        }
    }
    c->env->CallVoidMethod(c->callbacks, m_stream_closed, (jlong)stream_id);
    return after_upcall(c);
}

int stream_reset_cb(ngtcp2_conn *, int64_t stream_id, uint64_t, uint64_t app_error_code, void *user_data, void *) {
    QgConn *c = (QgConn *)user_data;
    c->env->CallVoidMethod(c->callbacks, m_stream_reset, (jlong)stream_id, (jlong)app_error_code);
    return after_upcall(c);
}

// The peer has sent STOP_SENDING; ngtcp2 resets the stream in response.
int recv_stop_sending_cb(ngtcp2_conn *, int64_t stream_id, uint64_t app_error_code, void *user_data, void *) {
    QgConn *c = (QgConn *)user_data;
    auto it = c->streams.find(stream_id);
    if (it != c->streams.end()) it->second.shut = true;
    c->env->CallVoidMethod(c->callbacks, m_stream_stop_sending, (jlong)stream_id, (jlong)app_error_code);
    return after_upcall(c);
}

int recv_datagram_cb(ngtcp2_conn *, uint32_t, const uint8_t *data, size_t datalen, void *user_data) {
    QgConn *c = (QgConn *)user_data;
    if (datalen > SCRATCH_SIZE) return 0;
    c->env->SetByteArrayRegion(c->context->scratch, 0, (jsize)datalen, (const jbyte *)data);
    c->env->CallVoidMethod(c->callbacks, m_datagram, c->context->scratch, (jint)datalen);
    return after_upcall(c);
}

ngtcp2_callbacks make_callbacks(bool server) {
    ngtcp2_callbacks cb;
    memset(&cb, 0, sizeof(cb));
    if (server) {
        cb.recv_client_initial = ngtcp2_crypto_recv_client_initial_cb;
    } else {
        cb.client_initial = ngtcp2_crypto_client_initial_cb;
        cb.recv_retry = ngtcp2_crypto_recv_retry_cb;
    }
    cb.recv_crypto_data = ngtcp2_crypto_recv_crypto_data_cb;
    cb.encrypt = ngtcp2_crypto_encrypt_cb;
    cb.decrypt = ngtcp2_crypto_decrypt_cb;
    cb.hp_mask = ngtcp2_crypto_hp_mask_cb;
    cb.update_key = ngtcp2_crypto_update_key_cb;
    cb.delete_crypto_aead_ctx = ngtcp2_crypto_delete_crypto_aead_ctx_cb;
    cb.delete_crypto_cipher_ctx = ngtcp2_crypto_delete_crypto_cipher_ctx_cb;
    cb.get_path_challenge_data2 = ngtcp2_crypto_get_path_challenge_data2_cb;
    cb.version_negotiation = ngtcp2_crypto_version_negotiation_cb;
    cb.rand = rand_cb;
    cb.get_new_connection_id2 = get_new_connection_id_cb;
    cb.remove_connection_id = remove_connection_id_cb;
    cb.handshake_completed = handshake_completed_cb;
    cb.stream_open = stream_open_cb;
    cb.recv_stream_data = recv_stream_data_cb;
    cb.acked_stream_data_offset = acked_stream_data_offset_cb;
    cb.stream_close = stream_close_cb;
    cb.stream_reset = stream_reset_cb;
    cb.recv_stop_sending = recv_stop_sending_cb;
    cb.recv_datagram = recv_datagram_cb;
    return cb;
}

// --- TLS -------------------------------------------------------------------

// Replaces OpenSSL's certificate check for client connections, so that one
// with pinned certificates can accept exactly those and nothing else.
int verify_certificate_cb(X509_STORE_CTX *store_ctx, void *) {
    SSL *ssl = (SSL *)X509_STORE_CTX_get_ex_data(store_ctx, SSL_get_ex_data_X509_STORE_CTX_idx());
    ngtcp2_crypto_conn_ref *ref = ssl ? (ngtcp2_crypto_conn_ref *)SSL_get_app_data(ssl) : nullptr;
    QgConn *c = ref ? (QgConn *)ref->user_data : nullptr;
    if (c == nullptr || c->pinned.empty()) return X509_verify_cert(store_ctx);

    X509 *cert = X509_STORE_CTX_get0_cert(store_ctx);
    uint8_t digest[EVP_MAX_MD_SIZE];
    unsigned int len = 0;
    if (cert != nullptr && X509_digest(cert, EVP_sha256(), digest, &len) == 1 && len == SHA256_LEN) {
        for (size_t i = 0; i + SHA256_LEN <= c->pinned.size(); i += SHA256_LEN) {
            if (CRYPTO_memcmp(digest, c->pinned.data() + i, SHA256_LEN) == 0) return 1;
        }
    }
    X509_STORE_CTX_set_error(store_ctx, X509_V_ERR_CERT_UNTRUSTED);
    return 0;
}

// Picks the server's most preferred protocol among those the client offers.
int alpn_select_cb(SSL *, const unsigned char **out, unsigned char *outlen, const unsigned char *in,
                   unsigned int inlen, void *arg) {
    QgTls *tls = (QgTls *)arg;
    const std::vector<uint8_t> &ours = tls->alpn;
    for (size_t i = 0; i < ours.size(); i += 1 + ours[i]) {
        for (unsigned int j = 0; j < inlen; j += 1 + in[j]) {
            if (ours[i] == in[j] && j + 1 + in[j] <= inlen && memcmp(&ours[i + 1], &in[j + 1], in[j]) == 0) {
                *out = &in[j + 1];
                *outlen = in[j];
                return SSL_TLSEXT_ERR_OK;
            }
        }
    }
    return SSL_TLSEXT_ERR_ALERT_FATAL;
}

char *bio_to_string(BIO *bio) {
    char *data = nullptr;
    long len = BIO_get_mem_data(bio, &data);
    char *result = (char *)malloc((size_t)len + 1);
    if (result != nullptr) {
        memcpy(result, data, (size_t)len);
        result[len] = 0;
    }
    return result;
}

// --- Connections -----------------------------------------------------------

void init_path(QgConn *c) {
    memset(&c->local_addr, 0, sizeof(c->local_addr));
    memset(&c->remote_addr, 0, sizeof(c->remote_addr));
    c->local_addr.sin_family = NGTCP2_AF_INET;
    c->remote_addr.sin_family = NGTCP2_AF_INET;
    ((uint8_t *)&c->local_addr.sin_addr)[3] = 1;
    ((uint8_t *)&c->remote_addr.sin_addr)[3] = 2;
    c->path.local.addr = (ngtcp2_sockaddr *)&c->local_addr;
    c->path.local.addrlen = sizeof(c->local_addr);
    c->path.remote.addr = (ngtcp2_sockaddr *)&c->remote_addr;
    c->path.remote.addrlen = sizeof(c->remote_addr);
    c->path.user_data = nullptr;
}

QgConn *alloc_conn(JNIEnv *env, QgContext *context, jobject callbacks, bool server) {
    QgConn *c = new QgConn();
    c->context = context;
    c->server = server;
    c->env = env;
    c->callbacks = env->NewGlobalRef(callbacks);
    c->ref.get_conn = get_conn;
    c->ref.user_data = c;
    ngtcp2_ccerr_default(&c->last_error);
    init_path(c);
    return c;
}

void fill_settings(ngtcp2_settings *settings, ngtcp2_transport_params *params, const QgConfig &config, uint64_t ts) {
    ngtcp2_settings_default(settings);
    settings->initial_ts = ts;
    settings->handshake_timeout = config.handshake_timeout_ns;

    ngtcp2_transport_params_default(params);
    params->initial_max_stream_data_bidi_local = config.max_stream_data;
    params->initial_max_stream_data_bidi_remote = config.max_stream_data;
    params->initial_max_stream_data_uni = config.max_stream_data;
    params->initial_max_data = config.max_data;
    params->initial_max_streams_bidi = config.max_streams_bidi;
    params->initial_max_streams_uni = config.max_streams_uni;
    params->max_idle_timeout = config.idle_timeout_ns;
    params->max_datagram_frame_size = 65535;
    if (config.max_udp_payload_size != 0) params->max_udp_payload_size = config.max_udp_payload_size;
    // Each connection is tied to the one peer address it started with.
    params->disable_active_migration = 1;
}

// Creates the connection's TLS session once its ngtcp2_conn exists.
bool attach_tls(QgConn *c, QgTls *tls) {
    if (ngtcp2_crypto_ossl_ctx_new(&c->ossl, nullptr) != 0) return false;
    c->ssl = SSL_new(tls->ctx);
    if (c->ssl == nullptr) return false;
    ngtcp2_crypto_ossl_ctx_set_ssl(c->ossl, c->ssl);
    int rv = c->server ? ngtcp2_crypto_ossl_configure_server_session(c->ssl)
                       : ngtcp2_crypto_ossl_configure_client_session(c->ssl);
    if (rv != 0) return false;
    SSL_set_app_data(c->ssl, &c->ref);
    if (c->server) {
        SSL_set_accept_state(c->ssl);
    } else {
        SSL_set_connect_state(c->ssl);
    }
    ngtcp2_conn_set_tls_native_handle(c->conn, c->ossl);
    return true;
}

// Records why a call failed, for qg_conn_write_error_close to report.
int fail(QgConn *c, int rv) {
    if (rv == NGTCP2_ERR_CRYPTO) {
        ngtcp2_ccerr_set_tls_alert(&c->last_error, ngtcp2_conn_get_tls_alert(c->conn), nullptr, 0);
    } else {
        ngtcp2_ccerr_set_liberr(&c->last_error, rv, nullptr, 0);
    }
    return rv;
}

// The stream to send from next, taking turns so that none is starved.
std::map<int64_t, Stream>::iterator next_stream(QgConn *c) {
    auto start = c->streams.upper_bound(c->last_served);
    for (auto it = start; it != c->streams.end(); ++it) {
        if (it->second.wants_write()) return it;
    }
    for (auto it = c->streams.begin(); it != start; ++it) {
        if (it->second.wants_write()) return it;
    }
    return c->streams.end();
}

} // namespace

bool qg_init(JNIEnv *env) {
    if (ngtcp2_crypto_ossl_init() != 0) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), "Could not initialise the TLS library");
        return false;
    }
    jclass cls = env->FindClass("com/hirshi001/quicgdx/ngtcp2/ConnectionCallbacks");
    if (cls == nullptr) return false;
    m_handshake_completed = env->GetMethodID(cls, "onHandshakeCompleted", "()V");
    m_stream_opened = env->GetMethodID(cls, "onStreamOpened", "(J)V");
    m_stream_data = env->GetMethodID(cls, "onStreamData", "(J[BIZ)V");
    m_stream_reset = env->GetMethodID(cls, "onStreamReset", "(JJ)V");
    m_stream_stop_sending = env->GetMethodID(cls, "onStreamStopSending", "(JJ)V");
    m_stream_closed = env->GetMethodID(cls, "onStreamClosed", "(J)V");
    m_datagram = env->GetMethodID(cls, "onDatagram", "([BI)V");
    m_new_connection_id = env->GetMethodID(cls, "onNewConnectionId", "([B)V");
    m_connection_id_issued = env->GetMethodID(cls, "onConnectionIdIssued", "([B)V");
    m_connection_id_retired = env->GetMethodID(cls, "onConnectionIdRetired", "([B)V");
    return !env->ExceptionCheck();
}

// --- TLS contexts ----------------------------------------------------------

QgTls *qg_tls_client_new() {
    SSL_CTX *ctx = SSL_CTX_new(TLS_client_method());
    if (ctx == nullptr) return nullptr;
    SSL_CTX_set_min_proto_version(ctx, TLS1_3_VERSION);
    SSL_CTX_set_verify(ctx, SSL_VERIFY_PEER, nullptr);
    SSL_CTX_set_cert_verify_callback(ctx, verify_certificate_cb, nullptr);
    QgTls *tls = new QgTls();
    tls->ctx = ctx;
    return tls;
}

bool qg_tls_add_trusted(QgTls *tls, const uint8_t *der, size_t len) {
    const unsigned char *p = der;
    X509 *cert = d2i_X509(nullptr, &p, (long)len);
    if (cert == nullptr) {
        ERR_clear_error();
        return false;
    }
    int rv = X509_STORE_add_cert(SSL_CTX_get_cert_store(tls->ctx), cert);
    X509_free(cert);
    ERR_clear_error();
    return rv == 1;
}

QgTls *qg_tls_server_new(const char *cert_chain_pem, const char *private_key_pem, const uint8_t *alpn,
                         size_t alpn_len) {
    SSL_CTX *ctx = SSL_CTX_new(TLS_server_method());
    if (ctx == nullptr) return nullptr;
    QgTls *tls = new QgTls();
    tls->ctx = ctx;
    tls->alpn.assign(alpn, alpn + alpn_len);

    SSL_CTX_set_min_proto_version(ctx, TLS1_3_VERSION);
    SSL_CTX_set_options(ctx, (SSL_OP_ALL & ~SSL_OP_DONT_INSERT_EMPTY_FRAGMENTS) | SSL_OP_SINGLE_ECDH_USE |
                                 SSL_OP_CIPHER_SERVER_PREFERENCE);
    SSL_CTX_set_mode(ctx, SSL_MODE_RELEASE_BUFFERS);
    // Sessions are not resumed, so there is no use in issuing tickets.
    SSL_CTX_set_num_tickets(ctx, 0);
    SSL_CTX_set_alpn_select_cb(ctx, alpn_select_cb, tls);

    bool ok = false;
    BIO *cert_bio = BIO_new_mem_buf(cert_chain_pem, -1);
    BIO *key_bio = BIO_new_mem_buf(private_key_pem, -1);
    X509 *leaf = PEM_read_bio_X509_AUX(cert_bio, nullptr, nullptr, nullptr);
    EVP_PKEY *key = PEM_read_bio_PrivateKey(key_bio, nullptr, nullptr, nullptr);
    if (leaf != nullptr && key != nullptr && SSL_CTX_use_certificate(ctx, leaf) == 1) {
        // Any further certificates are the chain up to, but excluding, the root.
        X509 *intermediate;
        while ((intermediate = PEM_read_bio_X509(cert_bio, nullptr, nullptr, nullptr)) != nullptr) {
            if (SSL_CTX_add_extra_chain_cert(ctx, intermediate) != 1) X509_free(intermediate);
        }
        ok = SSL_CTX_use_PrivateKey(ctx, key) == 1 && SSL_CTX_check_private_key(ctx) == 1;
    }
    X509_free(leaf);
    EVP_PKEY_free(key);
    BIO_free(cert_bio);
    BIO_free(key_bio);
    ERR_clear_error();

    if (!ok) {
        qg_tls_free(tls);
        return nullptr;
    }
    return tls;
}

void qg_tls_free(QgTls *tls) {
    if (tls == nullptr) return;
    SSL_CTX_free(tls->ctx);
    delete tls;
}

char *qg_self_signed(const char *host, int days) {
    char *result = nullptr;
    EVP_PKEY *key = EVP_EC_gen("P-256");
    X509 *cert = X509_new();
    BIO *out = BIO_new(BIO_s_mem());
    do {
        if (key == nullptr || cert == nullptr || out == nullptr) break;

        uint64_t serial = 0;
        RAND_bytes((unsigned char *)&serial, sizeof(serial));
        X509_set_version(cert, X509_VERSION_3);
        ASN1_INTEGER_set_uint64(X509_get_serialNumber(cert), serial >> 1);
        // Starts a minute ago so that a peer whose clock is slightly behind
        // accepts it; the validity period is still exactly `days`.
        X509_gmtime_adj(X509_getm_notBefore(cert), -60);
        X509_gmtime_adj(X509_getm_notAfter(cert), (long)days * 86400 - 60);
        X509_set_pubkey(cert, key);

        X509_NAME *name = X509_get_subject_name(cert);
        X509_NAME_add_entry_by_txt(name, "CN", MBSTRING_UTF8, (const unsigned char *)host, -1, -1, 0);
        X509_set_issuer_name(cert, name);

        // Clients match the host against this extension, not the name above.
        ASN1_OCTET_STRING *ip = a2i_IPADDRESS(host);
        std::string san = std::string(ip != nullptr ? "IP:" : "DNS:") + host;
        ASN1_OCTET_STRING_free(ip);
        X509V3_CTX v3;
        X509V3_set_ctx_nodb(&v3);
        X509V3_set_ctx(&v3, cert, cert, nullptr, nullptr, 0);
        X509_EXTENSION *ext = X509V3_EXT_conf_nid(nullptr, &v3, NID_subject_alt_name, san.c_str());
        if (ext == nullptr) break;
        X509_add_ext(cert, ext, -1);
        X509_EXTENSION_free(ext);

        if (X509_sign(cert, key, EVP_sha256()) == 0) break;
        if (PEM_write_bio_X509(out, cert) != 1) break;
        if (PEM_write_bio_PrivateKey(out, key, nullptr, nullptr, 0, nullptr, nullptr) != 1) break;
        result = bio_to_string(out);
    } while (false);
    BIO_free(out);
    X509_free(cert);
    EVP_PKEY_free(key);
    ERR_clear_error();
    return result;
}

// --- Engine context --------------------------------------------------------

QgContext *qg_context_new(JNIEnv *env) {
    jbyteArray scratch = env->NewByteArray((jsize)SCRATCH_SIZE);
    if (scratch == nullptr) return nullptr;
    QgContext *context = new QgContext();
    context->scratch = (jbyteArray)env->NewGlobalRef(scratch);
    env->DeleteLocalRef(scratch);
    RAND_bytes(context->reset_secret, sizeof(context->reset_secret));
    return context;
}

void qg_context_free(JNIEnv *env, QgContext *context) {
    if (context == nullptr) return;
    env->DeleteGlobalRef(context->scratch);
    delete context;
}

// --- Connections -----------------------------------------------------------

QgConn *qg_conn_client_new(JNIEnv *env, QgContext *context, QgTls *tls, jobject callbacks, const char *host,
                           const char *alpn, const QgConfig &config, uint64_t ts, int *error) {
    QgConn *c = alloc_conn(env, context, callbacks, false);

    ngtcp2_cid dcid;
    ngtcp2_cid &scid = c->initial_scid;
    dcid.datalen = SCID_LEN;
    scid.datalen = SCID_LEN;
    RAND_bytes(dcid.data, (int)dcid.datalen);
    if (!new_cid(c, scid.data, scid.datalen)) {
        *error = NGTCP2_ERR_CALLBACK_FAILURE;
        qg_conn_free(env, c);
        return nullptr;
    }

    ngtcp2_settings settings;
    ngtcp2_transport_params params;
    fill_settings(&settings, &params, config, ts);
    ngtcp2_callbacks callbacks_table = make_callbacks(false);

    int rv = ngtcp2_conn_client_new(&c->conn, &dcid, &scid, &c->path, NGTCP2_PROTO_VER_V1, &callbacks_table,
                                    &settings, &params, nullptr, c);
    if (rv == 0 && !attach_tls(c, tls)) rv = NGTCP2_ERR_INTERNAL;
    size_t alpn_len = strlen(alpn);
    if (rv == 0 && (alpn_len == 0 || alpn_len > 255)) rv = NGTCP2_ERR_INVALID_ARGUMENT;
    if (rv != 0) {
        *error = rv;
        qg_conn_free(env, c);
        return nullptr;
    }

    std::vector<uint8_t> wire;
    wire.push_back((uint8_t)alpn_len);
    wire.insert(wire.end(), alpn, alpn + alpn_len);
    SSL_set_alpn_protos(c->ssl, wire.data(), (unsigned int)wire.size());

    // The certificate must be for the host being connected to. An IP address
    // is matched as one, and is not sent as the server name.
    X509_VERIFY_PARAM *verify = SSL_get0_param(c->ssl);
    if (X509_VERIFY_PARAM_set1_ip_asc(verify, host) != 1) {
        X509_VERIFY_PARAM_set1_host(verify, host, 0);
        SSL_set_tlsext_host_name(c->ssl, host);
    }
    ERR_clear_error();
    return c;
}

QgConn *qg_conn_server_new(JNIEnv *env, QgContext *context, QgTls *tls, jobject callbacks, const uint8_t *packet,
                           size_t len, const QgConfig &config, uint64_t ts, int *error) {
    ngtcp2_pkt_hd hd;
    int rv = ngtcp2_accept(&hd, packet, len);
    if (rv != 0) {
        *error = rv;
        return nullptr;
    }

    QgConn *c = alloc_conn(env, context, callbacks, true);

    ngtcp2_cid &scid = c->initial_scid;
    scid.datalen = SCID_LEN;
    if (!new_cid(c, scid.data, scid.datalen)) {
        *error = NGTCP2_ERR_CALLBACK_FAILURE;
        qg_conn_free(env, c);
        return nullptr;
    }

    ngtcp2_settings settings;
    ngtcp2_transport_params params;
    fill_settings(&settings, &params, config, ts);
    params.original_dcid = hd.dcid;
    params.original_dcid_present = 1;
    ngtcp2_callbacks callbacks_table = make_callbacks(true);

    rv = ngtcp2_conn_server_new(&c->conn, &hd.scid, &scid, &c->path, hd.version, &callbacks_table, &settings,
                                &params, nullptr, c);
    if (rv == 0 && !attach_tls(c, tls)) rv = NGTCP2_ERR_INTERNAL;
    if (rv != 0) {
        *error = rv;
        qg_conn_free(env, c);
        return nullptr;
    }
    return c;
}

void qg_conn_free(JNIEnv *env, QgConn *c) {
    if (c == nullptr) return;
    if (c->conn != nullptr) ngtcp2_conn_del(c->conn);
    if (c->ssl != nullptr) {
        SSL_set_app_data(c->ssl, nullptr);
        SSL_free(c->ssl);
    }
    if (c->ossl != nullptr) ngtcp2_crypto_ossl_ctx_del(c->ossl);
    env->DeleteGlobalRef(c->callbacks);
    delete c;
}

void qg_conn_pin_certificates(QgConn *c, const uint8_t *hashes, size_t count) {
    c->pinned.assign(hashes, hashes + count * SHA256_LEN);
}

size_t qg_conn_initial_scid(QgConn *c, uint8_t *dest) {
    memcpy(dest, c->initial_scid.data, c->initial_scid.datalen);
    return c->initial_scid.datalen;
}

int qg_conn_read(JNIEnv *env, QgConn *c, const uint8_t *packet, size_t len, uint64_t ts) {
    c->env = env;
    // Anything received may have raised a flow control limit.
    for (auto &entry : c->streams) entry.second.blocked = false;

    ngtcp2_pkt_info pi;
    memset(&pi, 0, sizeof(pi));
    int rv = ngtcp2_conn_read_pkt(c->conn, &c->path, &pi, packet, len, ts);
    if (rv != 0 && rv != NGTCP2_ERR_DRAINING && rv != NGTCP2_ERR_DROP_CONN) return fail(c, rv);
    return rv;
}

int qg_conn_ready_streams(QgConn *c, int64_t *dest, int64_t *unsent, size_t cap) {
    // With congestion control letting nothing more out, there is nothing to
    // decide the order of, and the scan and the question would be wasted.
    if (ngtcp2_conn_get_cwnd_left2(c->conn) == 0) return 0;
    // In the order they would be served, so that when there are more than fit,
    // which are left out changes from one call to the next.
    size_t count = 0;
    auto start = c->streams.upper_bound(c->last_served);
    for (auto it = start; it != c->streams.end() && count < cap; ++it) {
        if (!it->second.wants_write()) continue;
        unsent[count] = (int64_t)(it->second.written - it->second.sent);
        dest[count++] = it->first;
    }
    for (auto it = c->streams.begin(); it != start && count < cap; ++it) {
        if (!it->second.wants_write()) continue;
        unsent[count] = (int64_t)(it->second.written - it->second.sent);
        dest[count++] = it->first;
    }
    return (int)count | (c->datagrams.empty() ? 0 : QG_READY_DATAGRAM);
}

void qg_conn_set_send_plan(QgConn *c, const int64_t *streams, const int32_t *limits, size_t count, bool hold) {
    c->plan_hold = hold;
    c->plan_count = std::min(count, (size_t)QG_MAX_SEND_PLAN);
    for (size_t i = 0; i < c->plan_count; i++) {
        c->plan_streams[i] = streams[i];
        c->plan_limits[i] = limits[i] > 0 ? (size_t)limits[i] : 0;
    }
}

int qg_conn_write(JNIEnv *env, QgConn *c, uint8_t *dest, size_t cap, uint64_t ts) {
    c->env = env;
    ngtcp2_path_storage ps;
    ngtcp2_path_storage_zero(&ps);
    ngtcp2_pkt_info pi;

    // The application's plan for this packet, if it made one: streams to take
    // from, in order, and how much from each at most. It is good for this one
    // packet only.
    int64_t plan_streams[QG_MAX_SEND_PLAN];
    size_t plan_limits[QG_MAX_SEND_PLAN];
    size_t plan_count = c->plan_count, plan_at = 0;
    for (size_t i = 0; i < plan_count; i++) {
        plan_streams[i] = c->plan_streams[i];
        plan_limits[i] = c->plan_limits[i];
    }
    c->plan_count = 0;
    // Whether the plan is all of the application's that this packet may hold.
    // What the connection itself has to say, such as acknowledgements, is not
    // the application's to keep back, and goes regardless.
    bool hold = c->plan_hold;
    c->plan_hold = false;
    size_t limit = 0;
    // The next stream of the plan that still has something to send.
    auto next_planned = [&]() {
        while (plan_at < plan_count) {
            auto it = c->streams.find(plan_streams[plan_at]);
            limit = plan_limits[plan_at++];
            if (it != c->streams.end() && it->second.wants_write()) return it;
        }
        limit = 0;
        return c->streams.end();
    };
    // After the plan, the other streams' turns. Those in the plan have had
    // what the application wanted them to have of this packet.
    auto next_unplanned = [&]() {
        auto planned = [&](int64_t id) {
            for (size_t i = 0; i < plan_count; i++) {
                if (plan_streams[i] == id) return true;
            }
            return false;
        };
        auto start = c->streams.upper_bound(c->last_served);
        for (auto it = start; it != c->streams.end(); ++it) {
            if (it->second.wants_write() && !planned(it->first)) return it;
        }
        for (auto it = c->streams.begin(); it != start; ++it) {
            if (it->second.wants_write() && !planned(it->first)) return it;
        }
        return c->streams.end();
    };

    // A plan that names a stream with something to send begins the packet with
    // it. Otherwise datagrams do.
    auto first = next_planned();
    size_t first_limit = limit;

    // Datagrams go first: they are only worth sending while they are fresh.
    // As many as fit share a packet, and stream data takes the room they leave.
    while (!hold && first == c->streams.end() && !c->datagrams.empty()) {
        std::vector<uint8_t> &datagram = c->datagrams.front();
        ngtcp2_vec vec = {datagram.data(), datagram.size()};
        int accepted = 0;
        ngtcp2_ssize n = ngtcp2_conn_writev_datagram(c->conn, &ps.path, &pi, dest, cap, &accepted,
                                                     NGTCP2_WRITE_DATAGRAM_FLAG_MORE, 0, &vec, 1, ts);
        if (n == NGTCP2_ERR_INVALID_ARGUMENT || n == NGTCP2_ERR_INVALID_STATE) {
            // Too long for the peer or the path, or datagrams are not allowed.
            c->datagrams.pop_front();
            continue;
        }
        if (n == NGTCP2_ERR_WRITE_MORE) {
            // It is in, and the packet has room for more: the next datagram,
            // or when there are no more, whatever streams have to send.
            c->datagrams.pop_front();
            continue;
        }
        if (n < 0) return fail(c, (int)n);
        if (accepted) c->datagrams.pop_front();
        if (n > 0) {
            ngtcp2_conn_update_pkt_tx_time(c->conn, ts);
            return (int)n;
        }
        // Nothing could be written at all: the connection is waiting on
        // congestion control or the handshake, which holds streams up too.
        return 0;
    }

    // Stream data from as many streams as fit goes into one packet. ngtcp2
    // reports NGTCP2_ERR_WRITE_MORE while there is room for another stream.
    for (;;) {
        auto it = first;
        if (it != c->streams.end()) {
            limit = first_limit;
            first = c->streams.end();
        } else {
            it = next_planned();
            if (it == c->streams.end() && !hold) it = plan_count == 0 ? next_stream(c) : next_unplanned();
        }
        int64_t stream_id = -1;
        uint32_t flags = NGTCP2_WRITE_STREAM_FLAG_NONE;
        ngtcp2_vec vec = {nullptr, 0};
        size_t veccnt = 0;
        Stream *s = nullptr;
        bool sending_fin = false;
        if (it != c->streams.end()) {
            s = &it->second;
            stream_id = it->first;
            flags |= NGTCP2_WRITE_STREAM_FLAG_MORE;
            if (s->sent < s->written) {
                size_t index = (size_t)((s->sent - s->base) / Chunk::CAPACITY);
                size_t offset = (size_t)((s->sent - s->base) % Chunk::CAPACITY);
                Chunk &chunk = *s->chunks[index];
                vec.base = chunk.data + offset;
                vec.len = chunk.len - offset;
                if (limit > 0 && vec.len > limit) vec.len = limit;
                veccnt = 1;
            }
            sending_fin = s->fin && s->sent + vec.len == s->written;
            if (sending_fin) flags |= NGTCP2_WRITE_STREAM_FLAG_FIN;
        }

        ngtcp2_ssize datalen = -1;
        ngtcp2_ssize n = ngtcp2_conn_writev_stream(c->conn, &ps.path, &pi, dest, cap, &datalen, flags, stream_id,
                                                   &vec, veccnt, ts);
        if (s != nullptr) {
            c->last_served = stream_id;
            if (datalen >= 0) {
                s->sent += (uint64_t)datalen;
                if (sending_fin && (size_t)datalen == vec.len) s->fin_sent = true;
            }
        }
        if (n < 0) {
            switch (n) {
            case NGTCP2_ERR_WRITE_MORE:
                continue;
            case NGTCP2_ERR_STREAM_DATA_BLOCKED:
                s->blocked = true;
                continue;
            case NGTCP2_ERR_STREAM_SHUT_WR:
                s->shut = true;
                continue;
            case NGTCP2_ERR_STREAM_NOT_FOUND:
                c->streams.erase(stream_id);
                continue;
            default:
                return fail(c, (int)n);
            }
        }
        if (n > 0) {
            ngtcp2_conn_update_pkt_tx_time(c->conn, ts);
            return (int)n;
        }
        // Nothing can be sent for now: congestion control or pacing is holding
        // the connection back. Whatever is pending is offered again next time.
        return 0;
    }
}

uint64_t qg_conn_expiry(QgConn *c) { return ngtcp2_conn_get_expiry(c->conn); }

int qg_conn_handle_expiry(JNIEnv *env, QgConn *c, uint64_t ts) {
    c->env = env;
    int rv = ngtcp2_conn_handle_expiry(c->conn, ts);
    if (rv != 0 && rv != NGTCP2_ERR_IDLE_CLOSE && rv != NGTCP2_ERR_HANDSHAKE_TIMEOUT) return fail(c, rv);
    return rv;
}

bool qg_conn_handshake_completed(QgConn *c) { return ngtcp2_conn_get_handshake_completed(c->conn) != 0; }

bool qg_conn_alpn(QgConn *c, char *out) {
    const unsigned char *alpn = nullptr;
    unsigned int len = 0;
    SSL_get0_alpn_selected(c->ssl, &alpn, &len);
    if (alpn == nullptr || len == 0 || len > 255) return false;
    for (unsigned int i = 0; i < len; i++) {
        // The peer had a hand in choosing these bytes; only pass on what is safe to show.
        out[i] = (alpn[i] >= 0x20 && alpn[i] < 0x7f) ? (char)alpn[i] : '?';
    }
    out[len] = 0;
    return true;
}

// Switches a client to another of the Connection IDs its server has issued, retiring the one in use. ngtcp2 does this
// only as part of moving to a new local address, and only if the server allows that, so the connection is given a local
// address that differs in name alone, and the server's wish is set aside while it is done. A client is free to change
// IDs like this, and one that means harm can do it whatever the server says: this exists so that servers can be tested
// against it.
int qg_conn_rotate_dcid(QgConn *c, uint64_t ts) {
    if (ngtcp2_conn_is_server(c->conn)) return NGTCP2_ERR_INVALID_STATE;
    ngtcp2_transport_params *remote = (ngtcp2_transport_params *)ngtcp2_conn_get_remote_transport_params(c->conn);
    if (remote == nullptr) return NGTCP2_ERR_INVALID_STATE;
    uint8_t disabled = remote->disable_active_migration;
    remote->disable_active_migration = 0;
    uint16_t port = c->local_addr.sin_port;
    c->local_addr.sin_port = (uint16_t)(port + 1);
    int rv = ngtcp2_conn_initiate_immediate_migration(c->conn, &c->path, ts);
    remote->disable_active_migration = disabled;
    if (rv != 0) c->local_addr.sin_port = port;
    return rv;
}

jlong qg_conn_open_stream(QgConn *c, bool bidirectional) {
    int64_t stream_id;
    int rv = bidirectional ? ngtcp2_conn_open_bidi_stream(c->conn, &stream_id, nullptr)
                           : ngtcp2_conn_open_uni_stream(c->conn, &stream_id, nullptr);
    if (rv != 0) return rv;
    c->streams[stream_id];
    return stream_id;
}

int qg_conn_stream_write(QgConn *c, int64_t stream_id, const uint8_t *data, size_t len) {
    auto it = c->streams.find(stream_id);
    if (it == c->streams.end()) return NGTCP2_ERR_STREAM_NOT_FOUND;
    Stream &s = it->second;
    if (s.fin || s.shut) return NGTCP2_ERR_STREAM_SHUT_WR;
    while (len > 0) {
        if (s.chunks.empty() || s.chunks.back()->len == Chunk::CAPACITY) {
            s.chunks.push_back(std::unique_ptr<Chunk>(new Chunk()));
        }
        Chunk &chunk = *s.chunks.back();
        size_t n = Chunk::CAPACITY - chunk.len;
        if (n > len) n = len;
        memcpy(chunk.data + chunk.len, data, n);
        chunk.len += n;
        s.written += n;
        data += n;
        len -= n;
    }
    return 0;
}

int qg_conn_stream_finish(QgConn *c, int64_t stream_id) {
    auto it = c->streams.find(stream_id);
    if (it == c->streams.end()) return NGTCP2_ERR_STREAM_NOT_FOUND;
    it->second.fin = true;
    return 0;
}

int qg_conn_stream_reset(QgConn *c, int64_t stream_id, uint64_t error_code) {
    auto it = c->streams.find(stream_id);
    if (it != c->streams.end()) it->second.shut = true;
    return ngtcp2_conn_shutdown_stream_write(c->conn, 0, stream_id, error_code);
}

int qg_conn_stream_stop_reading(QgConn *c, int64_t stream_id, uint64_t error_code) {
    return ngtcp2_conn_shutdown_stream_read(c->conn, 0, stream_id, error_code);
}

jlong qg_conn_stream_buffered(QgConn *c, int64_t stream_id) {
    auto it = c->streams.find(stream_id);
    if (it == c->streams.end()) return 0;
    return (jlong)(it->second.written - it->second.sent);
}

int qg_conn_max_datagram_size(QgConn *c) {
    const ngtcp2_transport_params *remote = ngtcp2_conn_get_remote_transport_params(c->conn);
    if (remote == nullptr || remote->max_datagram_frame_size == 0) return 0;
    // What is left of a packet after its header (1 byte of flags, the peer's
    // Connection ID, up to 4 bytes of packet number), the frame's own type and
    // length (up to 3 bytes), and the 16 byte authentication tag.
    const size_t overhead = 1 + NGTCP2_MAX_CIDLEN + 4 + 3 + 16;
    size_t by_path = ngtcp2_conn_get_path_max_tx_udp_payload_size(c->conn);
    by_path = by_path > overhead ? by_path - overhead : 0;
    size_t by_peer = remote->max_datagram_frame_size > 3 ? (size_t)(remote->max_datagram_frame_size - 3) : 0;
    return (int)(by_path < by_peer ? by_path : by_peer);
}

bool qg_conn_send_datagram(QgConn *c, const uint8_t *data, size_t len) {
    if (len > (size_t)qg_conn_max_datagram_size(c)) return false;
    if (c->datagrams.size() >= MAX_QUEUED_DATAGRAMS) return false;
    c->datagrams.emplace_back(data, data + len);
    return true;
}

int qg_conn_write_app_close(QgConn *c, uint8_t *dest, size_t cap, uint64_t error_code, const char *reason,
                            uint64_t ts) {
    ngtcp2_ccerr ccerr;
    ngtcp2_ccerr_set_application_error(&ccerr, error_code, (const uint8_t *)reason, strlen(reason));
    ngtcp2_path_storage ps;
    ngtcp2_path_storage_zero(&ps);
    ngtcp2_pkt_info pi;
    ngtcp2_ssize n = ngtcp2_conn_write_connection_close(c->conn, &ps.path, &pi, dest, cap, &ccerr, ts);
    return n < 0 ? 0 : (int)n;
}

int qg_conn_write_error_close(QgConn *c, uint8_t *dest, size_t cap, uint64_t ts) {
    ngtcp2_path_storage ps;
    ngtcp2_path_storage_zero(&ps);
    ngtcp2_pkt_info pi;
    ngtcp2_ssize n = ngtcp2_conn_write_connection_close(c->conn, &ps.path, &pi, dest, cap, &c->last_error, ts);
    return n < 0 ? 0 : (int)n;
}

void qg_conn_peer_close(QgConn *c, bool *application, uint64_t *error_code) {
    const ngtcp2_ccerr *ccerr = ngtcp2_conn_get_ccerr(c->conn);
    *application = ccerr->type == NGTCP2_CCERR_TYPE_APPLICATION;
    *error_code = ccerr->error_code;
}

char *qg_conn_peer_close_reason(QgConn *c) {
    const ngtcp2_ccerr *ccerr = ngtcp2_conn_get_ccerr(c->conn);
    char *result = (char *)malloc(ccerr->reasonlen + 1);
    if (result == nullptr) return nullptr;
    for (size_t i = 0; i < ccerr->reasonlen; i++) {
        // The peer chose these bytes; only pass on what is safe to show.
        uint8_t b = ccerr->reason[i];
        result[i] = (b >= 0x20 && b < 0x7f) ? (char)b : '?';
    }
    result[ccerr->reasonlen] = 0;
    return result;
}
