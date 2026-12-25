/*
 * bgswap: copy an APK (zip) with some STORED PNG or WebP entries replaced.
 *
 *   usage: bgswap in.apk out.apk entry=file [entry=file ...]
 *          bgswap -x in.apk entry=file [entry=file ...]   save entries to files
 *
 * Safety rules (nothing is written unless all hold):
 *   - the input is a plain zip (no zip64) holding AndroidManifest.xml,
 *     resources.arsc and META-INF/MANIFEST.MF;
 *   - every named entry exists, is STORED and is a PNG or WebP image;
 *   - every replacement has the entry's width and height, and is a PNG for a PNG
 *     entry or a WebP (any kind) for a WebP entry.
 * Every other record (local header, data, descriptor) is copied byte for byte,
 * so the signature files and resources stay as they were. Replaced data is
 * written STORED and 4-byte aligned; zero bytes after each replaced record keep
 * every later record at its original alignment.
 *
 * Exit: 0 written, 10 input already holds these exact images (nothing written),
 *       1 refused (reason on the last line), 2 usage.
 *
 * -x reads instead of writes: it saves each named entry's bytes to the file after
 * the "=", so the firmware's own backgrounds can be kept before any are replaced.
 * The same rules decide what may be read: STORED PNG or WebP out of a signed APK.
 * No output file is created unless every entry can be read. Exit 0 saved, 1 refused.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define MAXREPL 16

#ifdef __ANDROID__
/* Static Bionic (NDK r27, ARM) refuses an executable whose TLS segment is aligned
 * below 32 bytes; this otherwise unused variable raises the segment's alignment. */
__thread volatile char bgswap_tls_align[1] __attribute__((aligned(64)));
#endif

typedef struct {
    const char *name;
    const char *path;
    uint8_t *data;
    size_t size;
    int found;
} repl_t;

typedef struct {
    uint32_t cd_off;      /* offset of this record in the central directory */
    uint32_t cd_len;
    uint32_t local_off;
    uint32_t new_off;
    int repl;             /* index into repl[], or -1 */
} entry_t;

static void fail(int rc, const char *msg, const char *arg) __attribute__((noreturn));
static void fail(int rc, const char *msg, const char *arg) {
    if (arg) fprintf(stdout, "bgswap: %s: %s\n", msg, arg);
    else fprintf(stdout, "bgswap: %s\n", msg);
    exit(rc);
}

static uint32_t g16(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8; }
static uint32_t g32(const uint8_t *p) {
    return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}
static void p16(uint8_t *p, uint32_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void p32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}

static uint32_t crc32_of(const uint8_t *b, size_t n) {
    static uint32_t tab[256];
    uint32_t c = 0xffffffffu;
    size_t i;
    if (!tab[1]) {
        for (i = 0; i < 256; i++) {
            uint32_t x = (uint32_t)i;
            int k;
            for (k = 0; k < 8; k++) x = (x & 1) ? 0xedb88320u ^ (x >> 1) : x >> 1;
            tab[i] = x;
        }
    }
    for (i = 0; i < n; i++) c = tab[(c ^ b[i]) & 0xff] ^ (c >> 8);
    return c ^ 0xffffffffu;
}

static uint8_t *slurp(const char *path, size_t *n) {
    FILE *f = fopen(path, "rb");
    uint8_t *b;
    long sz = 0;
    if (!f) fail(1, "cannot read", path);
    if (fseek(f, 0, SEEK_END) || (sz = ftell(f)) < 0 || fseek(f, 0, SEEK_SET)) fail(1, "cannot size", path);
    b = malloc((size_t)sz + 1);
    if (!b) fail(1, "out of memory reading", path);
    if (sz && fread(b, 1, (size_t)sz, f) != (size_t)sz) fail(1, "short read", path);
    fclose(f);
    *n = (size_t)sz;
    return b;
}

/* Image format and size. Returns 0 if unknown, else a format id:
 *   1 PNG, 2 WebP lossy (VP8), 3 WebP lossless (VP8L), 4 WebP extended (VP8X). */
static const char *const fmt_name[] = {"unknown", "PNG", "WebP lossy", "WebP lossless", "WebP extended"};
static int image_size(const uint8_t *b, size_t n, uint32_t *w, uint32_t *h) {
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    if (n >= 24 && !memcmp(b, sig, 8) && !memcmp(b + 12, "IHDR", 4)) {
        *w = (uint32_t)b[16] << 24 | (uint32_t)b[17] << 16 | (uint32_t)b[18] << 8 | b[19];
        *h = (uint32_t)b[20] << 24 | (uint32_t)b[21] << 16 | (uint32_t)b[22] << 8 | b[23];
        return 1;
    }
    if (n < 30 || memcmp(b, "RIFF", 4) || memcmp(b + 8, "WEBP", 4) || g32(b + 4) + 8 != n) return 0;
    if (!memcmp(b + 12, "VP8 ", 4)) {           /* key frame start code 9d 01 2a */
        if (b[23] != 0x9d || b[24] != 0x01 || b[25] != 0x2a) return 0;
        *w = g16(b + 26) & 0x3fff;
        *h = g16(b + 28) & 0x3fff;
        return 2;
    }
    if (!memcmp(b + 12, "VP8L", 4)) {           /* signature 0x2f, then 14-bit w-1, h-1 */
        uint32_t v = g32(b + 21);
        if (b[20] != 0x2f) return 0;
        *w = (v & 0x3fff) + 1;
        *h = ((v >> 14) & 0x3fff) + 1;
        return 3;
    }
    if (!memcmp(b + 12, "VP8X", 4)) {           /* 24-bit canvas w-1, h-1 */
        *w = ((uint32_t)b[24] | (uint32_t)b[25] << 8 | (uint32_t)b[26] << 16) + 1;
        *h = ((uint32_t)b[27] | (uint32_t)b[28] << 8 | (uint32_t)b[29] << 16) + 1;
        return 4;
    }
    return 0;
}

static int cmp_local(const void *a, const void *b) {
    const entry_t *x = a, *y = b;
    return x->local_off < y->local_off ? -1 : x->local_off > y->local_off;
}

static FILE *out;
static uint32_t opos;
static void wr(const void *p, size_t n) {
    if (n && fwrite(p, 1, n, out) != n) fail(1, "write failed (disk full?)", NULL);
    opos += (uint32_t)n;
}
static void zeros(size_t n) {
    static const uint8_t z[8];
    while (n) { size_t k = n > 8 ? 8 : n; wr(z, k); n -= k; }
}

/* -x: save named entries to files. Reads the whole archive first and writes nothing
 * until every entry has been found and checked, so a refusal leaves no half file. */
static int do_extract(const char *apk, char **args, size_t nargs) {
    repl_t want[MAXREPL];
    size_t zn, i, j;
    uint8_t *z;
    uint32_t eocd = 0, cd_off, cd_size, n_ent, pos;
    int has_manifest = 0, has_arsc = 0, has_mf = 0;

    if (nargs == 0 || nargs > MAXREPL) fail(2, "give 1 to 16 entry=file arguments", NULL);
    for (i = 0; i < nargs; i++) {
        char *eq = strchr(args[i], '=');
        if (!eq || eq == args[i] || !eq[1]) fail(2, "bad argument", args[i]);
        *eq = 0;
        want[i].name = args[i];
        want[i].path = eq + 1;
        want[i].data = NULL;
        want[i].size = 0;
        want[i].found = 0;
    }

    z = slurp(apk, &zn);
    if (zn < 22) fail(1, "input is not a zip", apk);
    for (i = zn - 22; ; i--) {
        if (g32(z + i) == 0x06054b50u) { eocd = (uint32_t)i; break; }
        if (i == 0 || zn - i > 65557) fail(1, "no end of central directory; not a zip", apk);
    }
    n_ent = g16(z + eocd + 10);
    cd_size = g32(z + eocd + 12);
    cd_off = g32(z + eocd + 16);
    if (n_ent == 0xffff || cd_off == 0xffffffffu || (uint64_t)cd_off + cd_size > eocd)
        fail(1, "zip64 or damaged zip", apk);

    for (i = 0, pos = cd_off; i < n_ent; i++) {
        const uint8_t *c = z + pos;
        uint32_t nl, xl, cl, meth, csz, usz, lo;
        const char *nm;
        if (pos + 46 > cd_off + cd_size || g32(c) != 0x02014b50u) fail(1, "damaged central directory", NULL);
        meth = g16(c + 10); csz = g32(c + 20); usz = g32(c + 24);
        nl = g16(c + 28); xl = g16(c + 30); cl = g16(c + 32); lo = g32(c + 42);
        nm = (const char *)c + 46;
        if (lo + 30 > cd_off || g32(z + lo) != 0x04034b50u) fail(1, "damaged local header", NULL);
        if (nl == 19 && !memcmp(nm, "AndroidManifest.xml", 19)) has_manifest = 1;
        if (nl == 14 && !memcmp(nm, "resources.arsc", 14)) has_arsc = 1;
        if (nl == 20 && !memcmp(nm, "META-INF/MANIFEST.MF", 20)) has_mf = 1;
        for (j = 0; j < nargs; j++) {
            if (strlen(want[j].name) == nl && !memcmp(nm, want[j].name, nl)) {
                const uint8_t *lh = z + lo;
                const uint8_t *data = lh + 30 + g16(lh + 26) + g16(lh + 28);
                uint32_t w, h;
                if (want[j].found) fail(1, "entry appears twice", want[j].name);
                if (meth != 0 || csz != usz) fail(1, "entry is not STORED; this firmware is not supported", want[j].name);
                if ((size_t)(data - z) + usz > cd_off) fail(1, "entry data runs past the archive", want[j].name);
                if (!image_size(data, usz, &w, &h)) fail(1, "entry is not a PNG or WebP image", want[j].name);
                want[j].data = (uint8_t *)data;
                want[j].size = usz;
                want[j].found = 1;
            }
        }
        pos += 46 + nl + xl + cl;
    }
    if (!has_manifest || !has_arsc || !has_mf) fail(1, "input is not a signed APK", apk);
    for (j = 0; j < nargs; j++)
        if (!want[j].found) fail(1, "this apk has no entry", want[j].name);

    /* Every entry checked out: now the files may be written. */
    for (j = 0; j < nargs; j++) {
        FILE *f = fopen(want[j].path, "wb");
        if (!f) fail(1, "cannot create", want[j].path);
        if (want[j].size && fwrite(want[j].data, 1, want[j].size, f) != want[j].size) {
            fclose(f);
            remove(want[j].path);
            fail(1, "write failed (disk full?)", want[j].path);
        }
        if (fflush(f) || fclose(f)) { remove(want[j].path); fail(1, "write failed (disk full?)", want[j].path); }
    }
    printf("bgswap: %lu background(s) saved\n", (unsigned long)nargs);
    return 0;
}

int main(int argc, char **argv) {
    repl_t repl[MAXREPL];
    size_t nrepl = 0, zn, i, j;
    uint8_t *z;
    uint32_t eocd = 0, cd_off, cd_size, n_ent, pos, same = 0;
    entry_t *ents;
    int has_manifest = 0, has_arsc = 0, has_mf = 0;

#ifdef __ANDROID__
    bgswap_tls_align[0] = 0;  /* keep the alignment variable in the binary */
#endif
    if (argc >= 4 && !strcmp(argv[1], "-x"))
        return do_extract(argv[2], argv + 3, (size_t)argc - 3);
    if (argc < 4) {
        fprintf(stderr, "usage: bgswap in.apk out.apk entry=file [entry=file ...]\n"
                        "       bgswap -x in.apk entry=file [entry=file ...]\n");
        return 2;
    }
    for (i = 3; i < (size_t)argc; i++) {
        char *eq = strchr(argv[i], '=');
        if (!eq || eq == argv[i] || !eq[1] || nrepl == MAXREPL) fail(2, "bad argument", argv[i]);
        *eq = 0;
        repl[nrepl].name = argv[i];
        repl[nrepl].path = eq + 1;
        repl[nrepl].data = slurp(eq + 1, &repl[nrepl].size);
        repl[nrepl].found = 0;
        nrepl++;
    }

    z = slurp(argv[1], &zn);
    if (zn < 22) fail(1, "input is not a zip", argv[1]);
    for (i = zn - 22; ; i--) {
        if (g32(z + i) == 0x06054b50u) { eocd = (uint32_t)i; break; }
        if (i == 0 || zn - i > 65557) fail(1, "no end of central directory; not a zip", argv[1]);
    }
    n_ent = g16(z + eocd + 10);
    cd_size = g32(z + eocd + 12);
    cd_off = g32(z + eocd + 16);
    if (n_ent == 0xffff || cd_off == 0xffffffffu || (uint64_t)cd_off + cd_size > eocd)
        fail(1, "zip64 or damaged zip; nothing written", argv[1]);

    ents = calloc(n_ent ? n_ent : 1, sizeof(*ents));
    if (!ents) fail(1, "out of memory", NULL);
    for (i = 0, pos = cd_off; i < n_ent; i++) {
        const uint8_t *c = z + pos;
        uint32_t nl, xl, cl, meth, csz, usz, lo;
        const char *nm;
        if (pos + 46 > cd_off + cd_size || g32(c) != 0x02014b50u) fail(1, "damaged central directory", NULL);
        meth = g16(c + 10); csz = g32(c + 20); usz = g32(c + 24);
        nl = g16(c + 28); xl = g16(c + 30); cl = g16(c + 32); lo = g32(c + 42);
        nm = (const char *)c + 46;
        if (lo + 30 > cd_off || g32(z + lo) != 0x04034b50u) fail(1, "damaged local header", NULL);
        ents[i].cd_off = pos;
        ents[i].cd_len = 46 + nl + xl + cl;
        ents[i].local_off = lo;
        ents[i].repl = -1;
        if (nl == 19 && !memcmp(nm, "AndroidManifest.xml", 19)) has_manifest = 1;
        if (nl == 14 && !memcmp(nm, "resources.arsc", 14)) has_arsc = 1;
        if (nl == 20 && !memcmp(nm, "META-INF/MANIFEST.MF", 20)) has_mf = 1;
        for (j = 0; j < nrepl; j++) {
            if (strlen(repl[j].name) == nl && !memcmp(nm, repl[j].name, nl)) {
                const uint8_t *lh = z + lo;
                const uint8_t *data = lh + 30 + g16(lh + 26) + g16(lh + 28);
                uint32_t w0, h0, w1, h1;
                int f0, f1;
                if (repl[j].found) fail(1, "entry appears twice", repl[j].name);
                if (meth != 0 || csz != usz) fail(1, "entry is not STORED; this firmware is not supported", repl[j].name);
                if ((size_t)(data - z) + usz > cd_off) fail(1, "entry data runs past the archive", repl[j].name);
                if (!(f0 = image_size(data, usz, &w0, &h0))) fail(1, "entry is not a PNG or WebP image", repl[j].name);
                if (!(f1 = image_size(repl[j].data, repl[j].size, &w1, &h1))) fail(1, "replacement is not a PNG or WebP image", repl[j].path);
                /* Any WebP may replace any WebP: Android 4.4 decodes lossy, lossless and extended. */
                if ((f0 == 1) != (f1 == 1) || w0 != w1 || h0 != h1) {
                    char m[200];
                    snprintf(m, sizeof(m), "replacement is %s %ux%u but the firmware's image is %s %ux%u",
                             fmt_name[f1], (unsigned)w1, (unsigned)h1, fmt_name[f0], (unsigned)w0, (unsigned)h0);
                    fail(1, m, repl[j].name);
                }
                if (usz == repl[j].size && !memcmp(data, repl[j].data, usz)) same++;
                repl[j].found = 1;
                ents[i].repl = (int)j;
            }
        }
        pos += ents[i].cd_len;
    }
    if (!has_manifest || !has_arsc || !has_mf) fail(1, "input is not a signed APK; nothing written", argv[1]);
    for (j = 0; j < nrepl; j++)
        if (!repl[j].found) fail(1, "this apk has no entry", repl[j].name);
    if (same == nrepl) {
        printf("bgswap: already holds these backgrounds\n");
        return 10;
    }

    out = fopen(argv[2], "wb");
    if (!out) fail(1, "cannot create", argv[2]);
    opos = 0;

    /* Copy the leading data (normally nothing) before the first record. */
    qsort(ents, n_ent, sizeof(*ents), cmp_local);
    if (n_ent && ents[0].local_off) wr(z, ents[0].local_off);

    for (i = 0; i < n_ent; i++) {
        uint32_t start = ents[i].local_off;
        uint32_t end = i + 1 < n_ent ? ents[i + 1].local_off : cd_off;
        /* Keep each copied record at its original offset modulo 4. */
        if ((opos & 3) != (start & 3)) zeros(((start & 3) - (opos & 3)) & 3);
        ents[i].new_off = opos;
        if (ents[i].repl < 0) {
            wr(z + start, end - start);
        } else {
            repl_t *r = &repl[ents[i].repl];
            uint8_t lh[30];
            uint32_t nl = g16(z + start + 26), pad;
            memcpy(lh, z + start, 30);
            pad = (4 - ((opos + 30 + nl) & 3)) & 3;   /* align the data like zipalign */
            p16(lh + 6, g16(lh + 6) & ~8u);            /* no data descriptor */
            p16(lh + 8, 0);                            /* STORED */
            p32(lh + 14, crc32_of(r->data, r->size));
            p32(lh + 18, (uint32_t)r->size);
            p32(lh + 22, (uint32_t)r->size);
            p16(lh + 28, pad);
            wr(lh, 30);
            wr(z + start + 30, nl);
            zeros(pad);
            wr(r->data, r->size);
        }
    }

    /* Central directory: same records, new offsets; replaced entries get new sizes and CRC. */
    {
        uint32_t new_cd = opos;
        uint8_t e[22];
        /* Records must keep their original order: walk the directory, not the sorted list. */
        for (pos = cd_off; pos < cd_off + cd_size;) {
            const uint8_t *c = z + pos;
            uint32_t len = 46 + g16(c + 28) + g16(c + 30) + g16(c + 32);
            entry_t *en = NULL;
            uint8_t h[46];
            for (i = 0; i < n_ent; i++) if (ents[i].cd_off == pos) { en = &ents[i]; break; }
            if (!en) fail(1, "internal error: lost a directory record", NULL);
            memcpy(h, c, 46);
            p32(h + 42, en->new_off);
            if (en->repl >= 0) {
                repl_t *r = &repl[en->repl];
                p16(h + 8, g16(h + 8) & ~8u);
                p16(h + 10, 0);
                p32(h + 16, crc32_of(r->data, r->size));
                p32(h + 20, (uint32_t)r->size);
                p32(h + 24, (uint32_t)r->size);
            }
            wr(h, 46);
            wr(c + 46, len - 46);
            pos += len;
        }
        memcpy(e, z + eocd, 22);
        p32(e + 16, new_cd);
        wr(e, 22);
        wr(z + eocd + 22, zn - eocd - 22);   /* archive comment */
    }
    if (fflush(out) || fclose(out)) fail(1, "write failed (disk full?)", argv[2]);
    printf("bgswap: %lu entries, %lu background(s) replaced\n", (unsigned long)n_ent, (unsigned long)nrepl);
    return 0;
}
