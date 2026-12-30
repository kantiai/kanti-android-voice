/* SPDX-License-Identifier: Apache-2.0
 * Layout 1. Only coefficients come from a file. Every address and shape
 * belongs to the compiled network. See docs/FORMAT.md. */
#if defined(KT_TABLES) || KT_RAM != 237904 || KT_DP != 128 || KT_DA != 128 || KT_DD != 160 || KT_CTX != 3
#error KT_LOAD needs the layout 1 weights and writable tables
#endif
#include <float.h>
typedef char kt_binary32[(sizeof(float) == 4 && FLT_RADIX == 2 && FLT_MANT_DIG == 24) ? 1 : -1];
enum { KTV_SIZE = 238424, KTV_PARAMS = 110 };
static struct {
    float values[KTV_PARAMS];
    kt_stack stack[3];
    kt_pass pass[15];
    kt_lin layer[16];
} voice;

/* One mapping for export, reset and installation. Start from trusted
 * descriptors every time, including which layers have biases. */
static void voice_defaults(void) {
    const float initial[] = {KT_GAIN, kt_bss, kt_emb_ss, kt_mHs, kt_mNs, kt_pas, kt_pbs};
    const kt_stack *src[] = {&kt_enc, &kt_a, &kt_d};
    const kt_lin *layers[] = {kt_enc_up, kt_enc_up+1, kt_enc_dn, kt_enc_dn+1,
        kt_a_up, kt_a_dn, kt_d_up, kt_d_dn, &kt_dur, &kt_fin, &kt_pit, &kt_cin,
        &kt_out, &kt_BH, &kt_BN, &kt_BP};
    memcpy(voice.values, initial, sizeof initial);
    memcpy(voice.values+7, kt_cxs, 6 * sizeof(float));
    int at = 0;
    for (int i = 0; i < 3; i++) {
        kt_stack *s = voice.stack + i;
        *s = *src[i];
        s->up = voice.layer + (i ? 2*i+2 : 0);
        s->dn = s->up + (i ? 1 : 2);
        s->p = voice.pass + at;
        voice.values[13+i] = s->gs;
        for (int j = 0; j < s->n; j++, at++) {
            kt_pass *p = voice.pass + at;
            *p = src[i]->p[j];
            float *v = voice.values + 16 + 4*at;
            v[0] = p->dss; v[1] = p->gs; v[2] = p->bs; v[3] = p->rs;
        }
    }
    for (int i = 0; i < 16; i++) {
        voice.layer[i] = *layers[i];
        voice.values[76+2*i] = layers[i]->ss;
        voice.values[77+2*i] = layers[i]->bs;
    }
    voice.values[108] = 200.0f;
    voice.values[109] = 7;
}

static uint32_t kt_le(const uint8_t *p) {
    return p[0] | (uint32_t)p[1]<<8 | (uint32_t)p[2]<<16 | (uint32_t)p[3]<<24;
}
static int lower_letter(int c) { return c >= 'a' && c <= 'z'; }
static int upper_letter(int c) { return c >= 'A' && c <= 'Z'; }
static int padded(const uint8_t *s, int i, int end) {
    if (i >= end) return 0;
    while (i < end) if (s[i++]) return 0;
    return 1;
}
static int kt_header(const uint8_t *b) {
    if (memcmp(b, "KTV1\1\0\1\0", 8) || !lower_letter(b[8]) ||
        !kt_le(b+40) || kt_le(b+40) > INT32_MAX ||
        !lower_letter(b[44]) || !lower_letter(b[45]) ||
        kt_le(b+60) != 80 || kt_le(b+64) != 440 ||
        kt_le(b+68) != KT_RAM || kt_le(b+72) != KTV_SIZE) return 0;
    int i = 9;
    while (i < 40 && (lower_letter(b[i]) || (b[i] >= '0' && b[i] <= '9') || b[i] == '-')) i++;
    if (!padded(b, i, 40)) return 0;
    return padded(b, b[46] == '-' && upper_letter(b[47]) && upper_letter(b[48]) ? 49 : 46, 60);
}
static uint32_t kt_crc(const uint8_t *b) {
    uint32_t c = UINT32_MAX;
    for (int i = 0; i < KTV_SIZE; i++) {
        if (i < 76 || i >= 80) c ^= b[i];
        for (int j = 0; j < 8; j++) c = (c >> 1) ^ ((0u - (c & 1)) & 0xedb88320u);
    }
    return ~c;
}
int kt_load(const void *data, size_t n) {
    const uint8_t *b = data;
    if (!b && !n) {
        kt_init();
        voice_defaults();
        unpack_all();
        return 0;
    }
    if (!b || n != KTV_SIZE || !kt_header(b)) return -1;
    float v[KTV_PARAMS];
    for (int i = 0; i < KTV_PARAMS; i++) {
        uint32_t bits = kt_le(b + 80 + 4*i);
        memcpy(v+i, &bits, 4);
        if (i == 109) {
            if (!(v[i] >= 0 && v[i] <= 32) || (int)v[i] != v[i]) return -2;
        } else if (i == 108) {
            if (!(v[i] >= 40 && v[i] <= 500)) return -2;
        } else if (i == 81 || i == 83 || i == 87 || i == 91 || i == 103 || i == 105 || i == 107) {
            if (bits) return -2; /* no bias storage */
        } else if (!(v[i] >= FLT_MIN && v[i] <= 8)) return -2;
    }
    if (kt_crc(b) != kt_le(b+76)) return -3;
    kt_init();
    memcpy(voice.values, v, sizeof v);
    for (int i = 0; i < 3; i++) voice.stack[i].gs = v[13+i];
    for (int i = 0; i < 15; i++) {
        kt_pass *p = voice.pass+i;
        const float *f = v+16+4*i;
        p->dss = f[0]; p->gs = f[1]; p->bs = f[2]; p->rs = f[3];
    }
    for (int i = 0; i < 16; i++) {
        voice.layer[i].ss = v[76+2*i];
        voice.layer[i].bs = v[77+2*i];
    }
    memcpy(kt_ram, b+520, KT_RAM);
    memset(kt_ram+KT_RAM, 0, 32);
    return 0;
}

#undef KT_GAIN
#undef kt_bss
#undef kt_emb_ss
#undef kt_mHs
#undef kt_mNs
#undef kt_pas
#undef kt_pbs
#define KT_GAIN voice.values[0]
#define kt_bss voice.values[1]
#define kt_emb_ss voice.values[2]
#define kt_mHs voice.values[3]
#define kt_mNs voice.values[4]
#define kt_pas voice.values[5]
#define kt_pbs voice.values[6]
#define kt_cxs (voice.values+7)
#define kt_enc voice.stack[0]
#define kt_a voice.stack[1]
#define kt_d voice.stack[2]
#define kt_dur voice.layer[8]
#define kt_fin voice.layer[9]
#define kt_pit voice.layer[10]
#define kt_cin voice.layer[11]
#define kt_out voice.layer[12]
#define kt_BH voice.layer[13]
#define kt_BN voice.layer[14]
#define kt_BP voice.layer[15]
#define KT_PITCH voice.values[108]
#define KT_REST ((int)voice.values[109])
